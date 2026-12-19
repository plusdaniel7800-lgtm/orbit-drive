package com.orbit.drive

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.os.Binder
import android.os.Bundle
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.Parcelable
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject

/**
 * The phone over the unit's Bluetooth: connected or not, calls in and out, dialling, and next / previous for its music.
 *  - Topway units: their command service (com.tw.service.xt) passes these to the unit's own Bluetooth app. Only the few actions
 *    in Rules.xtCode are ever used, and only when their numbers are certain for the version on this unit.
 *  - every unit with Android's own Bluetooth stack: the hands-free call event.
 * The unit's own Bluetooth app stays in charge: nothing here replaces its call screen.
 */
object Phone {
    private const val BIND = "com.tw.service.xt.CommandService.Bind"
    private const val SERVICE = "com.tw.service.xt.aidl.ITWCommandAidl"
    private const val CALLBACK = "com.tw.service.xt.aidl.ITWCommandCallbackAidl"
    private const val HFP_STATE = "android.bluetooth.headsetclient.profile.action.CONNECTION_STATE_CHANGED"
    private const val HFP_CALL = "android.bluetooth.headsetclient.profile.action.AG_CALL_CHANGED"
    private val EVENTS = mapOf("onBtPhoneStatus" to 3, "onBtCallStatus" to 4, "onBtConnectedStatus" to 5, "onReverseStatus" to 6, "onExtendedInterface" to 8)

    private lateinit var app: Context
    private var started = false
    private val main = Handler(Looper.getMainLooper())
    private val work by lazy { Handler(HandlerThread("topway").apply { start() }.looper) }

    @Volatile private var remote: IBinder? = null
    private var codes: Map<String, Int> = emptyMap()
    private var events: Map<Int, String> = emptyMap()
    private var version = ""
    private var bound = false

    /** What the unit's Bluetooth says: a phone is connected, is not, or (null) it never said. */
    @Volatile var connected: Boolean? = null
        private set
    /** When the car went into reverse (0: not in reverse). The unit shows its camera then, and Orbit stays out of the way. */
    @Volatile private var reverseAt = 0L
    fun reversing(): Boolean = Rules.reversing(reverseAt, System.currentTimeMillis()) || cameraOpen()

    private var exitSeen = false
    /** The firmware's own note that the reversing camera is closed (1) or open (0). Believed only on a unit that has said 1 before. */
    @SuppressLint("PrivateApi")
    private fun cameraOpen(): Boolean = try {
        val v = Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, "sys.reverse.exit") as? String
        if (v == "1") exitSeen = true
        exitSeen && v == "0"
    } catch (e: Throwable) { false }

    /** Where the unit takes its sound from, as it says: 0 an app (CarPlay too), 1 radio, 3 USB music, 8 the phone's Bluetooth, 9 video; -1: never said. */
    @Volatile var source = -1
        private set

    private var upAt = 0L
    private var up = false
    /** Android's own Bluetooth says a phone is connected for calls (16) or music (11). Asked at most every 3 seconds. */
    @SuppressLint("MissingPermission")
    private fun profileUp(): Boolean {
        val now = android.os.SystemClock.elapsedRealtime()
        if (upAt > 0 && now - upAt < 3000) return up
        upAt = now
        up = try {
            @Suppress("DEPRECATION") val a = BluetoothAdapter.getDefaultAdapter()
            a != null && (a.getProfileConnectionState(16) == 2 || a.getProfileConnectionState(11) == 2)
        } catch (e: Throwable) { false }
        return up
    }

    /** A phone is connected, by any sign there is; false or null only when none of them says so. */
    fun linked(): Boolean? = if (connected == true || profileUp() || MusicSources.songMoves()) true else connected

    /** For the unit check. */
    @Volatile var status = "לא נמצא במכשיר"
        private set

    fun start(ctx: Context) {
        if (started) return
        started = true
        app = ctx.applicationContext
        try {
            ContextCompat.registerReceiver(app, hfp, IntentFilter(HFP_CALL).apply { addAction(HFP_STATE) }, ContextCompat.RECEIVER_EXPORTED)
        } catch (e: Exception) { Errors.add(app, "calls: " + e.message) }
        bind()
    }

    // ---------- Topway's command service ----------

    private fun bind() {
        if (bound) return
        try {
            val info = app.packageManager.queryIntentServices(Intent(BIND), 0).firstOrNull()?.serviceInfo ?: return
            // only the maker's own package, never another app that answers to the same name
            if (!info.packageName.startsWith("com.tw.")) return
            status = "נמצא, לא התחבר"
            bound = app.bindService(Intent(BIND).setComponent(ComponentName(info.packageName, info.name)), link, Context.BIND_AUTO_CREATE)
        } catch (e: Exception) { Errors.add(app, "topway: " + e.message) }
    }

    private val link = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            work.post {
                try {
                    if (binder.interfaceDescriptor != SERVICE) { status = "שירות בממשק לא מוכר"; return@post }
                    version = try { app.packageManager.getPackageInfo(name.packageName, 0).versionName ?: "" } catch (e: Exception) { "" }
                    codes = table(name.packageName, SERVICE)
                    val ev = table(name.packageName, CALLBACK)
                    events = when {
                        ev.isNotEmpty() -> ev.filterKeys { it in EVENTS }
                        version.contains("2022.02.17") -> EVENTS
                        else -> emptyMap()
                    }.entries.associate { it.value to it.key }
                    if (code("btCall") == null) { status = "גרסה לא מוכרת ($version), לא בשימוש"; return@post }
                    remote = binder
                    status = "מחובר · גרסה $version"
                    send("registerTWCommandCallback") { it.writeStrongBinder(callback) }
                    // these two answer through the callback
                    send("btGetConnectedStatus")
                    send("btGetPhoneStatus")
                    send("getReverseStatus")
                    askSource()
                } catch (e: Throwable) { status = "נכשל: " + e.message; Errors.add(app, "topway link: " + e.message) }
            }
        }

        // Android reconnects by itself when the service comes back
        override fun onServiceDisconnected(name: ComponentName) { remote = null; connected = null; reverseAt = 0L }
    }

    /** The service's own list of action numbers, read from its app: right for whatever version is installed. Empty when it cannot be read. */
    @SuppressLint("DiscouragedPrivateApi")
    private fun table(pkg: String, iface: String): Map<String, Int> = try {
        val c = app.createPackageContext(pkg, Context.CONTEXT_INCLUDE_CODE or Context.CONTEXT_IGNORE_SECURITY)
        val stub = Class.forName("$iface\$Stub", false, c.classLoader)
        stub.declaredFields.filter { it.name.startsWith("TRANSACTION_") && it.type == Int::class.javaPrimitiveType }
            .associate { it.isAccessible = true; it.name.removePrefix("TRANSACTION_") to it.getInt(null) }
    } catch (e: Throwable) { emptyMap() }

    private fun code(name: String) = Rules.xtCode(name, codes, version)

    /** Sends one action; false when it is not available here. Call it on the work thread. */
    private fun send(name: String, args: (Parcel) -> Unit = {}): Boolean {
        val b = remote ?: return false
        val n = code(name) ?: return false
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(SERVICE)
            args(data)
            b.transact(n, data, reply, 0).also { if (it) reply.readException() }
        } catch (e: Exception) {
            Errors.add(app, "topway $name: " + e.message)
            false
        } finally { data.recycle(); reply.recycle() }
    }

    /** Asks where the sound comes from; the answer, and every change after it, comes through onExtendedInterface. */
    private fun askSource() {
        val b = remote ?: return
        val n = Rules.xtExtended(codes, version) ?: return
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(SERVICE)
            data.writeInt(1)
            Bundle().apply { putString("project", "system"); putString("action", "source_request") }.writeToParcel(data, 0)
            if (b.transact(n, data, reply, 0)) reply.readException()
        } catch (e: Exception) { Errors.add(app, "topway source: " + e.message) } finally { data.recycle(); reply.recycle() }
    }

    private val callback = object : Binder() {
        init { attachInterface(null, CALLBACK) }
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code == IBinder.INTERFACE_TRANSACTION) return super.onTransact(code, data, reply, flags)
            if (code !in IBinder.FIRST_CALL_TRANSACTION..IBinder.LAST_CALL_TRANSACTION) return super.onTransact(code, data, reply, flags)
            try {
                data.enforceInterface(CALLBACK)
                when (events[code]) {
                    "onBtConnectedStatus" -> {
                        val v = data.readInt()
                        Errors.seen(app, "phoneSeen", "חיבור=$v")
                        main.post { onConnected(v != 0) }
                    }
                    "onBtPhoneStatus" -> Errors.seen(app, "phoneSeen", "טלפון=" + data.readInt())
                    "onReverseStatus" -> {
                        val v = data.readInt()
                        Errors.seen(app, "reverseSeen", "$v")
                        reverseAt = if (v != 0) System.currentTimeMillis() else 0L
                        main.post { OverlayService.sync() }
                    }
                    "onExtendedInterface" -> {
                        val b = if (data.readInt() != 0) Bundle.CREATOR.createFromParcel(data) else null
                        when (b?.getString("action")) {
                            "Source_recieve" -> source = b.getInt("SourceValue", -1)
                            "com.tw.bt.av.play" -> { val on = b.getBoolean("playState"); main.post { MusicSources.phonePlays(on) } }
                        }
                    }
                    "onBtCallStatus" -> {
                        val st = data.readInt()
                        val (number, name) = Rules.callParty(data.readString(), data.readString())
                        Errors.seen(app, "phoneSeen", "שיחה=$st")
                        main.post { party(number, name) }
                    }
                }
            } catch (e: Exception) { Errors.add(app, "topway event: " + e.message) }
            reply?.writeNoException()
            return true
        }
    }

    private fun onConnected(on: Boolean) {
        val was = connected
        connected = on
        if (was != on) {
            MusicSources.phoneChanged(on)
            (Hub.activity?.get() as? MainActivity)?.refreshState()
        }
    }

    /** True when Topway's Bluetooth can be told what to do right now. */
    fun ready(): Boolean = remote != null && linked() == true

    /** Dials through the phone. False: not possible here, use another way. */
    fun dial(number: String): Boolean {
        if (!ready()) return false
        dialled = number
        work.post { send("btCall") { it.writeString(number) } }
        return true
    }

    /** Next, previous, or play/pause (one button in the service) for the phone's music. */
    fun music(cmd: String, playing: Boolean): Boolean {
        // the unit plays something else now: give the sound to the phone first. That alone makes it play, so no play button after it
        if (cmd != "next" && cmd != "prev" && cmd != "pause" && !playing && source >= 0 && source != 8 && linked() == true && MusicSources.hasTopwayBt()) {
            app.sendBroadcast(Intent("net.easyconn.a2dp.acquire").setPackage(MusicSources.TW_BT))
            return true
        }
        if (!ready()) return false
        val name = when (cmd) {
            "next" -> "btNext"
            "prev" -> "btPre"
            "play" -> if (playing) return true else "btPlayMusic"
            "pause" -> if (!playing) return true else "btPlayMusic"
            else -> "btPlayMusic"
        }
        work.post { send(name) }
        return true
    }

    // ---------- calls ----------

    private val watch = CallWatch()
    private var dialled = ""

    /** Android's hands-free call event. Its call object is hidden, so it is read by name. */
    private val hfp = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            try {
                if (i.action == HFP_STATE) {
                    when (i.getIntExtra("android.bluetooth.profile.extra.STATE", -1)) { 2 -> onConnected(true); 0 -> { upAt = 0L; onConnected(false) } }
                    return
                }
                @Suppress("DEPRECATION") val call = i.getParcelableExtra<Parcelable>("android.bluetooth.headsetclient.extra.CALL") ?: return
                val st = call.javaClass.getMethod("getState").invoke(call) as Int
                val number = call.javaClass.getMethod("getNumber").invoke(call) as? String ?: ""
                Errors.seen(app, "phoneSeen", "דיבורית=$st")
                when (st) {
                    0, 1, 6 -> state(CallWatch.ACTIVE, number)
                    2, 3 -> state(CallWatch.DIALING, number.ifBlank { dialled })
                    4, 5 -> state(CallWatch.INCOMING, number)
                    7 -> state(CallWatch.ENDED, number)
                }
            } catch (e: Throwable) { Errors.add(app, "call event: " + e.message) }
        }
    }

    private var party = "" to ""
    private var partyAt = 0L

    /** Topway names the caller; the state itself comes from the hands-free event. */
    private fun party(number: String, name: String) {
        if (number.isEmpty() && name.isEmpty()) return
        party = number to name
        partyAt = System.currentTimeMillis()
    }

    private fun state(st: Int, number: String) {
        val now = System.currentTimeMillis()
        val fresh = now - partyAt < 60_000L && (number.isBlank() || Rules.numberKey(party.first) == Rules.numberKey(number))
        val done = watch.onState(st, number.ifBlank { if (fresh) party.first else "" }, if (fresh) party.second else "", now) ?: return
        dialled = ""
        partyAt = 0L
        val old = log()
        val out = JSONArray().put(JSONObject().put("number", done.number).put("name", done.name).put("type", done.type).put("at", done.at))
        for (k in 0 until minOf(old.length(), 39)) out.put(old.get(k))
        Prefs.get(app).edit().putString("callLog", out.toString()).apply()
        (Hub.activity?.get() as? MainActivity)?.refreshCalls()
    }

    /** Calls Orbit heard itself, newest first: {"number","name","type","at"}. */
    fun log(): JSONArray = try { JSONArray(Prefs.get(app).getString("callLog", "[]")) } catch (e: Exception) { JSONArray() }

    /** What Android's own Bluetooth knows, for the unit check: no paired phone here means the unit uses a separate Bluetooth chip. */
    @SuppressLint("MissingPermission")
    fun androidBt(ctx: Context): String = try {
        @Suppress("DEPRECATION") val a = BluetoothAdapter.getDefaultAdapter()
        if (a == null) "אין" else "מכשירים מוכרים: ${a.bondedDevices?.size ?: 0} · מחוברים: ${connectedNames(ctx).size}"
    } catch (e: Exception) { "אין גישה" }

    /** Names of paired phones that are connected right now (asks Android, for a phone that connected before Orbit started). */
    @SuppressLint("MissingPermission")
    fun connectedNames(ctx: Context): Map<String, String> = try {
        if (Build.VERSION.SDK_INT >= 31 && !CarData.has(ctx, Manifest.permission.BLUETOOTH_CONNECT)) emptyMap()
        else {
            @Suppress("DEPRECATION") val a = BluetoothAdapter.getDefaultAdapter()
            (a?.bondedDevices ?: emptySet()).filter { d -> try { d.javaClass.getMethod("isConnected").invoke(d) as Boolean } catch (e: Throwable) { false } }
                .associate { it.address to (it.name ?: "") }
        }
    } catch (e: Exception) { emptyMap() }
}
