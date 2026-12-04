package cm.tasso.caller

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Tasks
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Envoi automatique des enregistrements conservés vers Google Drive, dossier « TASSO caller ».
 * Autorisation limitée aux fichiers créés par l'application (drive.file).
 * Sans connexion, les fichiers attendent et partent au prochain essai.
 */
object Drive {
    const val PORTEE = "https://www.googleapis.com/auth/drive.file"
    private const val DOSSIER = "TASSO caller"
    private val fil = Executors.newSingleThreadExecutor()

    private fun p(c: Context) = c.getSharedPreferences("drive", Context.MODE_PRIVATE)
    fun actif(c: Context) = p(c).getBoolean("actif", false)
    fun setActif(c: Context, v: Boolean) = p(c).edit().putBoolean("actif", v).apply()
    fun enAttente(c: Context): Set<String> = p(c).getStringSet("attente", emptySet())!!.toSet()
    private fun setAttente(c: Context, s: Set<String>) = p(c).edit().putStringSet("attente", s).apply()

    fun requete(): AuthorizationRequest =
        AuthorizationRequest.builder().setRequestedScopes(listOf(Scope(PORTEE))).build()

    fun etat(c: Context): String = JSONObject()
        .put("actif", actif(c)).put("attente", enAttente(c).size)
        .put("message", p(c).getString("message", "") ?: "").toString()

    private fun message(c: Context, m: String, fichier: String? = null, ok: Boolean? = null) {
        p(c).edit().putString("message", m).apply()
        Telephonie.emettre(JSONObject().put("type", "drive").put("message", m).apply {
            if (fichier != null) put("fichier", fichier)
            if (ok != null) put("ok", ok)
        })
    }

    /** Ajoute un enregistrement à envoyer, puis lance l'envoi. */
    fun ajouter(c: Context, nom: String) {
        if (!actif(c)) return
        setAttente(c, enAttente(c) + nom)
        envoyer(c)
    }

    fun envoyer(c: Context) {
        val ctx = c.applicationContext
        if (!actif(ctx) || enAttente(ctx).isEmpty()) return
        fil.execute { try { traiter(ctx) } catch (e: Exception) { message(ctx, "Drive : envoi interrompu (${e.message}). Nouvel essai plus tard.") } }
    }

    private fun connecte(c: Context): Boolean {
        val cm = c.getSystemService(ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun jeton(c: Context): String? {
        val r = Tasks.await(Identity.getAuthorizationClient(c).authorize(requete()), 40, TimeUnit.SECONDS)
        return if (r.hasResolution()) null else r.accessToken
    }

    private fun traiter(c: Context) {
        val liste = enAttente(c)
        if (liste.isEmpty()) return
        if (!connecte(c)) { message(c, "Drive : pas de connexion, ${liste.size} enregistrement(s) en attente."); return }
        val t = jeton(c) ?: run { message(c, "Drive : reconnectez Google Drive dans Outils › Paramètres."); return }
        val dossier = dossierId(c, t)
        for (nom in liste) {
            val f = File(Coffre.dossier(), nom)
            if (!f.exists()) { setAttente(c, enAttente(c) - nom); continue }
            televerser(t, dossier, f)
            setAttente(c, enAttente(c) - nom)
            message(c, "☁️ Envoyé sur Google Drive : $nom", nom, true)
        }
    }

    private fun dossierId(c: Context, t: String): String {
        p(c).getString("dossierId", null)?.let { id ->
            // le dossier existe-t-il toujours (pas mis à la corbeille) ?
            val r = appel("GET", "https://www.googleapis.com/drive/v3/files/$id?fields=id,trashed", t)
            if (r.first == 200 && !JSONObject(r.second).optBoolean("trashed")) return id
        }
        val q = URLEncoder.encode("name='$DOSSIER' and mimeType='application/vnd.google-apps.folder' and trashed=false", "UTF-8")
        val r = appel("GET", "https://www.googleapis.com/drive/v3/files?q=$q&fields=files(id)", t)
        val existants = if (r.first == 200) JSONObject(r.second).optJSONArray("files") else null
        val id = if (existants != null && existants.length() > 0) existants.getJSONObject(0).getString("id") else {
            val cr = appel("POST", "https://www.googleapis.com/drive/v3/files?fields=id", t,
                JSONObject().put("name", DOSSIER).put("mimeType", "application/vnd.google-apps.folder").toString())
            if (cr.first !in 200..299) throw IllegalStateException("création du dossier refusée (${cr.first})")
            JSONObject(cr.second).getString("id")
        }
        p(c).edit().putString("dossierId", id).apply()
        return id
    }

    /** Envoi « reprenable » (adapté aux longs enregistrements). */
    private fun televerser(t: String, dossier: String, f: File) {
        val init = URL("https://www.googleapis.com/upload/drive/v3/files?uploadType=resumable").openConnection() as HttpURLConnection
        init.requestMethod = "POST"
        init.setRequestProperty("Authorization", "Bearer $t")
        init.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
        init.setRequestProperty("X-Upload-Content-Type", "audio/mp4")
        init.setRequestProperty("X-Upload-Content-Length", f.length().toString())
        init.doOutput = true
        init.outputStream.use { it.write(JSONObject().put("name", f.name).put("parents", org.json.JSONArray().put(dossier)).toString().toByteArray()) }
        if (init.responseCode !in 200..299) throw IllegalStateException("Drive a refusé l'envoi (${init.responseCode})")
        val adresse = init.getHeaderField("Location") ?: throw IllegalStateException("adresse d'envoi absente")
        init.disconnect()

        val up = URL(adresse).openConnection() as HttpURLConnection
        up.requestMethod = "PUT"
        up.setRequestProperty("Content-Type", "audio/mp4")
        up.setFixedLengthStreamingMode(f.length())
        up.doOutput = true
        up.connectTimeout = 30000; up.readTimeout = 120000
        up.outputStream.use { o -> f.inputStream().use { it.copyTo(o, 64 * 1024) } }
        val code = up.responseCode
        up.disconnect()
        if (code !in 200..299) throw IllegalStateException("envoi incomplet (${code})")
    }

    private fun appel(methode: String, url: String, t: String, corps: String? = null): Pair<Int, String> {
        val c = URL(url).openConnection() as HttpURLConnection
        c.requestMethod = methode
        c.setRequestProperty("Authorization", "Bearer $t")
        c.connectTimeout = 30000; c.readTimeout = 60000
        if (corps != null) {
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            c.outputStream.use { it.write(corps.toByteArray()) }
        }
        val code = c.responseCode
        val txt = try { (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.readText() ?: "" } catch (_: Exception) { "" }
        c.disconnect()
        return Pair(code, txt)
    }
}
