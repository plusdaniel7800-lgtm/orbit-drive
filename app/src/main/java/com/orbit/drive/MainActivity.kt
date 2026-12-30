package com.orbit.drive

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.KeyEvent
import android.view.WindowManager
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import org.json.JSONObject
import java.lang.ref.WeakReference

/** The home screen of the unit. */
class MainActivity : ComponentActivity() {
    private lateinit var web: WebView
    private var ready = false
    private var pendingGo: String? = null
    private val ui = Handler(Looper.getMainLooper())

    private val perms = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        Prefs.get(this).edit().putBoolean("permAsked", true).apply()
        resetSent()
        if (ready) pushData()
    }

    /** The user picks a contacts file (.vcf) from the unit, a USB stick or a download. */
    private val pickVcf = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        Thread {
            val n = try { CarData.importVcf(this, uri) } catch (e: Exception) { Errors.add(this, "import: " + e.message); 0 }
            Hub.toast(if (n > 0) "יובאו $n אנשי קשר" else "לא נמצאו אנשי קשר בקובץ הזה")
            refreshPeople()
        }.start()
    }

    /** The contacts changed (a file came in, or the phone finished syncing): send them again. */
    fun refreshPeople() = again { peopleSent = false }
    /** A call ended. */
    fun refreshCalls() = again { callsAt = 0L }
    /** Orbit's half has just loaded: apps, contacts and calls as they were last read, then the state of the car. */
    fun fillHalf() {
        appsJson?.let { Hub.jsHalf("window.setApps&&setApps($it)") }
        peopleJson?.let { Hub.jsHalf("window.setContacts&&setContacts($it)") }
        callsJson?.let { Hub.jsHalf("window.setRecents&&setRecents($it)") }
        refreshState()
    }
    /** The phone connected or left. */
    fun refreshState() = again {}

    private fun again(reset: () -> Unit) {
        ui.post {
            reset()
            if (!ready) return@post
            // a push is already running with the old data: once more when it is done
            if (pushing) ui.postDelayed({ if (ready) pushData() }, 3000) else pushData()
        }
    }

    /** The unit writes the phone's contacts one by one while it syncs: read them once, after it has been quiet for 5 seconds. */
    private val peopleChanged = Runnable { refreshPeople() }
    private val peopleWatch = object : android.database.ContentObserver(ui) {
        override fun onChange(selfChange: Boolean) {
            ui.removeCallbacks(peopleChanged)
            ui.postDelayed(peopleChanged, 5000)
        }
    }
    private var watchingPeople = false
    private fun watchPeople() {
        if (watchingPeople || !CarData.has(this, Manifest.permission.READ_CONTACTS)) return
        try {
            contentResolver.registerContentObserver(android.provider.ContactsContract.Contacts.CONTENT_URI, true, peopleWatch)
            watchingPeople = true
        } catch (e: Exception) { Errors.add(this, "contacts watch: " + e.message) }
    }

    fun pickContacts() {
        Hub.ownSettingsOpen = true
        try {
            pickVcf.launch(arrayOf("text/x-vcard", "text/vcard", "text/directory", "*/*"))
        } catch (e: Exception) {
            Hub.ownSettingsOpen = false
            Hub.toast("לא נמצא במכשיר מסך לבחירת קבצים")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        web = WebView(this)
        // no layer of its own: the window is drawn by the graphics chip anyway, and an extra layer is one more full-screen copy per frame
        setContentView(web)
        hideBars()
        NavWindow.prepare(this)
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(web) { v, i ->
            val b = i.getInsets(WindowInsetsCompat.Type.systemBars())
            NavWindow.bars(v, b.top, b.bottom)
            i
        }
        Hub.main = web
        Hub.activity = WeakReference(this)
        Speech.init(this)
        MusicSources.start(this)
        Thread { Controls.applySound(this) }.start()
        ui.postDelayed(wxTick, 10 * 60_000L)
        VolumeWatcher.start(this)
        OverlayService.watch(this)
        OverlayService.prepare(this)
        Web.setup(this, web, Bridge(this), false) { onReady() }
        Hub.loadMain(web)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                Hub.jsHome("window.leaveApp&&leaveApp();window.openCC&&openCC(false)")
            }
        })
        askPermissions()
        Updater.check(this, false)
        val pf = android.content.IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED); addAction(Intent.ACTION_PACKAGE_REMOVED); addAction(Intent.ACTION_PACKAGE_CHANGED); addDataScheme("package")
        }
        try { androidx.core.content.ContextCompat.registerReceiver(this, pkgReceiver, pf, androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED) } catch (e: Exception) {}
        // screen on can only be heard by a receiver registered while the app runs, not from the manifest
        try { androidx.core.content.ContextCompat.registerReceiver(this, wakeReceiver, android.content.IntentFilter(Intent.ACTION_SCREEN_ON).apply { addAction(Intent.ACTION_SCREEN_OFF) }, androidx.core.content.ContextCompat.RECEIVER_EXPORTED) } catch (e: Exception) { Errors.add(this, "wake watch: " + e.message) }
        handle(intent)
    }

    private fun onReady() {
        ready = true
        resetSent()
        pushData()
        pendingGo?.let { go(it) }
        pendingGo = null
    }

    @Volatile private var pushing = false
    @Volatile private var appsJson: String? = null
    @Volatile private var peopleJson: String? = null
    @Volatile private var callsJson: String? = null
    private var appsSent = false
    private var peopleAt = 0L
    private var peopleSent = false
    private var callsAt = 0L

    /** The screen (re)loaded: everything has to be sent again. */
    private fun resetSent() {
        appsSent = false
        peopleSent = false
        callsAt = 0L
    }

    /**
     * The car woke up from standby (screen on again, no new boot): run the start-up show and greeting.
     * If another app is in front, it waits for Orbit to come back, for up to 2 minutes.
     * The page asks Bridge.greetOk before speaking, so a quick stop does not greet twice.
     */
    private var wokeAt = 0L
    private var offAt = 0L
    private val wakeReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: android.content.Context, i: Intent) {
            if (i.action == Intent.ACTION_SCREEN_OFF) { offAt = System.currentTimeMillis(); return }
            if (i.action != Intent.ACTION_SCREEN_ON) return
            // the start-up volume only after a real stop (screen off for a minute or more), not after a quick screen tap off/on
            if (offAt == 0L || System.currentTimeMillis() - offAt >= 60_000L) Controls.startVolume(c)
            Thread { Controls.applySound(c) }.start()
            if ((Hub.mainVisible || NavWindow.up) && ready) Hub.jsMain("window.ignition&&ignition()")
            else wokeAt = System.currentTimeMillis()
        }
    }

    /** Weather while the home screen stays up for a long drive. */
    private val wxTick: Runnable = object : Runnable {
        override fun run() {
            Weather.refresh(this@MainActivity)
            ui.postDelayed(this, 10 * 60_000L)
        }
    }

    /** Apps installed or removed: rebuild the list. */
    private val pkgReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: android.content.Context, i: Intent) {
            CarData.appsDirty = true
            if (ready) pushData()
        }
    }

    /** Sends the real apps, contacts, calls and song into the interface. */
    private fun pushData() {
        CarData.startGps(this)
        watchPeople()
        VolumeWatcher.pushQuiet(this)
        if (pushing) return
        pushing = true
        Thread {
            try {
            // icons and contacts are heavy: only rebuilt when apps change or every few minutes, not on every return home
            val now = System.currentTimeMillis()
            if (appsJson == null || CarData.appsDirty) {
                CarData.appsDirty = false
                appsJson = CarData.apps(this)
                Hub.jsMain("window.setApps&&setApps($appsJson)")
            } else if (!appsSent) Hub.jsMain("window.setApps&&setApps($appsJson)")
            appsSent = true
            if (now - peopleAt > 5 * 60_000L || !peopleSent) {
                peopleAt = now
                peopleSent = true
                val ppl = CarData.contacts(this)
                if (ppl != "[]") { peopleJson = ppl; Hub.jsMain("window.setContacts&&setContacts($ppl)") }
            }
            if (now - callsAt > 30_000L) {
                callsAt = now
                val rec = CarData.recents(this)
                if (rec != "[]") { callsJson = rec; Hub.jsMain("window.setRecents&&setRecents($rec)") }
            }
            Hub.lastNow?.let { Hub.jsMain("window.setNowPlaying&&setNowPlaying($it)") }
            val state = JSONObject()
                .put("contacts", CarData.has(this, Manifest.permission.READ_CONTACTS))
                .put("calls", CarData.has(this, Manifest.permission.READ_CALL_LOG))
                .put("notif", MediaListener.enabled(this))
                .put("overlay", Settings.canDrawOverlays(this))
                .put("phone", MusicSources.phoneName())
                .put("eq", Controls.eqSupported(this))
                .put("wifiOn", wifiOn())
                .put("wifiName", wifiName())
                .put("btOn", btOn())
                .put("btName", MusicSources.phoneName())
                .put("import", true)
                .put("btLink", Phone.linked() ?: JSONObject.NULL)
                .put("sdk", Build.VERSION.SDK_INT)
                .put("takeover", Takeover.done(this))
                .put("canHideBars", Takeover.canHideBars(this))
                .put("navWin", NavWindow.state(this))
                .put("version", BuildConfig.VERSION_CODE)
                .put("web", maxOf(Prefs.get(this).getInt("webVersion", 0), Web.bundledVersion(this)))
            Hub.jsMain("window.setHostState&&setHostState($state)")
            Weather.refresh(this)
            } finally {
                pushing = false
            }
        }.start()
    }

    private fun wifi() = applicationContext.getSystemService(WIFI_SERVICE) as android.net.wifi.WifiManager
    private fun wifiOn(): Boolean = try { wifi().isWifiEnabled } catch (e: Exception) { false }
    /** The network's name; Android hides it without location permission, then it stays empty. */
    @Suppress("DEPRECATION")
    private fun wifiName(): String = try {
        if (!wifiOn()) "" else (wifi().connectionInfo?.ssid ?: "").trim('"').takeIf { it.isNotEmpty() && it != "<unknown ssid>" } ?: ""
    } catch (e: Exception) { "" }
    @Suppress("DEPRECATION")
    private fun btOn(): Boolean = try { android.bluetooth.BluetoothAdapter.getDefaultAdapter()?.isEnabled == true } catch (e: Exception) { false }

    private fun askPermissions() {
        val want = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.READ_CALL_LOG,
            Manifest.permission.CALL_PHONE
        )
        // without it Android 12 and up hides the phone's connection, its name and its calls
        if (Build.VERSION.SDK_INT >= 31) want += Manifest.permission.BLUETOOTH_CONNECT
        if (Build.VERSION.SDK_INT >= 33) want += Manifest.permission.POST_NOTIFICATIONS
        // contacts files (.vcf) in Download, Bluetooth or on a USB stick
        else want += Manifest.permission.READ_EXTERNAL_STORAGE
        val missing = want.filter { !CarData.has(this, it) }
        if (missing.isNotEmpty()) perms.launch(missing.toTypedArray())
        else Prefs.get(this).edit().putBoolean("permAsked", true).apply()
    }

    /** One extra approval per visit, so the first start is not a wall of settings screens. */
    private fun nextSetupStep() {
        val p = Prefs.get(this)
        if (!p.getBoolean("permAsked", false)) return
        when {
            // same rule as the notification access below; OverlayService shares the "askOverlayAt" time
            !Settings.canDrawOverlays(this) && p.getInt("askOverlayN", 0) < 3 && Rules.mayAskAgain(System.currentTimeMillis(), p.getLong("askOverlayAt", 0L)) -> {
                p.edit().putInt("askOverlayN", p.getInt("askOverlayN", 0) + 1).putLong("askOverlayAt", System.currentTimeMillis()).apply()
                Hub.toast("אשר ל־Orbit Drive להופיע מעל אפליקציות, בשביל הפס התחתון מעל Waze")
                ui.postDelayed({ if (Hub.mainVisible) Launcher.settings(this, Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))) }, 2200)
            }
            // the home screen of the unit: with it, the car starts straight into Orbit and the Home button leads here
            !Startup.isHome(this) && p.getInt("askHomeN", 0) < 3 && Rules.mayAskAgain(System.currentTimeMillis(), p.getLong("askHomeAt", 0L)) -> {
                p.edit().putInt("askHomeN", p.getInt("askHomeN", 0) + 1).putLong("askHomeAt", System.currentTimeMillis()).apply()
                Hub.toast("בחר את Orbit Drive כמסך הבית, כדי שהרכב ייפתח ישר לכאן")
                ui.postDelayed({ if (Hub.mainVisible) Startup.askHome(this) }, 2200)
            }
            // asked again on later starts while it is missing: at most once an hour and 3 times in all (the unit check keeps a button for it)
            !MediaListener.enabled(this) && p.getInt("askListenerN", 0) < 3 && Rules.mayAskAgain(System.currentTimeMillis(), p.getLong("askListenerAt", 0L)) -> {
                p.edit().putInt("askListenerN", p.getInt("askListenerN", 0) + 1).putLong("askListenerAt", System.currentTimeMillis()).apply()
                Hub.toast("אשר גישה להתראות, כדי שנראה איזה שיר מתנגן ונשלוט בו")
                ui.postDelayed({ if (Hub.mainVisible) Launcher.settings(this, Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }, 2200)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        Hub.mainOn = true
    }

    override fun onResume() {
        super.onResume()
        Hub.mainFront = true
        Half.prepare(this)
        Hub.ownSettingsOpen = false
        hideBars()
        NavWindow.cameFront(this)
        // back from another app: the page puts the small navigation window up again
        if (wasAway || NavWindow.gone) { wasAway = false; NavWindow.gone = false; NavWindow.prepare(this); Hub.jsHome("window.navWinLost&&navWinLost()") }
        OverlayService.hide()
        // Android sometimes forgets to start the music listener after an update or a crash: ask for it again
        if (MediaListener.enabled(this)) try {
            android.service.notification.NotificationListenerService.requestRebind(android.content.ComponentName(this, MediaListener::class.java))
        } catch (e: Exception) {}
        if (ready && wokeAt > 0) {
            if (System.currentTimeMillis() - wokeAt < 120_000L) Hub.jsMain("window.ignition&&ignition()")
            wokeAt = 0L
        }
        if (ready) {
            pushData()
            ui.removeCallbacks(setupRun)
            ui.postDelayed(setupRun, 1500)
        }
        // the design may have changed online: look every few hours, not only at power-up
        val p = Prefs.get(this)
        if (System.currentTimeMillis() - p.getLong("lastUpdateCheck", 0L) > 4 * 3600_000L) Updater.check(this, false)
    }

    private var wasAway = false

    /** Android 10 and up keeps Orbit running beside the small window: this is where it hears that it came in front of it. */
    override fun onTopResumedActivityChanged(isTopResumedActivity: Boolean) {
        super.onTopResumedActivityChanged(isTopResumedActivity)
        if (isTopResumedActivity) NavWindow.cameFront(this)
    }

    private val setupRun = Runnable { nextSetupStep() }

    override fun onPause() {
        ui.removeCallbacks(setupRun)
        Hub.mainFront = false
        super.onPause()
    }

    /** Another app came to the front (opened from Orbit, the unit's own launcher or a notification): the bar goes over it.
     *  Not over a settings screen Orbit opened, and not when the screen just went off. */
    override fun onStop() {
        super.onStop()
        Hub.mainOn = false
        val awake = (getSystemService(POWER_SERVICE) as android.os.PowerManager).isInteractive
        wasAway = true
        // the navigation app took the whole screen instead of its window: Orbit is already coming back
        if (NavWindow.stopped(this, awake)) return
        // Orbit's half is there, or on its way: no bar over it
        if (Hub.mainStarted) return
        if (Rules.barAllowed(Hub.ownSettingsOpen, awake, isFinishing || isChangingConfigurations)) OverlayService.show(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent?) {
        val k = intent?.getStringExtra("go")
        if (k != null) {
            intent?.removeExtra("go")
            if (ready) go(k) else pendingGo = k
        } else if (intent?.hasCategory(Intent.CATEGORY_HOME) == true && ready) {
            Hub.jsHome("window.leaveApp&&leaveApp();window.openCC&&openCC(false)")
        }
    }

    private fun go(k: String) {
        Hub.jsHome("window.navHold&&navHold();window.leaveApp&&leaveApp()")
        if (k.isNotEmpty()) {
            ui.postDelayed({
                Hub.jsHome("window.goTo&&goTo(${JSONObject.quote(k)})")
            }, 700)
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            hideBars()
            // the visible size can change once the system bars hide: re-fit the screen
            ui.postDelayed({ Hub.jsMain("window.fit&&fit()"); saveScreen() }, 300)
        }
    }

    /** The real size of the screen, as this full-screen window sees it: the bar over other apps uses it. */
    private fun saveScreen() {
        val w = window.decorView.width
        val h = window.decorView.height
        if (w > h && h > 0) Prefs.get(this).edit().putInt("screenW", w).putInt("screenH", h).apply()
    }

    private fun hideBars() {
        val c = WindowInsetsControllerCompat(window, window.decorView)
        c.hide(WindowInsetsCompat.Type.systemBars())
        c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    /** Steering-wheel keys: shown in the button test, never swallowed. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            val k = when (event.keyCode) {
                KeyEvent.KEYCODE_VOLUME_UP -> "vup"
                KeyEvent.KEYCODE_VOLUME_DOWN -> "vdn"
                KeyEvent.KEYCODE_MEDIA_NEXT -> "next"
                KeyEvent.KEYCODE_MEDIA_PREVIOUS -> "prev"
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE -> "play"
                KeyEvent.KEYCODE_CALL, KeyEvent.KEYCODE_HEADSETHOOK -> "call"
                else -> null
            }
            if (k != null) Hub.jsMain("window.carKey&&carKey('$k')")
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onDestroy() {
        try { unregisterReceiver(pkgReceiver) } catch (e: Exception) {}
        try { unregisterReceiver(wakeReceiver) } catch (e: Exception) {}
        ui.removeCallbacks(wxTick)
        ui.removeCallbacks(peopleChanged)
        if (watchingPeople) contentResolver.unregisterContentObserver(peopleWatch)
        ContactShare.stop()
        if (Hub.main === web) Hub.main = null
        web.destroy()
        super.onDestroy()
    }
}
