package cm.tasso.caller

import android.content.Context
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/** Annonce vocale du nom de l'appelant pendant la sonnerie (jamais en mode incognito : décidé côté interface). */
object Annonceur {
    private var tts: TextToSpeech? = null
    private var pret = false
    private var enAttente: (() -> Unit)? = null
    private val h = Handler(Looper.getMainLooper())
    private var tours = 0

    private fun preparer(ctx: Context, ensuite: () -> Unit) {
        if (pret && tts != null) { ensuite(); return }
        enAttente = ensuite
        if (tts == null) tts = TextToSpeech(ctx.applicationContext) { st ->
            if (st == TextToSpeech.SUCCESS) { pret = true; tts?.language = Locale.FRANCE; enAttente?.invoke(); enAttente = null }
        }
    }

    private fun regler(ctx: Context) {
        val t = tts ?: return
        val nom = Reglages.voixNom(ctx)
        if (nom.isNotBlank()) t.voices?.firstOrNull { it.name == nom }?.let { t.voice = it } else t.language = Locale.FRANCE
        t.setPitch(Reglages.voixHauteur(ctx))
        t.setSpeechRate(Reglages.voixVitesse(ctx))
    }

    /** Dit le texte sur le flux de la sonnerie (respecte le volume et le mode silencieux) ; flux média pour l'essai. */
    fun dire(ctx: Context, texte: String, essai: Boolean = false) = preparer(ctx) {
        regler(ctx)
        val p = Bundle().apply { putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, if (essai) AudioManager.STREAM_MUSIC else AudioManager.STREAM_RING) }
        tts?.speak(texte, TextToSpeech.QUEUE_FLUSH, p, "annonce")
    }

    /** Annonce l'appelant, répétée jusqu'à 3 fois tant que ça sonne. */
    fun annoncerAppel(ctx: Context, num: String, nom: String?, sonne: () -> Boolean) {
        if (!Reglages.annonce(ctx)) return
        arreter()
        val texte = when {
            !nom.isNullOrBlank() -> "Appel de $nom"
            num.isBlank() -> "Appel d'un numéro masqué"
            else -> "Appel du " + num.filter { it.isDigit() }.takeLast(9).chunked(2).joinToString(" ")
        }
        tours = 0
        val r = object : Runnable { override fun run() {
            if (!sonne() || tours >= 3) return
            tours++; dire(ctx, texte); h.postDelayed(this, 6000)
        } }
        h.postDelayed(r, 1200)
    }

    fun arreter() { h.removeCallbacksAndMessages(null); try { tts?.stop() } catch (_: Exception) { } }

    /** Voix françaises installées sur le téléphone. */
    fun voix(ctx: Context): String {
        if (!pret) { h.post { preparer(ctx) { } }; return "[]" }
        val l = JSONArray()
        tts?.voices?.filter { it.locale.language == "fr" }?.sortedBy { it.name }?.forEach {
            l.put(JSONObject().put("nom", it.name).put("pays", it.locale.country).put("reseau", it.isNetworkConnectionRequired))
        }
        return l.toString()
    }
}
