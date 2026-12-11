package cm.tasso.files

import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.Settings
import android.webkit.JavascriptInterface
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import org.json.JSONObject

/** Fonctions du téléphone accessibles depuis l'interface (objet JavaScript « Android »). */
class Pont(private val a: MainActivity) {

    @JavascriptInterface fun estNatif(): Boolean = true

    @JavascriptInterface fun version(): String {
        val i = a.packageManager.getPackageInfo(a.packageName, 0)
        return i.versionName ?: "?"
    }

    // ---------- Accès au stockage ----------
    @JavascriptInterface fun etat(): String = JSONObject()
        .put("acces", Environment.isExternalStorageManager())
        .put("racine", Fichiers.racine.absolutePath)
        .toString()

    @JavascriptInterface fun demanderAcces() = a.runOnUiThread {
        try {
            a.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${a.packageName}")))
        } catch (e: Exception) {
            a.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
        }
    }

    // ---------- Analyse ----------
    @JavascriptInterface fun scanner(dossier: String) = Fichiers.scanner(dossier)
    @JavascriptInterface fun annulerScan() { Fichiers.annule = true }
    @JavascriptInterface fun resultatScan(): String = Fichiers.resultat

    // ---------- Opérations (réponse JSON : {ok, chemin} ou {ok:false, erreur}) ----------
    @JavascriptInterface fun creerDossier(p: String) = Fichiers.creerDossier(p)
    @JavascriptInterface fun copier(src: String, dossier: String) = Fichiers.copier(src, dossier)
    @JavascriptInterface fun deplacer(src: String, dossier: String) = Fichiers.deplacer(src, dossier)
    @JavascriptInterface fun renommer(src: String, nom: String) = Fichiers.renommer(src, nom)
    @JavascriptInterface fun corbeille(src: String) = Fichiers.mettreCorbeille(src)
    @JavascriptInterface fun restaurer(src: String, cible: String) = Fichiers.restaurer(src, cible)
    @JavascriptInterface fun supprimerDefinitif(p: String) = Fichiers.supprimerDefinitif(p)
    @JavascriptInterface fun supprimerDossierVide(p: String) = Fichiers.supprimerDossierVide(p)
    @JavascriptInterface fun viderCorbeille() = Fichiers.viderCorbeille()
    @JavascriptInterface fun enregistrer(nom: String, contenu: String) = Fichiers.enregistrer(nom, contenu)

    @JavascriptInterface fun vignette(p: String, taille: Int) = Fichiers.vignette(p, taille)

    // ---------- Ouvrir, partager, imprimer ----------
    private fun uri(p: String): Uri = FileProvider.getUriForFile(a, "cm.tasso.files.fichiers", Fichiers.f(p))
    private fun mime(p: String): String =
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(p.substringAfterLast('.', "").lowercase()) ?: "*/*"

    @JavascriptInterface fun ouvrir(p: String): String = try {
        val i = Intent(Intent.ACTION_VIEW).setDataAndType(uri(p), mime(p)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        a.runOnUiThread { try { a.startActivity(Intent.createChooser(i, "Ouvrir avec")) } catch (_: Exception) { } }
        "ok"
    } catch (e: Exception) { "erreur : ${e.message}" }

    @JavascriptInterface fun partager(p: String): String = try {
        val i = Intent(Intent.ACTION_SEND).setType(mime(p)).putExtra(Intent.EXTRA_STREAM, uri(p)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        a.runOnUiThread { try { a.startActivity(Intent.createChooser(i, "Envoyer vers")) } catch (_: Exception) { } }
        "ok"
    } catch (e: Exception) { "erreur : ${e.message}" }

    @JavascriptInterface fun imprimer(html: String) = a.runOnUiThread { a.imprimer(html) }

    @JavascriptInterface fun quitter() = a.runOnUiThread { a.finishAndRemoveTask() }

    // ---------- Mise à jour depuis GitHub ----------
    @JavascriptInterface fun verifierMaj() = Maj.verifier(a)
    @JavascriptInterface fun installerMaj() = a.runOnUiThread { Maj.installer(a) }
    @JavascriptInterface fun annulerMaj() { Maj.annule = true }
}
