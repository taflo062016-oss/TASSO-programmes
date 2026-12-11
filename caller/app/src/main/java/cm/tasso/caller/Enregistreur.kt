package cm.tasso.caller

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.media.MediaRecorder
import android.view.accessibility.AccessibilityEvent
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Réglages partagés entre l'interface (JavaScript) et la partie Android. */
object Reglages {
    private fun p(c: Context) = c.getSharedPreferences("natif", Context.MODE_PRIVATE)

    fun enregistrer(c: Context, json: String) {
        val o = JSONObject(json)
        val arn = o.optJSONArray("arnaques") ?: JSONArray()
        val liste = (0 until arn.length()).joinToString(",") { arn.getString(it) }
        p(c).edit()
            .putBoolean("autoInconnus", o.optBoolean("autoInconnus", true))
            .putBoolean("bloquerArnaques", o.optBoolean("bloquerArnaques", false))
            .putBoolean("chiffrer", o.optBoolean("chiffrer", true))
            .putString("methode", o.optString("methode", "Reconnaissance vocale"))
            .putString("arnaques", liste)
            .putString("manqueMode", o.optString("manqueMode", "notification"))
            .putString("manqueCible", o.optString("manqueCible", "contacts"))
            .putString("manqueTexte", o.optString("manqueTexte", ""))
            .putBoolean("annonce", o.optBoolean("annonce", false))
            .putString("voixNom", o.optString("voixNom", ""))
            .putFloat("voixHauteur", o.optDouble("voixHauteur", 1.0).toFloat())
            .putFloat("voixVitesse", o.optDouble("voixVitesse", 1.0).toFloat())
            .apply()
    }

    fun autoInconnus(c: Context) = p(c).getBoolean("autoInconnus", true)
    fun annonce(c: Context) = p(c).getBoolean("annonce", false)
    fun voixNom(c: Context) = p(c).getString("voixNom", "") ?: ""
    fun voixHauteur(c: Context) = p(c).getFloat("voixHauteur", 1f)
    fun voixVitesse(c: Context) = p(c).getFloat("voixVitesse", 1f)
    fun bloquerArnaques(c: Context) = p(c).getBoolean("bloquerArnaques", false)
    fun chiffrer(c: Context) = p(c).getBoolean("chiffrer", true)
    fun estArnaque(c: Context, num: String): Boolean {
        val d = num.filter { it.isDigit() }.takeLast(9)
        if (d.length < 6) return false
        return (p(c).getString("arnaques", "") ?: "").split(",").any { it.isNotBlank() && (it == d || d.endsWith(it) || it.endsWith(d)) }
    }
    fun source(c: Context): Int = when (p(c).getString("methode", "")) {
        "Micro standard" -> MediaRecorder.AudioSource.MIC
        "Communication vocale" -> MediaRecorder.AudioSource.VOICE_COMMUNICATION
        else -> MediaRecorder.AudioSource.VOICE_RECOGNITION
    }
}

/** Service d'accessibilité : c'est lui qui a le droit d'enregistrer pendant un appel. */
class EnregistreurService : AccessibilityService() {
    companion object { @Volatile var instance: EnregistreurService? = null }
    override fun onServiceConnected() { super.onServiceConnected(); instance = this }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) { }
    override fun onInterrupt() { }
    override fun onDestroy() { Enregistreur.arreter(); instance = null; super.onDestroy() }
}

/** Un seul fichier par appel ; « Arrêter » met en pause, « Enregistrer » reprend. */
object Enregistreur {
    private var recorder: MediaRecorder? = null
    private var fichier: File? = null
    private var dureeMs = 0L
    private var segmentDebut = 0L
    var actif = false; private set
    var auto = false

    /** Renvoie "ok" ou un message d'erreur en français. */
    fun demarrer(): String {
        val s = EnregistreurService.instance
            ?: return "Enregistreur inactif : ouvrez Outils › Configuration du téléphone, étape 3 (Accessibilité)."
        if (actif) return "ok"
        val r = recorder
        if (r != null) {
            return try { r.resume(); segmentDebut = System.currentTimeMillis(); actif = true; "ok" }
            catch (e: Exception) { "Reprise impossible : ${e.message}" }
        }
        val f = File(s.cacheDir, "enreg_${System.currentTimeMillis()}.m4a")
        val nr = MediaRecorder(s)
        return try {
            nr.setAudioSource(Reglages.source(s))
            nr.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            nr.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            nr.setAudioChannels(1)
            nr.setAudioSamplingRate(44100)
            nr.setAudioEncodingBitRate(96000)
            nr.setOutputFile(f.absolutePath)
            nr.prepare()
            nr.start()
            recorder = nr; fichier = f; dureeMs = 0; segmentDebut = System.currentTimeMillis(); actif = true
            "ok"
        } catch (e: Exception) {
            try { nr.release() } catch (_: Exception) { }
            f.delete()
            "Le téléphone refuse l'enregistrement (${e.javaClass.simpleName})."
        }
    }

    fun pause(): String {
        val r = recorder ?: return "ok"
        if (!actif) return "ok"
        return try { r.pause(); dureeMs += System.currentTimeMillis() - segmentDebut; actif = false; "ok" }
        catch (e: Exception) { "Pause impossible : ${e.message}" }
    }

    /** Termine l'enregistrement : renvoie (nom du fichier temporaire, durée en secondes) ou null. */
    fun arreter(): Pair<String, Int>? {
        val r = recorder ?: return null
        if (actif) dureeMs += System.currentTimeMillis() - segmentDebut
        try { r.stop() } catch (_: Exception) { }
        try { r.release() } catch (_: Exception) { }
        recorder = null; actif = false; auto = false
        val f = fichier ?: return null
        fichier = null
        if (!f.exists() || f.length() < 1024 || dureeMs < 1000) { f.delete(); return null }
        return Pair(f.name, (dureeMs / 1000).toInt())
    }
}
