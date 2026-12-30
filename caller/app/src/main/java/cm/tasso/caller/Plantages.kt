package cm.tasso.caller

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Journal des incidents : plantages, blocages (ANR), arrêts par manque de mémoire, erreurs de l'interface. */
object Plantages {
    private var installe = false
    private fun fichier(ctx: Context) = File(ctx.filesDir, "incidents.txt")
    private fun heure(t: Long = System.currentTimeMillis()) = SimpleDateFormat("dd/MM/yyyy HH:mm:ss", Locale.FRANCE).format(Date(t))
    private fun version(ctx: Context) = try { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "?" } catch (_: Exception) { "?" }

    fun installer(ctx: Context) {
        if (installe) return; installe = true
        val app = ctx.applicationContext
        val defaut = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try { noter(app, "PLANTAGE (fil ${t.name})\n" + android.util.Log.getStackTraceString(e).lines().take(25).joinToString("\n")) } catch (_: Exception) { }
            defaut?.uncaughtException(t, e)
        }
    }

    @Synchronized fun noter(ctx: Context, texte: String) {
        val f = fichier(ctx)
        if (f.length() > 150_000) f.writeText(f.readText().takeLast(80_000))
        f.appendText("──── ${heure()} · v${version(ctx)} · Android ${Build.VERSION.RELEASE}\n$texte\n\n")
    }

    /** Ce qu'Android a retenu des derniers arrêts de l'application (Android 11 et plus). */
    private fun arretsSysteme(ctx: Context): String {
        if (Build.VERSION.SDK_INT < 30) return ""
        return try {
            val am = ctx.getSystemService(ActivityManager::class.java)
            val raisons = am.getHistoricalProcessExitReasons(ctx.packageName, 0, 10)
            raisons.filter { it.reason !in setOf(ApplicationExitInfo.REASON_USER_REQUESTED, ApplicationExitInfo.REASON_USER_STOPPED, ApplicationExitInfo.REASON_EXIT_SELF, ApplicationExitInfo.REASON_PACKAGE_UPDATED) }
                .joinToString("\n") { "• ${heure(it.timestamp)} : ${libelle(it.reason)}${if (it.description.isNullOrBlank()) "" else " (" + it.description + ")"}" }
        } catch (_: Exception) { "" }
    }
    private fun libelle(r: Int) = when (r) {
        ApplicationExitInfo.REASON_CRASH -> "plantage de l'application"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "plantage interne (moteur web ou système)"
        ApplicationExitInfo.REASON_ANR -> "blocage : l'application ne répondait plus"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "fermée par Android, mémoire insuffisante"
        ApplicationExitInfo.REASON_SIGNALED -> "arrêtée par le système"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "fermée : trop de batterie ou de processeur utilisé"
        ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "un composant dont elle dépend s'est arrêté"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "fermée après un changement d'autorisation"
        ApplicationExitInfo.REASON_FREEZER -> "gelée par Android en arrière-plan"
        else -> "arrêt (code $r)"
    }

    fun lire(ctx: Context): String {
        val s = arretsSysteme(ctx)
        val f = fichier(ctx)
        val j = if (f.exists()) f.readText().takeLast(30_000) else ""
        return (if (s.isNotEmpty()) "Derniers arrêts relevés par Android :\n$s\n\n" else "") + j
    }
    fun effacer(ctx: Context) { fichier(ctx).delete() }
}
