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
        fun add(name: String, ok: Boolean, info: String) {
            out.put(JSONObject().put("name", name).put("ok", ok).put("info", info))
        }

        val hasPpl = CarData.has(ctx, Manifest.permission.READ_CONTACTS)
        val ppl = JSONArray(CarData.contacts(ctx)).length()
        add("אנשי קשר", ppl > 0, if (!hasPpl) "אין הרשאה" else if (ppl == 0) "0, אולי שמורים רק אצל היצרן" else "$ppl אנשי קשר")

        val pb = Prefs.get(ctx).getString("pbSource", "") ?: ""
        val prov = CarData.makerProviders(ctx)
        add("ספר טלפונים של המכשיר", pb.isNotEmpty(), if (pb.isNotEmpty()) pb else if (prov.isEmpty()) "לא נמצא" else prov.joinToString(", "))

        val hasLog = CarData.has(ctx, Manifest.permission.READ_CALL_LOG)
        val rec = JSONArray(CarData.recents(ctx)).length()
        add("שיחות אחרונות", rec > 0, if (!hasLog) "אין הרשאה" else "$rec שיחות")

        val gps = CarData.gpsOn(ctx)
        val fix = Hub.lastLoc
        add("GPS ומהירות", gps && fix != null, if (!gps) "כבוי" else if (fix == null) "מחכה לקליטה" else "קליטה תקינה")

        val radio = Launcher.findPkg(ctx, Launcher.FIND.getValue("radio"))
        add("רדיו", radio != null, radio ?: "לא נמצאה אפליקציית רדיו")

        val can = CarData.makerPackages(ctx).filter { p -> listOf("can", "carsetting", "canbus", "vehicle", "mcu").any { p.lowercase().contains(it) } }
        add("נתוני רכב (CAN)", can.isNotEmpty(), if (can.isEmpty()) "לא נמצא" else can.joinToString(", "))

        val cp = Launcher.findPkg(ctx, Launcher.FIND.getValue("carplay"))
        add("CarPlay", cp != null, cp ?: "לא נמצא")

        add("הפס מעל אפליקציות", Settings.canDrawOverlays(ctx), if (Settings.canDrawOverlays(ctx)) "מאושר" else "צריך אישור")
        add("השיר שמתנגן", MediaListener.enabled(ctx), if (MediaListener.enabled(ctx)) "מאושר" else "צריך אישור גישה להתראות")
        add("בהירות המכשיר", Settings.System.canWrite(ctx), if (Settings.System.canWrite(ctx)) "מאושר" else "רק בתוך Orbit")
        add("קול הברכה", Speech.ready(), if (Speech.voiceName.isNotEmpty()) Speech.voiceName else "קול ברירת מחדל")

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
