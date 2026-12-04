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
        // Au retour de la connexion Internet, envoyer ce qui attend
        try {
            getSystemService(android.net.ConnectivityManager::class.java).registerDefaultNetworkCallback(object : android.net.ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: android.net.Network) { Drive.envoyer(this@MainActivity) }
            })
        } catch (_: Exception) { }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        lireIntent(intent)
        majEcranVerrouille()
        numeroAComposer?.let { n ->
            numeroAComposer = null
            web.evaluateJavascript("window.tasso && tasso.evenement(${JSONObject().put("type", "composer").put("num", n)})", null)
        }
    }

    private fun lireIntent(i: Intent?) {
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
        Drive.envoyer(this)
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

    fun demanderAutorisations() {
        requestPermissions(arrayOf(
            Manifest.permission.RECORD_AUDIO, Manifest.permission.CALL_PHONE, Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.READ_CONTACTS, Manifest.permission.READ_CALL_LOG, Manifest.permission.POST_NOTIFICATIONS
        ), 1)
    }

    /** Demande l'accord Google pour envoyer les enregistrements dans Drive. */
    fun connecterDrive() {
        com.google.android.gms.auth.api.identity.Identity.getAuthorizationClient(this).authorize(Drive.requete())
            .addOnSuccessListener { r ->
                if (r.hasResolution()) {
                    try { startIntentSenderForResult(r.pendingIntent!!.intentSender, 40, null, 0, 0, 0) }
                    catch (e: Exception) { resultatDrive(false, "Connexion Google impossible : ${e.message}") }
                } else resultatDrive(true, null)
            }
            .addOnFailureListener { e -> resultatDrive(false, "Connexion Google refusée : ${e.message}") }
    }

    private fun resultatDrive(ok: Boolean, erreur: String?) {
        Drive.setActif(this, ok)
        val m = if (ok) "✅ Google Drive connecté : les enregistrements conservés iront dans le dossier « TASSO caller »." else (erreur ?: "Connexion annulée")
        Telephonie.emettre(JSONObject().put("type", "drive").put("connecte", ok).put("message", m))
        if (ok) Drive.envoyer(this)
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
        if (requestCode == 40) {
            try {
                com.google.android.gms.auth.api.identity.Identity.getAuthorizationClient(this).getAuthorizationResultFromIntent(data)
                resultatDrive(true, null)
            } catch (e: Exception) { resultatDrive(false, "Connexion Google annulée ou refusée") }
            return
        }
        if (requestCode == 20) {
            val u = data?.data
            choixFichier?.onReceiveValue(if (resultCode == RESULT_OK && u != null) arrayOf(u) else null)
            choixFichier = null
        } else signalerConfig()
    }
}
