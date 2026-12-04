package cm.tasso.installateur

import android.app.Activity
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageInstaller
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * TASSO' Installateur : installe un fichier APK avec l'installateur officiel
 * d'Android (installation par session), comme le ferait une boutique
 * d'applications. Les applications installées ainsi ne subissent pas le
 * verrou « Paramètre restreint ».
 */
class MainActivity : Activity() {

    private lateinit var racine: LinearLayout
    private lateinit var etat: TextView
    private val bleu = Color.parseColor("#1F4E79")
    private var enAttente: Uri? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "TASSO' Installateur"
        val defile = ScrollView(this)
        racine = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(24))
        }
        defile.addView(racine)
        setContentView(defile)

        texte("Installer une application TASSO'", 20f, true, bleu)
        texte("Choisissez un fichier APK (par exemple TASSO-Appels-Essai.apk dans Téléchargements). " +
              "Il sera installé comme depuis une boutique d'applications.", 14f)
        texte("Avant : désinstallez l'ancienne version si elle a été installée depuis Chrome, et désactivez Play Protect quelques minutes.", 14f, couleur = Color.parseColor("#B00020"))

        bouton("Choisir un fichier APK et l'installer") { choisir() }
        etat = texte("", 14f, true)

        titre("À propos")
        texte("TASSO' Installateur – version 1.0\n" +
              "Idée, demande et essais : Florent TASSO' NDOMBOU.\n" +
              "Conception et programmation : Claude (Anthropic), à la demande de Florent TASSO' NDOMBOU.\n" +
              "Fabrication de l'APK : GitHub Actions.", 13f)

        recevoir(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        recevoir(intent)
    }

    override fun onResume() {
        super.onResume()
        // Retour des réglages « Sources inconnues » : reprendre l'installation en attente.
        val u = enAttente
        if (u != null && packageManager.canRequestPackageInstalls()) {
            enAttente = null
            installer(u)
        }
    }

    private fun recevoir(i: Intent?) {
        if (i == null) return
        @Suppress("DEPRECATION")
        val u: Uri? = when (i.action) {
            Intent.ACTION_VIEW -> i.data
            Intent.ACTION_SEND -> i.getParcelableExtra(Intent.EXTRA_STREAM)
            else -> null
        }
        if (u != null) installer(u)
    }

    private fun choisir() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/vnd.android.package-archive", "application/octet-stream"))
        }
        startActivityForResult(i, 10)
    }

    @Deprecated("API simple suffisante ici")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 10 && resultCode == RESULT_OK) data?.data?.let { installer(it) }
    }

    private fun installer(uri: Uri) {
        if (!packageManager.canRequestPackageInstalls()) {
            enAttente = uri
            Toast.makeText(this, "Autorisez « TASSO' Installateur » à installer des applications, puis revenez.", Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
            return
        }
        val nom = nomFichier(uri)
        etat.text = "Installation de $nom…"
        etat.setTextColor(bleu)
        try {
            val pi = packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                params.setPackageSource(PackageInstaller.PACKAGE_SOURCE_STORE)
            }
            val id = pi.createSession(params)
            pi.openSession(id).use { session ->
                contentResolver.openInputStream(uri)!!.use { entree ->
                    session.openWrite("base.apk", 0, -1).use { sortie ->
                        entree.copyTo(sortie)
                        session.fsync(sortie)
                    }
                }
                val retour = Intent(this, ResultatInstallation::class.java)
                val pending = PendingIntent.getBroadcast(
                    this, id, retour,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
                )
                session.commit(pending.intentSender)
            }
            etat.text = "Fichier $nom transmis à Android. Confirmez l'installation à l'écran."
        } catch (e: Exception) {
            etat.text = "❌ Impossible de lire ou d'installer ce fichier : ${e.message}"
            etat.setTextColor(Color.parseColor("#B00020"))
        }
    }

    private fun nomFichier(uri: Uri): String {
        try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) return it.getString(0)
            }
        } catch (_: Exception) { }
        return uri.lastPathSegment ?: "fichier APK"
    }

    // --- petits outils d'interface ---
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun texte(t: String, taille: Float, gras: Boolean = false, couleur: Int = Color.DKGRAY): TextView {
        val tv = TextView(this).apply {
            text = t
            textSize = taille
            setTextColor(couleur)
            if (gras) typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(6), 0, dp(6))
        }
        racine.addView(tv)
        return tv
    }

    private fun titre(t: String) {
        texte(t, 17f, true, bleu).setPadding(0, dp(22), 0, dp(4))
    }

    private fun bouton(t: String, action: () -> Unit) {
        racine.addView(Button(this).apply {
            text = t
            isAllCaps = false
            setOnClickListener { action() }
        })
    }
}
