package ro.ak.vodunify.core.imports

import android.content.ContentValues
import android.net.Uri
import android.os.Bundle
import org.json.JSONObject
import ro.ak.vodimport.WebLoginActivity
import java.io.File

class ServiceHistoryActivity : WebLoginActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        WebImportProcess.cancelScheduledExit()
        WebImportProcess.activeActivities.incrementAndGet()
        super.onCreate(savedInstanceState)
    }

    override fun onDestroy() {
        WebImportProcess.activeActivities.decrementAndGet()
        super.onDestroy()
        WebImportProcess.scheduleExitIfIdle()
    }

    override fun saveHistory(service: String, payload: JSONObject): String {
        val dir = WebImportProcess.inboxDir(applicationContext).apply { mkdirs() }
        val name = "${System.currentTimeMillis()}-${System.nanoTime()}.json"
        val tmp = File(dir, "$name.tmp")
        val target = File(dir, name)
        tmp.writeText(payload.put("service", service).put("route", "RO").toString())
        if (!tmp.renameTo(target)) throw IllegalStateException("Nu am putut salva istoricul temporar.")

        val uri = Uri.parse("content://${packageName}.scrobble/history_file")
        val values = ContentValues().apply {
            put("file", name)
            put("service", service)
        }
        val response = runCatching { contentResolver.insert(uri, values) }.getOrNull()
        val count = response?.lastPathSegment?.toIntOrNull()
            ?: run {
                runCatching { target.delete() }
                throw IllegalStateException("Nu am putut trimite istoricul către aplicația principală.")
            }
        if (count == 0) return "Istoricul acestui profil este gol."
        return "$count vizionări în coadă. Vezi progresul în Setări → Istoric din servicii."
    }
}
