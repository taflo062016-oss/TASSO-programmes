package cm.tasso.caller

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.role.RoleManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.print.PrintManager
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONObject

/** Écran unique : l'interface TASSO' caller (HTML) reliée au téléphone par le « Pont ». */
class MainActivity : Activity() {
    private lateinit var web: WebView
    private var choixFichier: ValueCallback<Array<Uri>>? = null
    private var vueImpression: WebView? = null
    var numeroAComposer: String? = null
    var assistantDemande = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lireIntent(intent)
        majEcranVerrouille()
        web = WebView(this)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.allowFileAccess = true
        web.settings.mediaPlaybackRequiresUserGesture = false
        web.addJavascriptInterface(Pont(this), "Android")
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String?) {
                Telephonie.ecouteur = { json ->
                    web.evaluateJavascript("window.tasso && tasso.evenement($json)", null)
                    majEcranVerrouille()
                }
                web.evaluateJavascript("window.tasso && JSON.parse(Android.synchro()).forEach(e=>tasso.evenement(e))", null)
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(v: WebView?, cb: ValueCallback<Array<Uri>>?, p: FileChooserParams?): Boolean {
                choixFichier?.onReceiveValue(null)
                choixFichier = cb
                return try {
                    startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), 20); true
                } catch (e: Exception) { choixFichier = null; false }
            }
        }
        setContentView(web)
        web.loadUrl("file:///android_asset/index.html")
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        lireIntent(intent)
        majEcranVerrouille()
        if (assistantDemande) { assistantDemande = false; web.evaluateJavascript("window.tasso && tasso.evenement({type:'assistant'})", null) }
        numeroAComposer?.let { n ->
            numeroAComposer = null
            web.evaluateJavascript("window.tasso && tasso.evenement(${JSONObject().put("type", "composer").put("num", n)})", null)
        }
    }

    private fun lireIntent(i: Intent?) {
        if (i?.action == "cm.tasso.caller.ASSISTANT") assistantDemande = true
        if (i?.action == "cm.tasso.caller.APPELER") {
            i!!.data?.schemeSpecificPart?.let { n ->
                try { if (checkSelfPermission(Manifest.permission.CALL_PHONE) == android.content.pm.PackageManager.PERMISSION_GRANTED)
                    getSystemService(android.telecom.TelecomManager::class.java).placeCall(Uri.fromParts("tel", n, null), Bundle()) } catch (_: Exception) { }
            }
            i!!.data = null
            return
        }
        val d = i?.data
        if (d != null && d.scheme == "tel") numeroAComposer = d.schemeSpecificPart
    }

    /** Pendant un appel, l'écran s'affiche même quand le téléphone est verrouillé. */
    private fun majEcranVerrouille() {
        val enAppel = Telephonie.appel != null
        setShowWhenLocked(enAppel)
        setTurnScreenOn(enAppel)
    }

    override fun onResume() {
        super.onResume()
        if (::web.isInitialized) web.evaluateJavascript("window.tasso && tasso.evenement({type:'reprise'})", null)
        // pendant un appel, l'écran d'appel est réaffiché à chaque retour dans l'application
        if (::web.isInitialized) Telephonie.etatCourant()?.let { e -> web.evaluateJavascript("window.tasso && tasso.evenement(" + e.put("retour", true).toString() + ")", null) }
    }

    override fun onDestroy() {
        Telephonie.ecouteur = null
        super.onDestroy()
    }

    @Deprecated("Gestion simple du bouton Retour")
    override fun onBackPressed() {
        web.evaluateJavascript("window.tasso ? tasso.retour() : 'sortir'") { r ->
            if (r == null || r.contains("sortir")) moveTaskToBack(true)
        }
    }

    fun demanderRole() {
        val rm = getSystemService(RoleManager::class.java)
        if (!rm.isRoleHeld(RoleManager.ROLE_DIALER)) startActivityForResult(rm.createRequestRoleIntent(RoleManager.ROLE_DIALER), 30)
    }

    fun demander(vararg p: String) = requestPermissions(p, 2)

    fun demanderAutorisations() {
        requestPermissions(arrayOf(
            Manifest.permission.RECORD_AUDIO, Manifest.permission.CALL_PHONE, Manifest.permission.READ_PHONE_STATE, Manifest.permission.READ_PHONE_NUMBERS,
            Manifest.permission.READ_CONTACTS, Manifest.permission.READ_CALL_LOG, Manifest.permission.WRITE_CALL_LOG, Manifest.permission.POST_NOTIFICATIONS
        ), 1)
    }

    /** Reconnaissance vocale d'Android, en français */
    fun ecouter() {
        val i = Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE, "fr-FR")
            .putExtra(android.speech.RecognizerIntent.EXTRA_PROMPT, "Je vous écoute…")
            // Pas d'obligation « hors connexion » : Google utilise Internet si le français hors ligne n'est pas installé
            .putExtra(android.speech.RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        try { startActivityForResult(i, 50) }
        catch (e: Exception) { voix(null, "La reconnaissance vocale n'est pas disponible sur ce téléphone (installez ou activez « Google » / « Reconnaissance vocale »).") }
    }
    private fun voix(texte: String?, erreur: String?) {
        val o = JSONObject().put("type", "voix")
        if (texte != null) o.put("texte", texte) else o.put("erreur", erreur ?: "Je n'ai rien entendu.")
        web.evaluateJavascript("window.tasso && tasso.evenement($o)", null)
    }

    fun imprimer(html: String) {
        val v = WebView(this)
        vueImpression = v
        v.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String?) {
                getSystemService(PrintManager::class.java)
                    .print("TASSO caller – enregistrements", view.createPrintDocumentAdapter("TASSO-caller"), null)
            }
        }
        v.loadDataWithBaseURL(null, html, "text/html", "UTF-8", null)
    }

    private fun signalerConfig() = web.evaluateJavascript("window.tasso && tasso.evenement({type:'config'})", null)

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        signalerConfig()
    }

    @Deprecated("API simple suffisante ici")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 50) {
            val t = data?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            voix(t, if (resultCode == RESULT_OK) null else "Écoute annulée.")
            return
        }
        if (requestCode == 20) {
            val u = data?.data
            choixFichier?.onReceiveValue(if (resultCode == RESULT_OK && u != null) arrayOf(u) else null)
            choixFichier = null
        } else signalerConfig()
    }
}
