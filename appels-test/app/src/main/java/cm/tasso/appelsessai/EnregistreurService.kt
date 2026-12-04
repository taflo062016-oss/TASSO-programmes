package cm.tasso.appelsessai

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.content.pm.PackageManager
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import android.view.accessibility.AccessibilityEvent
import android.widget.Toast
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Service d'accessibilité : il surveille l'état des appels et enregistre
 * pendant la conversation avec la méthode choisie dans l'écran principal.
 */
class EnregistreurService : AccessibilityService() {

    private val main = Handler(Looper.getMainLooper())
    private var recorder: MediaRecorder? = null
    private var fichier: File? = null
    private var methode: Methode? = null
    private var telephonie: TelephonyManager? = null
    private var ecouteur: TelephonyCallback? = null

    private var niveauMax = 0
    private var niveauSomme = 0L
    private var mesures = 0

    private val mesureNiveau = object : Runnable {
        override fun run() {
            val r = recorder ?: return
            try {
                val a = r.maxAmplitude
                if (a > niveauMax) niveauMax = a
                niveauSomme += a
                mesures++
            } catch (_: Exception) { }
            main.postDelayed(this, 300)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        if (checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, "TASSO' Appels : autorisez d'abord « Téléphone » dans l'application.", Toast.LENGTH_LONG).show()
            return
        }
        val tm = getSystemService(TelephonyManager::class.java)
        val cb = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
            override fun onCallStateChanged(state: Int) {
                when (state) {
                    TelephonyManager.CALL_STATE_OFFHOOK -> main.postDelayed({ demarrer() }, 1000)
                    TelephonyManager.CALL_STATE_IDLE -> arreter()
                }
            }
        }
        tm.registerTelephonyCallback(mainExecutor, cb)
        telephonie = tm
        ecouteur = cb
    }

    private fun demarrer() {
        if (recorder != null || !Reglages.actif(this)) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            Reglages.setDerniereErreur(this, "Micro non autorisé.")
            return
        }
        val m = Reglages.methode(this)
        val horodatage = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.FRANCE).format(Date())
        val f = File(Reglages.dossier(this), "appel_${horodatage}_${m.code}.m4a")
        val r = MediaRecorder(this)
        try {
            r.setAudioSource(m.source)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioChannels(1)
            r.setAudioSamplingRate(44100)
            r.setAudioEncodingBitRate(96000)
            r.setOutputFile(f.absolutePath)
            r.prepare()
            r.start()
        } catch (e: Exception) {
            try { r.release() } catch (_: Exception) { }
            f.delete()
            val msg = "Méthode « ${m.libelle} » refusée par le téléphone (${e.javaClass.simpleName})."
            Reglages.setDerniereErreur(this, msg)
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
            return
        }
        recorder = r
        fichier = f
        methode = m
        niveauMax = 0; niveauSomme = 0; mesures = 0
        main.post(mesureNiveau)
        Toast.makeText(this, "Enregistrement en cours (${m.code})", Toast.LENGTH_SHORT).show()
    }

    private fun arreter() {
        main.removeCallbacksAndMessages(null)
        val r = recorder ?: return
        recorder = null
        try { r.stop() } catch (_: Exception) { }
        try { r.release() } catch (_: Exception) { }
        val f = fichier ?: return
        if (f.length() < 1024) { f.delete(); return }
        val moyenne = if (mesures > 0) (niveauSomme / mesures).toInt() else 0
        Reglages.setInfo(this, f.name, "${methode?.libelle ?: ""}|$niveauMax|$moyenne")
        Toast.makeText(this, "Enregistrement terminé : ouvrez TASSO' Appels pour l'écouter.", Toast.LENGTH_LONG).show()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) { }
    override fun onInterrupt() { }

    override fun onDestroy() {
        arreter()
        ecouteur?.let { telephonie?.unregisterTelephonyCallback(it) }
        super.onDestroy()
    }
}
