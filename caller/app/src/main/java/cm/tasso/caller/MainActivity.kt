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
        Plantages.installer(this)
        lireIntent(intent)
        majEcranVerrouille()
        web = WebView(this)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.allowFileAccess = true
        web.settings.mediaPlaybackRequiresUserGesture = false
        web.addJavascriptInterface(Pont(this), "Android")
        web.webViewClient = object : WebViewClient() {
            // si le moteur web s'arrête (mémoire, plantage interne), on le note et on relance l'écran au lieu de fermer l'application
            override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
                Plantages.noter(this@MainActivity, if (detail.didCrash()) "Le moteur web de l'interface a planté ; écran relancé." else "Le moteur web a été fermé par Android (mémoire) ; écran relancé.")
                try { (view.parent as? android.view.ViewGroup)?.removeView(view); view.destroy() } catch (_: Exception) { }
                recreate(); return true
            }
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

    // ---------- Sonnerie et animation d'un contact ----------
    private var contactSonnerie: String? = null
    private var cleAnimation: String? = null
    private fun evenement(o: JSONObject) = web.evaluateJavascript("window.tasso && tasso.evenement($o)", null)

    fun choisirSonnerie(id: String) {
        contactSonnerie = id
        var actuelle: Uri? = null
        try {
            contentResolver.query(android.content.ContentUris.withAppendedId(android.provider.ContactsContract.Contacts.CONTENT_URI, id.toLong()),
                arrayOf(android.provider.ContactsContract.Contacts.CUSTOM_RINGTONE), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0)?.takeIf { it.isNotEmpty() }?.let { actuelle = Uri.parse(it) } }
        } catch (_: Exception) { }
        val i = Intent(android.media.RingtoneManager.ACTION_RINGTONE_PICKER)
            .putExtra(android.media.RingtoneManager.EXTRA_RINGTONE_TYPE, android.media.RingtoneManager.TYPE_RINGTONE)
            .putExtra(android.media.RingtoneManager.EXTRA_RINGTONE_TITLE, "Sonnerie de ce contact")
            .putExtra(android.media.RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
            .putExtra(android.media.RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, true)
            .putExtra(android.media.RingtoneManager.EXTRA_RINGTONE_DEFAULT_URI, android.provider.Settings.System.DEFAULT_RINGTONE_URI)
            .putExtra(android.media.RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, actuelle)
        try { startActivityForResult(i, 60) } catch (e: Exception) { evenement(JSONObject().put("type", "sonnerieContact").put("erreur", "Le sélecteur de sonneries n'est pas disponible.")) }
    }

    /** uri null = sonnerie par défaut du téléphone ; "" = silence. Telecom lit cette colonne à chaque appel entrant. */
    fun ecrireSonnerie(id: String, uri: String?) {
        val v = android.content.ContentValues()
        if (uri == null) v.putNull(android.provider.ContactsContract.Contacts.CUSTOM_RINGTONE) else v.put(android.provider.ContactsContract.Contacts.CUSTOM_RINGTONE, uri)
        contentResolver.update(android.provider.ContactsContract.Contacts.CONTENT_URI, v, "${android.provider.ContactsContract.Contacts._ID}=?", arrayOf(id))
    }

    fun choisirAnimation(cle: String) {
        cleAnimation = cle
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
            .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("video/*", "image/*"))
        try { startActivityForResult(i, 70) } catch (e: Exception) { evenement(JSONObject().put("type", "animation").put("cle", cle).put("erreur", "Impossible d'ouvrir le choix de fichier.")) }
    }

    companion object { fun nomAnim(cle: String) = cle.replace(Regex("[^A-Za-z0-9]"), "_").take(60) }

    @Deprecated("API simple suffisante ici")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 60) {
            val id = contactSonnerie ?: return; contactSonnerie = null
            if (resultCode != RESULT_OK) return
            val o = JSONObject().put("type", "sonnerieContact").put("sysId", id)
            try {
                @Suppress("DEPRECATION")
                val u: Uri? = data?.getParcelableExtra(android.media.RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
                when {
                    u == null -> { ecrireSonnerie(id, ""); o.put("titre", "silence") }
                    u == android.provider.Settings.System.DEFAULT_RINGTONE_URI -> { ecrireSonnerie(id, null); o.put("titre", "") }
                    else -> { ecrireSonnerie(id, u.toString()); o.put("titre", android.media.RingtoneManager.getRingtone(this, u)?.getTitle(this) ?: "personnalisée") }
                }
            } catch (e: Exception) { o.put("erreur", "Impossible d'enregistrer la sonnerie : autorisez la modification des contacts.") }
            evenement(o); return
        }
        if (requestCode == 70) {
            val cle = cleAnimation ?: return; cleAnimation = null
            val u = data?.data
            if (resultCode != RESULT_OK || u == null) return
            val o = JSONObject().put("type", "animation").put("cle", cle)
            Thread {
                try {
                    val mime = contentResolver.getType(u) ?: "video/mp4"
                    val ext = android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: if (mime.startsWith("image")) "jpg" else "mp4"
                    val dos = java.io.File(filesDir, "animations").apply { mkdirs() }
                    dos.listFiles()?.filter { it.name.startsWith(nomAnim(cle) + "_") }?.forEach { it.delete() }
                    val f = java.io.File(dos, nomAnim(cle) + "_" + System.currentTimeMillis() + "." + ext)
                    contentResolver.openInputStream(u)!!.use { i -> f.outputStream().use { i.copyTo(it) } }
                    o.put("url", Uri.fromFile(f).toString()).put("mime", mime)
                } catch (e: Exception) { o.put("erreur", "Impossible de copier ce fichier.") }
                runOnUiThread { evenement(o) }
            }.start()
            return
        }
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
