package com.orbit.drive

import android.Manifest
import android.content.Context
import android.provider.Settings
import org.json.JSONArray
import org.json.JSONObject

/** Settings > System > Unit check: what this head unit lets Orbit reach. */
object Diag {
    fun run(ctx: Context): String {
        val out = JSONArray()
        /** fix: a key for Launcher.open that leads to the screen that fixes this row (shown as a button when the row fails). */
        fun add(name: String, ok: Boolean, info: String, fix: String = "") {
            val o = JSONObject().put("name", name).put("ok", ok).put("info", info)
            if (fix.isNotEmpty()) o.put("fix", fix)
            out.put(o)
        }

        // ---- first: what is still open on this unit ----
        val home = Startup.homeApp(ctx)
        add("מסך הבית של המכשיר", home == ctx.packageName, if (home == ctx.packageName) "Orbit Drive" else "עכשיו: ${home.ifEmpty { "לא נבחר" }}. בחר את Orbit Drive", if (home == ctx.packageName) "" else "home-app")
        val full = Takeover.done(ctx)
        add("הרשאות מערכת", full, if (full) "הכול מאושר" else "חסר: " + Takeover.missing(ctx))
        add("מסך היצרן נדחק הצידה", true, "${Takeover.returned} פעמים מאז ההדלקה")
        add("המערכת של המכשיר", true, "אנדרואיד ${android.os.Build.VERSION.RELEASE}, SDK ${android.os.Build.VERSION.SDK_INT} · ${android.os.Build.DISPLAY}")
        add("חתימת המערכת", true, Takeover.signature(ctx))
        val nw = NavWindow.state(ctx)
        if (Half.on(ctx)) add("Waze בחצי מסך", nw == "ready", Half.report(ctx), if (nw == "access") "split-access" else "")
        else add("Waze בחלון קטן", nw == "ready", when (nw) {
            "ready" -> NavWindow.report(ctx)
            "perm" -> "חסרות הרשאות מערכת (Orbit כמערכת של המכשיר)"
            "restart" -> "צריך להפעיל מחדש את המכשיר פעם אחת"
            "failed" -> "המכשיר פותח אותו על כל המסך. " + NavWindow.report(ctx)
            "none" -> "אפליקציית הניווט לא מותקנת"
            else -> "כבוי בהגדרות"
        })
        add("פרטי חלון הניווט", true, NavWindow.details(ctx))
        val motion = Takeover.motion(ctx)
        add("חיישן תנועה", motion.isNotEmpty(), motion.ifEmpty { "אין" })
        val hears = android.speech.SpeechRecognizer.isRecognitionAvailable(ctx)
        add("שירות זיהוי דיבור", hears, if (hears) "יש (עברית עוד לא נבדקה)" else "אין")
        val alive = Prefs.get(ctx).getLong("aliveAfterOff", 0L)
        add("המכשיר ער אחרי כיבוי", alive > 0, if (alive == 0L) "עוד לא נמדד" else "לפחות $alive שניות בפעם האחרונה")
        val startLog = Prefs.get(ctx).getString("startLog", "") ?: ""
        add("פתיחה לבד בהתנעה", startLog.endsWith("נפתחה"), startLog.ifEmpty { "עוד לא היתה התנעה מאז העדכון" })
        add("שם השיר מהבלוטות' של המכשיר", MusicSources.askReport().startsWith("ענתה"), MusicSources.askReport())
        add("תמונת השיר", MusicSources.hasCover(), MusicSources.coverState)
        add("מקור הצליל עכשיו", Phone.source >= 0, when (Phone.source) { -1 -> "המכשיר לא דיווח"; 0 -> "אפליקציה או CarPlay"; 1 -> "רדיו"; 3 -> "מוזיקה מ-USB"; 8 -> "בלוטות' מהטלפון"; 9 -> "וידאו"; else -> "${Phone.source}" })
        val btOk = android.os.Build.VERSION.SDK_INT < 31 || CarData.has(ctx, Manifest.permission.BLUETOOTH_CONNECT)
        add("הרשאת בלוטות'", btOk, (if (btOk) "יש" else "חסרה! בלעדיה אין שמות שירים: אשר ״מכשירים בקרבת מקום״") + " · אנדרואיד ${android.os.Build.VERSION.RELEASE}", if (btOk) "" else "app-settings")
        add("בלוטות' של אנדרואיד", Phone.connectedNames(ctx).isNotEmpty(), Phone.androidBt(ctx) + Errors.seenList(ctx, "btSeen").let { if (it.isEmpty()) "" else " · " + it.joinToString(", ") })
        val songs = MusicSources.learned
        add("הודעות שיר באפליקציות היצרן", songs.isNotEmpty(), if (songs.isEmpty()) "לא נמצאו" else "${songs.size}: " + songs.take(14).joinToString(", "))
        val zl = Errors.seenList(ctx, "zlinkSeen")
        add("מצב CarPlay", Zlink.state == "CONNECTED", when (Zlink.state) { "CONNECTED" -> "מחובר"; "CONNECTING" -> "מתחבר"; "OFF" -> "מנותק"; else -> "עוד לא דיווח" } + (if (zl.isEmpty()) "" else " · " + zl.joinToString(", ")))
        val hot = Zlink.onIphoneHotspot(ctx)
        add("אינטרנט מהאייפון (נקודה אישית)", !hot, if (hot) "פעיל. יכול לתקוע CarPlay אלחוטי" else "לא בשימוש")
        val rev = Errors.seenList(ctx, "reverseSeen")
        add("הילוך אחורי", rev.isNotEmpty(), if (rev.isEmpty()) "המכשיר עוד לא דיווח. שלב לרוורס ובדוק שוב" else "דווח: " + rev.joinToString(", ") + (if (Phone.reversing()) " · עכשיו ברוורס" else ""))
        add("הפס הוחזר אוטומטית", true, "${OverlayService.rescued} פעמים מאז ההדלקה")

        val hasPpl = CarData.has(ctx, Manifest.permission.READ_CONTACTS)
        val ppl = JSONArray(CarData.contacts(ctx)).length()
        add("אנשי קשר (אחרי איחוד)", ppl > 0, if (!hasPpl) "אין הרשאה" else if (ppl == 0) "0 מכל המקורות. הדרך הבטוחה: מסך הטלפון > ״קבלה מהאייפון״" else "$ppl אנשי קשר", if (!hasPpl) "app-settings" else "")
        // one row per place contacts come from, with how many each gave
        for ((name, n) in synchronized(CarData) { LinkedHashMap(CarData.contactSources) }) add("אנשי קשר · $name", n > 0, if (n < 0) "נכשל (ראה שגיאות)" else "$n")
        val pb = Prefs.get(ctx).getString("pbSource", "") ?: ""
        val prov = CarData.makerProviders(ctx)
        add("ספר טלפונים של המכשיר", pb.isNotEmpty(), if (pb.isNotEmpty()) pb else if (prov.isEmpty()) "לא נמצא" else "נמצא אבל ריק: " + prov.joinToString(", "))

        val hasLog = CarData.has(ctx, Manifest.permission.READ_CALL_LOG)
        val rec = JSONArray(CarData.recents(ctx)).length()
        add("שיחות אחרונות", rec > 0, "$rec שיחות" + (if (!hasLog) " · אין הרשאה ליומן" else "") + " · ש-Orbit שמע בעצמו: ${Phone.log().length()}")
        add("שירות הטלפון של Topway", Phone.status.startsWith("מחובר"), Phone.status)
        add("חיבור הטלפון לפי המכשיר", Phone.linked() == true, when (Phone.linked()) { true -> "מחובר"; false -> "לא מחובר. CarPlay אלחוטי מנתק לפעמים את הבלוטות' הרגיל"; null -> "המכשיר לא דיווח" })
        val pseen = Errors.seenList(ctx, "phoneSeen")
        if (pseen.isNotEmpty()) add("אירועי טלפון שנקלטו", true, pseen.joinToString(", "))

        val gps = CarData.gpsOn(ctx)
        val fix = Hub.lastLoc
        add("GPS ומהירות", gps && fix != null, if (!gps) "כבוי" else if (fix == null) "מחכה לקליטה" else "קליטה תקינה")

        val radio = Launcher.findPkg(ctx, Launcher.FIND.getValue("radio"))
        add("רדיו", radio != null, radio ?: "לא נמצאה אפליקציית רדיו")

        val can = CarData.makerPackages(ctx).filter { p -> listOf("can", "carsetting", "canbus", "vehicle", "mcu").any { p.lowercase().contains(it) } }
        add("נתוני רכב (CAN)", can.isNotEmpty(), if (can.isEmpty()) "לא נמצא" else can.joinToString(", "))

        val cp = Launcher.findPkg(ctx, Launcher.FIND.getValue("carplay"))
        add("CarPlay", cp != null, cp ?: "לא נמצא")

        add("הופעה מעל אפליקציות", Settings.canDrawOverlays(ctx), if (Settings.canDrawOverlays(ctx)) "מאושר, הפס יופיע מעל כל אפליקציה" else "חסר אישור, בלעדיו אין פס תחתון", "overlay")
        val lis = MediaListener.enabled(ctx)
        add("גישה להתראות", lis, if (lis) "מאושר: רואים כל נגן, כולל CarPlay" else "חסר. בלעדיה רק בלוטות' ושידורי היצרן. אם האפשרות אפורה: הגדרות > אפליקציות > Orbit Drive > ⋮ > אפשר הגדרות מוגבלות", "notif")
        val sp = MediaListener.sessionPackages()
        add("נגנים פעילים עכשיו", sp.isNotEmpty(), if (sp.isEmpty()) (if (lis) "אין נגן פעיל" else "צריך גישה להתראות") else sp.joinToString(", "))
        for ((name, ok, info) in MusicSources.report()) add(name, ok, info)
        val phone = MusicSources.phoneName()
        add("טלפון מחובר בבלוטות'", phone.isNotEmpty(), phone.ifEmpty { "לא זוהה חיבור מאז ההדלקה" })
        add("TWUtil של Topway", true, if (MusicSources.twUtilPresent()) "קיים במכשיר (לא בשימוש, כדי לא לשנות הגדרות ברכב)" else "לא קיים")
        add("בהירות המכשיר", Settings.System.canWrite(ctx), if (Settings.System.canWrite(ctx)) "מאושר" else "רק בתוך Orbit. באישור אחד היא תעבוד בכל המכשיר", "write-settings")
        val female = Speech.isFemale()
        add("קול הברכה", Speech.ready() && female,
            if (!Speech.ready()) "מנוע הדיבור עוד לא מוכן" else if (female) "קול: ${Speech.voiceName}" else "קול: ${Speech.voiceName.ifEmpty { "ברירת מחדל" }}. אין קול נשי מותקן: התקן קולות של Google (אנגלית)", "tts")
        val eqOk = Controls.eqSupported(ctx)
        add("אקולייזר ובס של המכשיר", eqOk, if (eqOk) "פעיל: ההגדרות בצליל עובדות" else "המכשיר לא מאפשר. שורות האקולייזר מוסתרות")
        val wxAt = Prefs.get(ctx).getLong("wxAt", 0L)
        add("מזג אוויר", wxAt > 0 && System.currentTimeMillis() - wxAt < 3 * 3600_000L,
            if (wxAt == 0L) "עוד לא התקבל (צריך אינטרנט ומיקום)" else "עודכן " + android.text.format.DateFormat.format("HH:mm dd/MM", wxAt))
        val lastGreet = Prefs.get(ctx).getLong("lastGreet", 0L)
        add("ברכה אחרונה", lastGreet > 0, if (lastGreet == 0L) "עוד לא" else android.text.format.DateFormat.format("HH:mm dd/MM", lastGreet).toString() + " · בכל התנעה, לא יותר מפעם ב-5 דקות")

        OverlayService.where.takeIf { it.isNotEmpty() }?.let { add("מקום הפס התחתון", true, it) }
        val media = Errors.seenList(ctx, "mediaSeen")
        add("מקורות מוזיקה שזוהו", media.isNotEmpty(), if (media.isEmpty()) "עוד לא זוהה נגן. הפעל שיר ובדוק שוב" else media.joinToString(", "))

        val nseen = Errors.seenList(ctx, "notifSeen")
        if (nseen.isNotEmpty()) add("התראות בזמן נגינה", true, nseen.take(12).joinToString(" | "))
        val audioPk = ctx.packageManager.getInstalledPackages(0).map { it.packageName }.filter { n -> listOf("music", "bt", "bluetooth", "audio", "media", "a2dp").any { n.lowercase().contains(it) } }
        add("אפליקציות שמע ובלוטות'", true, audioPk.joinToString(", ").ifEmpty { "—" })

        val barAt = Prefs.get(ctx).getLong("barShownAt", 0L)
        add("הפס הופיע לאחרונה", barAt > 0, if (barAt == 0L) "עוד לא" else android.text.format.DateFormat.format("HH:mm dd/MM", barAt).toString())

        val errs = Errors.list(ctx)
        add("שגיאות אחרונות", errs.isEmpty(), if (errs.isEmpty()) "אין" else errs.joinToString(" | "))

        val maker = CarData.makerPackages(ctx)
        add("אפליקציות יצרן", true, maker.joinToString(", ").ifEmpty { "—" })

        val web = maxOf(Prefs.get(ctx).getInt("webVersion", 0), Web.bundledVersion(ctx))
        add("גרסה", true, "אפליקציה ${BuildConfig.VERSION_NAME} · עיצוב $web")
        return out.toString()
    }
}
