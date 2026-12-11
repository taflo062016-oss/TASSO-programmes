package cm.tasso.files

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Environment
import android.system.Os
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.zip.ZipFile

/**
 * Lecture et rangement des fichiers du stockage interne.
 * Les chemins échangés avec l'interface commencent par « / » et partent de la racine du stockage
 * (par exemple « /Documents/DEI GRACIA/lettre.pdf »).
 */
object Fichiers {
    val racine: File get() = Environment.getExternalStorageDirectory()
    private val corbeille: File get() = File(racine, ".TASSO-Files-corbeille")
    private val fil = Executors.newSingleThreadExecutor()
    @Volatile var annule = false
    @Volatile var resultat: String = "[]"

    fun f(p: String): File = if (p == "/" || p.isEmpty()) racine else File(racine, p.trimStart('/'))
    fun rel(x: File): String {
        val r = x.absolutePath.removePrefix(racine.absolutePath).trimStart('/')
        return "/$r"
    }
    private fun emettre(o: JSONObject) = Bus.emettre(o.put("type", "scan"))
    private fun ext(n: String) = n.substringAfterLast('.', "").lowercase()

    // ---------- Analyse ----------
    fun scanner(dossier: String) {
        annule = false
        fil.execute {
            try {
                val base = f(dossier)
                if (!base.exists()) throw IllegalStateException("dossier introuvable : $dossier")
                val liste = ArrayList<File>()
                parcourir(base, liste)
                if (annule) { emettre(JSONObject().put("etape", "annule")); return@execute }
                // Empreinte du contenu : seulement pour les fichiers qui ont une taille commune avec un autre
                val candidats = liste.filter { it.length() > 0 }.groupBy { it.length() }.values.filter { it.size > 1 }.flatten()
                val empreintes = HashMap<String, String>()
                var n = 0
                for (x in candidats) {
                    if (annule) { emettre(JSONObject().put("etape", "annule")); return@execute }
                    try { empreintes[x.absolutePath] = sha256(x) } catch (_: Exception) { }
                    n++
                    if (n % 10 == 0) progression("Comparaison du contenu… $n / ${candidats.size}")
                }
                val arr = JSONArray()
                n = 0
                for (x in liste) {
                    if (annule) { emettre(JSONObject().put("etape", "annule")); return@execute }
                    val o = JSONObject()
                        .put("d", rel(x.parentFile ?: racine))
                        .put("n", x.name)
                        .put("t", x.length())
                        .put("m", x.lastModified())
                    empreintes[x.absolutePath]?.let {
                        o.put("h", it)
                        // numéro physique du fichier : deux chemins qui le partagent désignent le même fichier (lien), pas une copie
                        try { val st = Os.stat(x.absolutePath); o.put("i", "${st.st_dev}:${st.st_ino}") } catch (_: Exception) { }
                    }
                    val e = ext(x.name)
                    try { texte(x, e)?.let { if (it.isNotBlank()) o.put("x", it) } } catch (_: Exception) { }
                    try { if (e in IMAGES && x.length() < 25L * 1048576) dHash(x)?.let { o.put("dh", it) } } catch (_: Exception) { }
                    arr.put(o)
                    n++
                    if (n % 25 == 0) progression("Lecture du contenu… $n / ${liste.size}")
                }
                resultat = arr.toString()
                emettre(JSONObject().put("etape", "fini").put("nb", liste.size))
            } catch (e: Exception) {
                emettre(JSONObject().put("etape", "erreur").put("message", e.message ?: "erreur inconnue"))
            }
        }
    }

    private fun progression(t: String) = emettre(JSONObject().put("etape", "progression").put("texte", t))

    private fun parcourir(d: File, liste: ArrayList<File>) {
        if (annule) return
        val enfants = d.listFiles() ?: return
        for (x in enfants) {
            if (x.isDirectory) {
                // dossiers cachés (dont la corbeille de TASSO' Files) et données privées des applications : ignorés
                if (x.name.startsWith(".")) continue
                val r = rel(x)
                if (r == "/Android/data" || r == "/Android/obb") continue
                parcourir(x, liste)
            } else {
                liste.add(x)
                if (liste.size % 200 == 0) progression("Recherche des fichiers… ${liste.size}")
            }
        }
    }

    fun sha256(x: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        x.inputStream().use { i ->
            val buf = ByteArray(256 * 1024)
            while (true) { val k = i.read(buf); if (k < 0) break; md.update(buf, 0, k) }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private val TEXTES = setOf("txt", "csv", "md", "json", "html", "htm", "xml", "rtf")
    private val IMAGES = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp")

    /** Texte du fichier, pour repérer « même texte » et « semblables » (limité à 20 000 caractères). */
    private fun texte(x: File, e: String): String? {
        val lim = 20000
        if (e in TEXTES && x.length() < 1048576) {
            var t = x.readText()
            if (e == "html" || e == "htm" || e == "xml") t = t.replace(Regex("<[^>]+>"), " ")
            return t.take(lim)
        }
        if ((e == "docx" || e == "odt") && x.length() < 30L * 1048576) {
            ZipFile(x).use { z ->
                val nom = if (e == "docx") "word/document.xml" else "content.xml"
                val en = z.getEntry(nom) ?: return null
                val xml = z.getInputStream(en).bufferedReader().readText()
                return xml.replace(Regex("</w:p>|</text:p>"), "\n").replace(Regex("<[^>]+>"), " ")
                    .replace(Regex("[ \\t]+"), " ").take(lim)
            }
        }
        return null
    }

    /** Empreinte visuelle (64 bits) : deux photos proches ont des empreintes proches. */
    private fun dHash(x: File): String? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(x.absolutePath, o)
        if (o.outWidth <= 0 || o.outHeight <= 0) return null
        var s = 1
        while (o.outWidth / (s * 2) >= 64 && o.outHeight / (s * 2) >= 64) s *= 2
        val b = BitmapFactory.decodeFile(x.absolutePath, BitmapFactory.Options().apply { inSampleSize = s }) ?: return null
        val p = Bitmap.createScaledBitmap(b, 9, 8, true)
        val sb = StringBuilder()
        var bits = 0; var k = 0
        for (y in 0 until 8) for (xx in 0 until 8) {
            val a = gris(p.getPixel(xx, y)); val c = gris(p.getPixel(xx + 1, y))
            bits = (bits shl 1) or (if (a > c) 1 else 0); k++
            if (k == 4) { sb.append(Integer.toHexString(bits)); bits = 0; k = 0 }
        }
        if (p !== b) p.recycle()
        b.recycle()
        return sb.toString()
    }
    private fun gris(c: Int) = ((c shr 16) and 255) * 0.3 + ((c shr 8) and 255) * 0.59 + (c and 255) * 0.11

    // ---------- Opérations ----------
    private fun ok(chemin: File? = null) = JSONObject().put("ok", true).apply { if (chemin != null) put("chemin", rel(chemin)) }.toString()
    private fun echec(m: String) = JSONObject().put("ok", false).put("erreur", m).toString()

    /** Nom libre dans un dossier : « nom (2).ext », « nom (3).ext »… */
    private fun libre(dossier: File, nom: String): File {
        var c = File(dossier, nom)
        if (!c.exists()) return c
        val e = nom.substringAfterLast('.', "")
        val b = if (e.isNotEmpty() && nom.contains('.')) nom.substringBeforeLast('.') else nom
        var i = 2
        while (true) {
            c = File(dossier, if (e.isNotEmpty() && nom.contains('.')) "$b ($i).$e" else "$b ($i)")
            if (!c.exists()) return c
            i++
        }
    }

    /** Copie vérifiée : même taille et même empreinte, sinon la copie est retirée. */
    private fun copieVerifiee(src: File, dst: File) {
        dst.parentFile?.mkdirs()
        src.inputStream().use { i -> dst.outputStream().use { o -> i.copyTo(o, 256 * 1024) } }
        dst.setLastModified(src.lastModified())
        if (dst.length() != src.length() || sha256(dst) != sha256(src)) {
            dst.delete()
            throw IllegalStateException("la copie de « ${src.name} » n'est pas identique à l'original")
        }
    }

    private fun deplacerFichier(src: File, cible: File) {
        cible.parentFile?.mkdirs()
        if (src.renameTo(cible)) return
        copieVerifiee(src, cible)
        if (!src.delete()) { cible.delete(); throw IllegalStateException("impossible de retirer l'original") }
    }

    fun creerDossier(p: String): String {
        val d = f(p)
        return if (d.isDirectory || d.mkdirs()) ok(d) else echec("impossible de créer le dossier $p")
    }

    fun copier(src: String, dossier: String): String = try {
        val s = f(src); if (!s.isFile) throw IllegalStateException("fichier introuvable")
        val c = libre(f(dossier).apply { mkdirs() }, s.name)
        copieVerifiee(s, c); ok(c)
    } catch (e: Exception) { echec(e.message ?: "copie impossible") }

    fun deplacer(src: String, dossier: String): String = try {
        val s = f(src); if (!s.isFile) throw IllegalStateException("fichier introuvable")
        val d = f(dossier).apply { mkdirs() }
        if (s.parentFile?.absolutePath == d.absolutePath) ok(s) else { val c = libre(d, s.name); deplacerFichier(s, c); ok(c) }
    } catch (e: Exception) { echec(e.message ?: "déplacement impossible") }

    fun renommer(src: String, nom: String): String = try {
        val s = f(src); if (!s.exists()) throw IllegalStateException("fichier introuvable")
        if (nom.contains('/')) throw IllegalStateException("nom invalide")
        val c = libre(s.parentFile ?: racine, nom)
        if (!s.renameTo(c)) throw IllegalStateException("renommage refusé"); ok(c)
    } catch (e: Exception) { echec(e.message ?: "renommage impossible") }

    /** Mise à la corbeille de TASSO' Files (dossier caché à la racine), récupérable. */
    fun mettreCorbeille(src: String): String = try {
        val s = f(src); if (!s.isFile) throw IllegalStateException("fichier introuvable")
        corbeille.mkdirs()
        val c = libre(corbeille, System.currentTimeMillis().toString() + "_" + s.name)
        deplacerFichier(s, c); ok(c)
    } catch (e: Exception) { echec(e.message ?: "mise à la corbeille impossible") }

    /** Remet un fichier à un chemin précis (annulation, restauration) ; prend un nom libre si la place est prise. */
    fun restaurer(src: String, cible: String): String = try {
        val s = f(src); if (!s.isFile) throw IllegalStateException("fichier introuvable")
        val t = f(cible)
        val c = if (t.exists()) libre(t.parentFile ?: racine, t.name) else t
        deplacerFichier(s, c); ok(c)
    } catch (e: Exception) { echec(e.message ?: "restauration impossible") }

    fun supprimerDefinitif(p: String): String {
        val x = f(p)
        return if (!x.exists() || x.delete()) ok() else echec("suppression impossible")
    }

    fun supprimerDossierVide(p: String): String {
        val d = f(p)
        return if (d.isDirectory && (d.list()?.isEmpty() == true)) { d.delete(); ok() } else ok()
    }

    fun viderCorbeille(): String = if (!corbeille.exists() || corbeille.deleteRecursively()) ok() else echec("la corbeille n'a pas pu être vidée entièrement")

    /** Enregistre un texte (index pour Claude, sauvegarde, liste) dans Documents/TASSO-Files. */
    fun enregistrer(nom: String, contenu: String): String = try {
        val d = File(racine, "Documents/TASSO-Files").apply { mkdirs() }
        val c = File(d, nom.replace('/', '_'))
        c.writeText(contenu); ok(c)
    } catch (e: Exception) { echec(e.message ?: "enregistrement impossible") }
}
