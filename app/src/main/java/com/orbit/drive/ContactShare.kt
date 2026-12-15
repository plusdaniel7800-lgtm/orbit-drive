package com.orbit.drive

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.net.Inet4Address
import java.net.NetworkInterface
import java.security.SecureRandom

/**
 * Contacts straight from the phone, for units that do not get them over Bluetooth: the phone opens a page on the unit
 * (same Wi-Fi, or the unit on the phone's hotspot) and gives it the exported contacts file. Open only while the user asked
 * for it on the screen, ten minutes at most, and only with the code shown there.
 */
object ContactShare {
    private var server: ShareServer? = null
    private val main = Handler(Looper.getMainLooper())
    private val end = Runnable { stop() }

    /** Opens the page and tells the screen its address and code: window.onShare({url, code}) or ({error}). */
    fun start(ctx: Context) {
        stop()
        val ip = address()
        if (ip == null) { tell(JSONObject().put("error", "net")); return }
        val code = (100000 + SecureRandom().nextInt(900000)).toString()
        val s = ShareServer(code, { PAGE }) { text ->
            val n = try { CarData.importText(ctx, text) } catch (e: Exception) { Errors.add(ctx, "import: " + e.message); 0 }
            if (n > 0) {
                (Hub.activity?.get() as? MainActivity)?.refreshPeople()
                tell(JSONObject().put("done", n))
            }
            n
        }
        val port = try { s.start(8080, ip) } catch (e: Exception) { try { s.start(0, ip) } catch (e2: Exception) { Errors.add(ctx, "share: " + e2.message); tell(JSONObject().put("error", "port")); return } }
        server = s
        tell(JSONObject().put("url", "$ip:$port").put("code", code))
        main.postDelayed(end, 10 * 60_000L)
    }

    fun stop() {
        main.removeCallbacks(end)
        server?.stop()
        server = null
    }

    private fun tell(o: JSONObject) = Hub.jsMain("window.onShare&&onShare($o)")

    /** The unit's address on Wi-Fi or on its own hotspot; not the SIM's, which a phone cannot reach. */
    private fun address(): String? = try {
        NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
            .sortedBy { i -> listOf("wlan", "ap", "swlan", "softap", "eth", "usb", "rndis", "bt-pan").indexOfFirst { i.name.startsWith(it) }.let { if (it < 0) 99 else it } }
            .filterNot { i -> listOf("rmnet", "ccmni", "seth", "sipa", "tun", "ppp", "dummy").any { i.name.startsWith(it) } }
            .flatMap { it.inetAddresses.toList() }
            .firstOrNull { it is Inet4Address && it.isSiteLocalAddress }?.hostAddress
    } catch (e: Exception) { null }

    /** The page on the phone. Pictures are dropped before sending: only names and numbers are used, and the file gets small. */
    private val PAGE = """<!DOCTYPE html><html lang="he" dir="rtl"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>Orbit Drive</title>
<style>body{font:17px -apple-system,system-ui,sans-serif;background:#0b0d11;color:#eef0f4;margin:0;padding:26px 20px;max-width:520px;margin:auto}h1{font-size:25px}ol{line-height:1.65;padding-inline-start:22px;color:#c6cbd4}label{display:block;margin:20px 0 8px}input{width:100%;box-sizing:border-box;font-size:20px;padding:14px;border-radius:14px;border:1px solid #39404c;background:#171a21;color:#fff}button{width:100%;margin-top:22px;font-size:20px;font-weight:600;padding:16px;border:0;border-radius:16px;background:#e02a40;color:#fff}button:disabled{opacity:.5}#m{margin-top:18px;font-size:19px;min-height:26px}</style></head><body>
<h1>אנשי הקשר לרכב</h1><ol><li>באייפון: אנשי קשר › רשימות</li><li>לחיצה ארוכה על ״כל אנשי הקשר״ › ייצוא › שמירה ב״קבצים״</li><li>כאן: לבחור את הקובץ, להקליד את הקוד מהמסך ברכב ולשלוח</li></ol>
<label for="f">קובץ אנשי הקשר</label><input id="f" type="file" accept=".vcf,text/vcard,text/x-vcard"><label for="c">הקוד מהמסך ברכב</label><input id="c" inputmode="numeric" maxlength="6" autocomplete="off"><button id="b">שליחה לרכב</button><div id="m" role="status"></div>
<script>var b=document.getElementById('b'),m=document.getElementById('m');b.onclick=function(){var f=document.getElementById('f').files[0],c=document.getElementById('c').value.trim();if(!f){m.textContent='צריך לבחור קובץ';return}if(!/^\d{6}$/.test(c)){m.textContent='הקוד הוא 6 ספרות';return}b.disabled=true;m.textContent='שולח…';
var r=new FileReader();r.onload=function(){var out=[],skip=false;String(r.result).split(/\r\n|\r|\n/).forEach(function(l){if(skip&&/^[ \t]/.test(l))return;skip=/^([\w-]+\.)?(PHOTO|LOGO|SOUND|KEY)[;:]/i.test(l);if(!skip)out.push(l)});
fetch('/up?code='+c,{method:'POST',body:out.join('\n')}).then(function(a){return a.text().then(function(t){b.disabled=false;m.textContent=a.status===403?'הקוד לא נכון, או שהמסך ברכב נסגר':a.ok&&+t>0?'נשמרו '+t+' מספרים ברכב. אפשר לסגור את הדף':'לא נמצאו אנשי קשר בקובץ הזה'})}).catch(function(){b.disabled=false;m.textContent='השליחה נכשלה. הטלפון והמכשיר ברכב צריכים להיות באותה רשת'})};r.onerror=function(){b.disabled=false;m.textContent='לא ניתן לקרוא את הקובץ'};r.readAsText(f)}</script></body></html>"""
}
