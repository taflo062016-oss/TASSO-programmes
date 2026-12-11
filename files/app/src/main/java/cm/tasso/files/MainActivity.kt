package cm.tasso.files

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.print.PrintManager
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONObject

/** Canal des événements envoyés à l'interface (analyse en cours, mise à jour…). */
object Bus {
    private val main = Handler(Looper.getMainLooper())
    @Volatile var ecouteur: ((String) -> Unit)? = null
    fun emettre(o: JSONObject) {
        val s = o.toString()
        val e = ecouteur ?: return
        main.post { e(s) }
    }
}

/** Écran unique : l'interface TASSO' Files (HTML) reliée au téléphone par le « Pont ». */
class MainActivity : Activity() {
    private lateinit var web: WebView
    private var choixFichier: ValueCallback<Array<Uri>>? = null
    private var vueImpression: WebView? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        web = WebView(this)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.allowFileAccess = true
        web.settings.textZoom = 100   // tailles réglées dans l'application (Affichage › Résolution)
        web.addJavascriptInterface(Pont(this), "Android")
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String?) {
                Bus.ecouteur = { json -> web.evaluateJavascript("window.tassoNatif && tassoNatif($json)", null) }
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

    override fun onResume() {
        super.onResume()
        if (::web.isInitialized) web.evaluateJavascript("window.tassoNatif && tassoNatif({type:'reprise'})", null)
    }

    override fun onDestroy() {
        Bus.ecouteur = null
        super.onDestroy()
    }

    @Deprecated("Gestion simple du bouton Retour")
    override fun onBackPressed() {
        web.evaluateJavascript("window.tassoRetour ? tassoRetour() : 'sortir'") { r ->
            if (r == null || r.contains("sortir")) moveTaskToBack(true)
        }
    }

    @Deprecated("Résultat du choix de fichier")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 20) {
            val u = if (resultCode == RESULT_OK) data?.data else null
            choixFichier?.onReceiveValue(if (u != null) arrayOf(u) else null)
            choixFichier = null
        }
    }

    fun imprimer(html: String) {
        val v = WebView(this)
        vueImpression = v
        v.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String?) {
                getSystemService(PrintManager::class.java)
                    .print("TASSO Files – rapport", view.createPrintDocumentAdapter("TASSO-Files"), null)
            }
        }
        v.loadDataWithBaseURL(null, html, "text/html", "UTF-8", null)
    }
}
