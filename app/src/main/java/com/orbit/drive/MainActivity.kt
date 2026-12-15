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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        web = WebView(this)
        web.setLayerType(android.view.View.LAYER_TYPE_HARDWARE, null)
        setContentView(web)
        hideBars()
        Hub.main = web
        Hub.activity = WeakReference(this)
        Speech.init(this)
        VolumeWatcher.start(this)
        Web.setup(this, web, Bridge(this), false) { onReady() }
        Hub.loadMain(web)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                Hub.jsMain("window.leaveApp&&leaveApp();window.openCC&&openCC(false)")
            }
        })
        askPermissions()
        Updater.check(this, false)
        val pf = android.content.IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED); addAction(Intent.ACTION_PACKAGE_REMOVED); addAction(Intent.ACTION_PACKAGE_CHANGED); addDataScheme("package")
        }
        try { androidx.core.content.ContextCompat.registerReceiver(this, pkgReceiver, pf, androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED) } catch (e: Exception) {}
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
    private var appsJson: String? = null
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
                if (ppl != "[]") Hub.jsMain("window.setContacts&&setContacts($ppl)")
            }
            if (now - callsAt > 30_000L) {
                callsAt = now
                val rec = CarData.recents(this)
                if (rec != "[]") Hub.jsMain("window.setRecents&&setRecents($rec)")
            }
            Hub.lastNow?.let { Hub.jsMain("window.setNowPlaying&&setNowPlaying($it)") }
            val state = JSONObject()
                .put("contacts", CarData.has(this, Manifest.permission.READ_CONTACTS))
                .put("calls", CarData.has(this, Manifest.permission.READ_CALL_LOG))
                .put("notif", MediaListener.enabled(this))
                .put("overlay", Settings.canDrawOverlays(this))
                .put("version", BuildConfig.VERSION_CODE)
                .put("web", maxOf(Prefs.get(this).getInt("webVersion", 0), Web.bundledVersion(this)))
            Hub.jsMain("window.setHostState&&setHostState($state)")
            } finally {
                pushing = false
            }
        }.start()
    }

    private fun askPermissions() {
        val want = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.READ_CALL_LOG,
            Manifest.permission.CALL_PHONE
        )
        if (Build.VERSION.SDK_INT >= 33) want += Manifest.permission.POST_NOTIFICATIONS
        val missing = want.filter { !CarData.has(this, it) }
        if (missing.isNotEmpty()) perms.launch(missing.toTypedArray())
        else Prefs.get(this).edit().putBoolean("permAsked", true).apply()
    }

    /** One extra approval per visit, so the first start is not a wall of settings screens. */
    private fun nextSetupStep() {
        val p = Prefs.get(this)
        if (!p.getBoolean("permAsked", false)) return
        when {
            !Settings.canDrawOverlays(this) && !p.getBoolean("askedOverlay", false) -> {
                p.edit().putBoolean("askedOverlay", true).apply()
                Hub.toast("אשר ל־Orbit Drive להופיע מעל אפליקציות, בשביל הפס התחתון מעל Waze")
                ui.postDelayed({ if (Hub.mainVisible) Launcher.start(this, Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))) }, 2200)
            }
            !MediaListener.enabled(this) && !p.getBoolean("askedListener", false) -> {
                p.edit().putBoolean("askedListener", true).apply()
                Hub.toast("אשר גישה להתראות, כדי שנראה איזה שיר מתנגן ונשלוט בו")
                ui.postDelayed({ if (Hub.mainVisible) Launcher.start(this, Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }, 2200)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        Hub.mainVisible = true
        Hub.barNext = false
        hideBars()
        OverlayService.hide()
        if (ready) {
            pushData()
            ui.removeCallbacks(setupRun)
            ui.postDelayed(setupRun, 1500)
        }
        // the design may have changed online: look every few hours, not only at power-up
        val p = Prefs.get(this)
        if (System.currentTimeMillis() - p.getLong("lastUpdateCheck", 0L) > 4 * 3600_000L) Updater.check(this, false)
    }

    private val setupRun = Runnable { nextSetupStep() }

    override fun onPause() {
        ui.removeCallbacks(setupRun)
        Hub.mainVisible = false
        super.onPause()
    }

    /** Orbit opened an app (Waze, CarPlay, music...) and went to the back: make sure the bar is over it.
     *  Not for settings screens, and not when the screen just went off. */
    override fun onStop() {
        super.onStop()
        val awake = (getSystemService(POWER_SERVICE) as android.os.PowerManager).isInteractive
        if (Hub.barNext && awake && !isFinishing && !isChangingConfigurations && Settings.canDrawOverlays(this)) OverlayService.show(this)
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
            Hub.jsMain("window.leaveApp&&leaveApp();window.openCC&&openCC(false)")
        }
    }

    private fun go(k: String) {
        Hub.jsMain("window.leaveApp&&leaveApp()")
        if (k.isNotEmpty()) {
            ui.postDelayed({
                Hub.jsMain("(function(){var o=APPS.find(function(a){return a.k===${JSONObject.quote(k)}});if(o)enter(o)})()")
            }, 700)
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            hideBars()
            // the visible size can change once the system bars hide: re-fit the screen
            ui.postDelayed({ Hub.jsMain("window.fit&&fit()") }, 300)
        }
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
        if (Hub.main === web) Hub.main = null
        web.destroy()
        super.onDestroy()
    }
}
