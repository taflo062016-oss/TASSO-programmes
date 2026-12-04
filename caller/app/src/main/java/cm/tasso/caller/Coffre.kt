package cm.tasso.caller

import android.content.ContentValues
import android.content.Context
import android.os.Environment
import android.provider.MediaStore
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.CipherInputStream
import javax.crypto.CipherOutputStream
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.IvParameterSpec

/**
 * Coffre : enregistrements dans Documents/TASSO caller, chiffrés en AES-256.
 * La clé est gardée par le coffre-fort matériel d'Android (Android Keystore) :
 * elle ne quitte jamais le téléphone, et les fichiers .tca sont illisibles ailleurs.
 */
object Coffre {
    private const val ALIAS = "tasso_caller_cle"
    private val MAGIE = "TCA1".toByteArray()

    fun dossier(): File {
        val d = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS), "TASSO caller")
        d.mkdirs()
        return d
    }

    private fun cle(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        kg.init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_CBC)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_PKCS7)
            .build())
        return kg.generateKey()
    }

    private fun chiffrer(src: File, dst: File) {
        val c = Cipher.getInstance("AES/CBC/PKCS7Padding")
        c.init(Cipher.ENCRYPT_MODE, cle())
        dst.outputStream().use { out ->
            out.write(MAGIE); out.write(c.iv)
            CipherOutputStream(out, c).use { co -> src.inputStream().use { it.copyTo(co) } }
        }
    }

    private fun dechiffrer(src: File, dst: File) {
        src.inputStream().use { inp ->
            val m = ByteArray(4); inp.read(m)
            if (!m.contentEquals(MAGIE)) throw IllegalStateException("fichier non reconnu")
            val iv = ByteArray(16); inp.read(iv)
            val c = Cipher.getInstance("AES/CBC/PKCS7Padding")
            c.init(Cipher.DECRYPT_MODE, cle(), IvParameterSpec(iv))
            CipherInputStream(inp, c).use { ci -> dst.outputStream().use { ci.copyTo(it) } }
        }
    }

    /** Range l'enregistrement temporaire dans Documents/TASSO caller. Renvoie le nom du fichier ou "ERREUR …". */
    fun conserver(ctx: Context, temp: String, base: String): String {
        val src = File(ctx.cacheDir, temp)
        if (!src.exists()) return "ERREUR : enregistrement temporaire introuvable"
        return try {
            val chiffre = Reglages.chiffrer(ctx)
            val propre = base.replace(Regex("[^A-Za-z0-9_-]"), "_")
            val dst = File(dossier(), propre + if (chiffre) ".tca" else ".m4a")
            if (chiffre) chiffrer(src, dst) else src.copyTo(dst, overwrite = true)
            src.delete()
            android.media.MediaScannerConnection.scanFile(ctx, arrayOf(dst.absolutePath), arrayOf(if (chiffre) "application/octet-stream" else "audio/mp4"), null)
            dst.name
        } catch (e: Exception) { "ERREUR : ${e.message}" }
    }

    fun supprimerTemp(ctx: Context, temp: String) { File(ctx.cacheDir, temp).delete() }

    fun supprimer(nom: String) { File(dossier(), nom).delete() }

    /** Prépare une copie lisible en cache pour la lecture. */
    fun pourLecture(ctx: Context, nom: String): File {
        val src = File(dossier(), nom)
        if (!src.exists()) throw IllegalStateException("fichier introuvable dans Documents › TASSO caller")
        if (!nom.endsWith(".tca")) return src
        val dst = File(ctx.cacheDir, "lecture.m4a")
        dechiffrer(src, dst)
        return dst
    }

    /** Copie lisible dans Musique/TASSO caller (pour l'envoyer par WhatsApp, e-mail…). */
    fun exporterAudio(ctx: Context, nom: String): String = try {
        val f = pourLecture(ctx, nom)
        val v = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, nom.removeSuffix(".tca").removeSuffix(".m4a") + ".m4a")
            put(MediaStore.Audio.Media.MIME_TYPE, "audio/mp4")
            put(MediaStore.Audio.Media.RELATIVE_PATH, Environment.DIRECTORY_MUSIC + "/TASSO caller")
        }
        val uri = ctx.contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, v) ?: throw IllegalStateException("emplacement indisponible")
        ctx.contentResolver.openOutputStream(uri)?.use { o -> f.inputStream().use { it.copyTo(o) } }
        if (f.name == "lecture.m4a") f.delete()
        "Copie lisible placée dans Musique › TASSO caller"
    } catch (e: Exception) { "Export impossible : ${e.message}" }

    /** Sauvegardes et listes (JSON) dans Documents/TASSO caller. */
    fun ecrireTexte(nom: String, contenu: String): String = try {
        val f = File(dossier(), nom); f.writeText(contenu); "Fichier enregistré : Documents › TASSO caller › $nom"
    } catch (e: Exception) { "Écriture impossible : ${e.message}" }
}
