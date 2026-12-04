package cm.tasso.appelsessai

import android.content.Context
import android.media.MediaRecorder
import java.io.File

/** Méthodes d'enregistrement à essayer (source audio Android). */
data class Methode(val code: String, val source: Int, val libelle: String)

object Reglages {
    val METHODES = listOf(
        Methode("RECO", MediaRecorder.AudioSource.VOICE_RECOGNITION, "1 · Reconnaissance vocale (souvent la meilleure)"),
        Methode("MICRO", MediaRecorder.AudioSource.MIC, "2 · Micro standard"),
        Methode("COMM", MediaRecorder.AudioSource.VOICE_COMMUNICATION, "3 · Communication vocale"),
        Methode("CAMERA", MediaRecorder.AudioSource.CAMCORDER, "4 · Micro de la caméra"),
        Methode("BRUT", MediaRecorder.AudioSource.UNPROCESSED, "5 · Son brut"),
        Methode("APPEL", MediaRecorder.AudioSource.VOICE_CALL, "6 · Ligne d'appel (souvent refusée)")
    )

    private fun prefs(c: Context) = c.getSharedPreferences("reglages", Context.MODE_PRIVATE)

    fun actif(c: Context) = prefs(c).getBoolean("actif", true)
    fun setActif(c: Context, v: Boolean) = prefs(c).edit().putBoolean("actif", v).apply()

    fun methode(c: Context): Methode {
        val code = prefs(c).getString("methode", "RECO")
        return METHODES.firstOrNull { it.code == code } ?: METHODES[0]
    }
    fun setMethode(c: Context, code: String) = prefs(c).edit().putString("methode", code).apply()

    fun setInfo(c: Context, fichier: String, info: String) =
        prefs(c).edit().putString("info_$fichier", info).apply()
    fun info(c: Context, fichier: String) = prefs(c).getString("info_$fichier", "") ?: ""

    fun setDerniereErreur(c: Context, e: String) = prefs(c).edit().putString("erreur", e).apply()
    fun derniereErreur(c: Context) = prefs(c).getString("erreur", "") ?: ""

    fun dossier(c: Context): File {
        val d = File(c.getExternalFilesDir(null), "enregistrements")
        d.mkdirs()
        return d
    }
}
