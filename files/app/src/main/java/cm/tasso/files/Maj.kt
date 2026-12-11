package cm.tasso.files

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.provider.Settings
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/** Mise à jour de TASSO' Files depuis l'application (fichiers publiés sur GitHub). */
object Maj {
    private const val BASE = "https://github.com/taflo062016-oss/TASSO-programmes/releases/download/files/"
    private val fil = Executors.newSingleThreadExecutor()
    @Volatile var annule = false
    private fun progression(lu: Long, total: Long, texte: String) =
        emettre(JSONObject().put("etape", "progression").put("lu", lu).put("total", total).put("texte", texte))

    fun emettre(o: JSONObject) = Bus.emettre(o.put("type", "maj"))
    private fun message(m: String) = emettre(JSONObject().put("etape", "info").put("message", m))

    private fun ouvrir(url: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20000; readTimeout = 60000; instanceFollowRedirects = true
            setRequestProperty("Cache-Control", "no-cache")
        }

    fun verifier(c: Context) = fil.execute {
        val i = c.packageManager.getPackageInfo(c.packageName, 0)
        try {
            val cx = ouvrir(BASE + "version.json?t=" + System.currentTimeMillis())
            if (cx.responseCode != 200) throw IllegalStateException("serveur indisponible (${cx.responseCode})")
            val j = JSONObject(cx.inputStream.bufferedReader().readText()); cx.disconnect()
            emettre(JSONObject().put("etape", "verif").put("disponible", j.optLong("versionCode") > i.longVersionCode)
                .put("version", j.optString("versionName")).put("actuelle", i.versionName ?: "?").put("notes", j.optString("notes")))
        } catch (e: Exception) {
            emettre(JSONObject().put("etape", "verif").put("erreur", "Vérification impossible : vérifiez la connexion Internet (${e.message})"))
        }
    }

    fun installer(a: MainActivity) {
        if (!a.packageManager.canRequestPackageInstalls()) {
            message("Autorisez « TASSO' Files » à installer des applications (interrupteur), revenez, puis relancez Aide › Rechercher une mise à jour.")
            a.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${a.packageName}")))
            return
        }
        val ctx = a.applicationContext
        annule = false
        fil.execute {
            try {
                val f = File(ctx.cacheDir, "maj.apk")
                progression(0, 0, "Connexion au serveur…")
                val cx = ouvrir(BASE + "TASSO-Files.apk")
                if (cx.responseCode != 200) throw IllegalStateException("téléchargement refusé (${cx.responseCode})")
                val total = cx.contentLengthLong
                var lu = 0L; var dernier = 0L
                cx.inputStream.use { inp -> f.outputStream().use { out ->
                    val buf = ByteArray(32 * 1024)
                    while (true) {
                        if (annule) { cx.disconnect(); f.delete(); emettre(JSONObject().put("etape", "annule")); return@execute }
                        val n = inp.read(buf); if (n < 0) break
                        out.write(buf, 0, n); lu += n
                        val t = System.currentTimeMillis()
                        if (t - dernier > 200) { dernier = t; progression(lu, total, "Téléchargement…") }
                    }
                } }
                cx.disconnect()
                progression(lu, if (total > 0) total else lu, "Téléchargement terminé")
                emettre(JSONObject().put("etape", "installation"))
                val pi = ctx.packageManager.packageInstaller
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                val id = pi.createSession(params)
                pi.openSession(id).use { s ->
                    f.inputStream().use { inp -> s.openWrite("base.apk", 0, f.length()).use { o -> inp.copyTo(o); s.fsync(o) } }
                    val retour = PendingIntent.getBroadcast(ctx, id, Intent(ctx, ResultatMaj::class.java),
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
                    s.commit(retour.intentSender)
                }
            } catch (e: Exception) { emettre(JSONObject().put("etape", "erreur").put("message", "Mise à jour impossible : ${e.message}")) }
        }
    }
}

class ResultatMaj : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val i = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                context.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            PackageInstaller.STATUS_SUCCESS -> { File(context.cacheDir, "maj.apk").delete() }
            PackageInstaller.STATUS_FAILURE_ABORTED -> Maj.emettre(JSONObject().put("etape", "info").put("message", "Mise à jour annulée."))
            PackageInstaller.STATUS_FAILURE_BLOCKED -> Maj.emettre(JSONObject().put("etape", "info").put("message", "Mise à jour bloquée (Play Protect ?). Désactivez-le quelques minutes et recommencez."))
            else -> Maj.emettre(JSONObject().put("etape", "info").put("message",
                "Échec de la mise à jour : " + (intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "erreur inconnue")))
        }
    }
}
