package cm.tasso.appelsessai

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.io.File

class MainActivity : Activity() {

    private lateinit var racine: LinearLayout
    private lateinit var etatPermissions: TextView
    private lateinit var etatService: TextView
    private lateinit var erreur: TextView
    private lateinit var liste: LinearLayout
    private var lecteur: MediaPlayer? = null
    private var enLecture: String? = null

    private val bleu = Color.parseColor("#1F4E79")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "TASSO' Appels – essai"
        val defile = ScrollView(this)
        racine = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(24))
        }
        defile.addView(racine)
        setContentView(defile)
        construire()
    }

    override fun onResume() {
        super.onResume()
        actualiser()
    }

    override fun onPause() {
        super.onPause()
        arreterLecture()
    }

    private fun construire() {
        texte("Essai des méthodes d'enregistrement", 20f, gras = true, couleur = bleu)
        texte("Cet essai sert à trouver la méthode qui enregistre le mieux la voix de votre interlocuteur sur votre téléphone. Aucune annonce n'est faite à l'interlocuteur et rien ne quitte le téléphone.", 14f)

        // Étape 1
        titre("Étape 1 · Autorisations")
        etatPermissions = texte("", 14f)
        bouton("Autoriser le micro et le téléphone") {
            requestPermissions(arrayOf(
                Manifest.permission.RECORD_AUDIO,
                Manifest.permission.READ_PHONE_STATE,
                Manifest.permission.POST_NOTIFICATIONS
            ), 1)
        }

        // Étape 2
        titre("Étape 2 · Activer l'enregistreur")
        texte("a) Touchez « Infos de l'application », puis le menu ⋮ en haut à droite, puis « Autoriser les paramètres restreints ».\n" +
              "b) Touchez « Accessibilité », choisissez « TASSO' Appels – enregistreur » et activez-le.", 14f)
        bouton("Infos de l'application") {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }
        bouton("Accessibilité") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        etatService = texte("", 14f, gras = true)

        // Étape 3
        titre("Étape 3 · Choisir la méthode à essayer")
        val interrupteur = Switch(this).apply {
            text = "Enregistrer automatiquement les appels pendant l'essai"
            textSize = 15f
            isChecked = Reglages.actif(this@MainActivity)
            setOnCheckedChangeListener { _, v -> Reglages.setActif(this@MainActivity, v) }
        }
        racine.addView(interrupteur)
        val groupe = RadioGroup(this)
        val actuelle = Reglages.methode(this).code
        Reglages.METHODES.forEachIndexed { i, m ->
            val rb = RadioButton(this).apply {
                id = 1000 + i
                text = m.libelle
                textSize = 15f
                isChecked = m.code == actuelle
            }
            groupe.addView(rb)
        }
        groupe.setOnCheckedChangeListener { _, id ->
            val m = Reglages.METHODES[id - 1000]
            Reglages.setMethode(this, m.code)
            Toast.makeText(this, "Prochain appel : ${m.libelle}", Toast.LENGTH_SHORT).show()
        }
        racine.addView(groupe)
        texte("Conseil : passez un appel avec chaque méthode (par exemple à un proche), une fois sans haut-parleur et une fois avec. Demandez-lui de parler normalement.", 13f)
        erreur = texte("", 13f, couleur = Color.parseColor("#B00020"))

        // Étape 4
        titre("Étape 4 · Écouter et comparer")
        bouton("Actualiser la liste") { actualiser() }
        liste = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        racine.addView(liste)

        // À propos
        titre("À propos")
        texte("TASSO' Appels – version d'essai 0.1\n" +
              "Idée, demande et essais : Florent TASSO' NDOMBOU.\n" +
              "Conception et programmation : Claude (Anthropic), à la demande de Florent TASSO' NDOMBOU.\n" +
              "Fabrication de l'APK : GitHub Actions.", 13f)
    }

    private fun actualiser() {
        val micro = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val tel = checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
        etatPermissions.text = "Micro : ${if (micro) "✅ autorisé" else "❌ non autorisé"}\nTéléphone : ${if (tel) "✅ autorisé" else "❌ non autorisé"}"

        val actifs = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: ""
        val ok = actifs.contains("$packageName/")
        etatService.text = if (ok) "Enregistreur : ✅ activé" else "Enregistreur : ❌ pas encore activé"
        etatService.setTextColor(if (ok) Color.parseColor("#2E7D32") else Color.parseColor("#B00020"))

        val e = Reglages.derniereErreur(this)
        erreur.text = if (e.isBlank()) "" else "Dernier problème : $e"
        erreur.visibility = if (e.isBlank()) View.GONE else View.VISIBLE

        remplirListe()
    }

    private fun remplirListe() {
        liste.removeAllViews()
        val fichiers = Reglages.dossier(this).listFiles { f -> f.name.endsWith(".m4a") }
            ?.sortedByDescending { it.lastModified() } ?: emptyList()
        if (fichiers.isEmpty()) {
            liste.addView(TextView(this).apply {
                text = "Aucun enregistrement pour l'instant. Passez un appel, puis revenez ici."
                textSize = 14f
            })
            return
        }
        for (f in fichiers) liste.addView(ligne(f))
    }

    private fun ligne(f: File): View {
        val boite = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(10), dp(10), dp(10))
            setBackgroundColor(Color.parseColor("#EEF3F8"))
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.topMargin = dp(8)
            layoutParams = lp
        }
        val info = Reglages.info(this, f.name).split("|")
        val libelle = info.getOrNull(0)?.ifBlank { null } ?: f.name
        val max = info.getOrNull(1)?.toIntOrNull()
        val moy = info.getOrNull(2)?.toIntOrNull()
        val duree = dureeTexte(f)
        val date = f.name.removePrefix("appel_").take(19).replace('_', ' ').replaceFirst("-", "/").replaceFirst("-", "/")
        val niveau = when {
            max == null -> ""
            max < 300 -> "\nNiveau sonore : quasi nul (silence) – méthode bloquée"
            moy != null && moy < 1500 -> "\nNiveau sonore : faible"
            else -> "\nNiveau sonore : bon"
        }
        boite.addView(TextView(this).apply {
            text = "$libelle\n$date · $duree$niveau"
            textSize = 14f
            setTextColor(Color.BLACK)
        })
        val boutons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        boutons.addView(petitBouton(if (enLecture == f.name) "■ Arrêter" else "▶ Écouter") {
            if (enLecture == f.name) arreterLecture() else lire(f)
            remplirListe()
        })
        boutons.addView(petitBouton("Copier dans Musique") { copierDansMusique(f) })
        boutons.addView(petitBouton("Supprimer") {
            AlertDialog.Builder(this)
                .setTitle("Supprimer cet enregistrement ?")
                .setMessage("Il ne pourra pas être récupéré.")
                .setPositiveButton("Supprimer") { _, _ ->
                    if (enLecture == f.name) arreterLecture()
                    f.delete(); remplirListe()
                }
                .setNegativeButton("Annuler", null)
                .show()
        })
        boite.addView(boutons)
        return boite
    }

    private fun dureeTexte(f: File): String = try {
        val r = MediaMetadataRetriever()
        r.setDataSource(f.absolutePath)
        val ms = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0L
        r.release()
        val s = ms / 1000
        "%d min %02d s".format(s / 60, s % 60)
    } catch (_: Exception) { "durée inconnue" }

    private fun lire(f: File) {
        arreterLecture()
        try {
            lecteur = MediaPlayer().apply {
                setDataSource(f.absolutePath)
                setOnCompletionListener { arreterLecture(); remplirListe() }
                prepare()
                start()
            }
            enLecture = f.name
        } catch (e: Exception) {
            Toast.makeText(this, "Lecture impossible : ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun arreterLecture() {
        try { lecteur?.stop() } catch (_: Exception) { }
        lecteur?.release()
        lecteur = null
        enLecture = null
    }

    private fun copierDansMusique(f: File) {
        try {
            val valeurs = ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, f.name)
                put(MediaStore.Audio.Media.MIME_TYPE, "audio/mp4")
                put(MediaStore.Audio.Media.RELATIVE_PATH, Environment.DIRECTORY_MUSIC + "/TASSO Appels")
            }
            val uri = contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, valeurs)
                ?: throw IllegalStateException("emplacement indisponible")
            contentResolver.openOutputStream(uri)?.use { out -> f.inputStream().use { it.copyTo(out) } }
            Toast.makeText(this, "Copié dans Musique › TASSO Appels", Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Copie impossible : ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        actualiser()
    }

    // --- petits outils d'interface ---
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun texte(t: String, taille: Float, gras: Boolean = false, couleur: Int = Color.DKGRAY): TextView {
        val tv = TextView(this).apply {
            text = t
            textSize = taille
            setTextColor(couleur)
            if (gras) typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(4), 0, dp(4))
        }
        racine.addView(tv)
        return tv
    }

    private fun titre(t: String) {
        val tv = texte(t, 17f, gras = true, couleur = bleu)
        tv.setPadding(0, dp(18), 0, dp(4))
    }

    private fun bouton(t: String, action: () -> Unit) {
        racine.addView(Button(this).apply {
            text = t
            isAllCaps = false
            setOnClickListener { action() }
        })
    }

    private fun petitBouton(t: String, action: () -> Unit) = Button(this).apply {
        text = t
        textSize = 12f
        isAllCaps = false
        setOnClickListener { action() }
    }
}
