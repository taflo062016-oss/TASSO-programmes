package cm.tasso.momo

import android.Manifest
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.Settings
import android.webkit.JavascriptInterface
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Fonctions du téléphone accessibles depuis l'interface (objet JavaScript « Android »). */
class Pont(private val a: MainActivity) {
    private val main = Handler(Looper.getMainLooper())

    /** Exécute sur le fil principal et attend le résultat. */
    private fun <T> ui(defaut: T, bloc: () -> T): T {
        if (Looper.myLooper() == Looper.getMainLooper()) return try { bloc() } catch (e: Exception) { defaut }
        var r = defaut
        val l = CountDownLatch(1)
        main.post { try { r = bloc() } catch (_: Exception) { } finally { l.countDown() } }
        l.await(5, TimeUnit.SECONDS)
        return r
    }
    private fun ok(p: String) = a.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    // ---------- Autorisations ----------
    @JavascriptInterface fun etat(): String = JSONObject()
        .put("sms", ok(Manifest.permission.READ_SMS))
        .put("recevoir", ok(Manifest.permission.RECEIVE_SMS))
        .put("tel", ok(Manifest.permission.READ_PHONE_STATE))
        .put("notif", ok(Manifest.permission.POST_NOTIFICATIONS))
        .put("version", try { a.packageManager.getPackageInfo(a.packageName, 0).versionName } catch (_: Exception) { "?" })
        .toString()
    @JavascriptInterface fun demanderAutorisations() = ui(Unit) { a.demanderAutorisations() }
    @JavascriptInterface fun ouvrirInfosAppli() = ui(Unit) {
        a.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${a.packageName}")))
    }
    /** Liste des expéditeurs MoMo (Paramètres de l'interface), utile au récepteur de SMS. */
    @JavascriptInterface fun reglages(expediteurs: String) {
        a.getSharedPreferences("momo", 0).edit().putString("expediteurs", expediteurs).apply()
    }

    // ---------- Cartes SIM ----------
    @JavascriptInterface fun sims(): String = try {
        val l = JSONArray()
        if (ok(Manifest.permission.READ_PHONE_STATE)) {
            val sm = a.getSystemService(android.telephony.SubscriptionManager::class.java)
            sm.activeSubscriptionInfoList?.forEach { s ->
                var numero = ""
                if (ok(Manifest.permission.READ_PHONE_NUMBERS)) try {
                    numero = if (android.os.Build.VERSION.SDK_INT >= 33) sm.getPhoneNumber(s.subscriptionId)
                             else (@Suppress("DEPRECATION") s.number ?: "")
                } catch (_: Exception) { }
                l.put(JSONObject().put("id", s.subscriptionId).put("slot", s.simSlotIndex)
                    .put("nom", s.carrierName?.toString() ?: "").put("numero", numero))
            }
        }
        l.toString()
    } catch (e: Exception) { "[]" }

    // ---------- SMS ----------
    /** SMS MoMo de la boîte de réception reçus après « depuis » (millisecondes). */
    @JavascriptInterface fun lireSms(depuis: String, expediteurs: String): String {
        if (!ok(Manifest.permission.READ_SMS)) return "[]"
        val liste = expediteurs.split(",").map { Filtre.norm(it) }.filter { it.isNotEmpty() }
        val l = JSONArray()
        try {
            a.contentResolver.query(Uri.parse("content://sms/inbox"), null, "date > ?",
                arrayOf((depuis.toDoubleOrNull()?.toLong() ?: 0L).toString()), "date ASC")?.use { c ->
                val iA = c.getColumnIndex("address"); val iB = c.getColumnIndex("body")
                val iD = c.getColumnIndex("date"); val iS = c.getColumnIndex("sub_id")
                while (c.moveToNext()) {
                    val adresse = c.getString(iA) ?: ""
                    val texte = c.getString(iB) ?: ""
                    if (!Filtre.estMomo(adresse, texte, liste)) continue
                    val o = JSONObject().put("from", adresse).put("body", texte).put("date", c.getLong(iD))
                    if (iS >= 0) o.put("subId", c.getInt(iS).toString())
                    l.put(o)
                }
            }
        } catch (_: Exception) { }
        return l.toString()
    }
    /** SMS arrivés pendant que l'interface était fermée. */
    @JavascriptInterface fun enAttente(): String = Attente.vider(a)

    // ---------- Fichiers : dossier par défaut « Documents/TASSO MoMo » ----------
    @JavascriptInterface fun enregistrerFichier(nom: String, contenu: String, type: String): String = try {
        val v = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, nom)
            put(MediaStore.MediaColumns.MIME_TYPE, type.substringBefore(";").ifBlank { "text/plain" })
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOCUMENTS + "/TASSO MoMo")
        }
        val uri = a.contentResolver.insert(MediaStore.Files.getContentUri("external"), v) ?: throw IllegalStateException("création refusée")
        a.contentResolver.openOutputStream(uri)?.use { it.write(contenu.toByteArray(Charsets.UTF_8)) }
        "Enregistré dans Documents/TASSO MoMo/$nom"
    } catch (e: Exception) { "❌ Enregistrement impossible : ${e.message}" }

    @JavascriptInterface fun imprimer(html: String, titre: String) = ui(Unit) { a.imprimer(html, titre) }
    @JavascriptInterface fun quitter() = ui(Unit) { a.finishAndRemoveTask() }

    // ---------- Mise à jour ----------
    @JavascriptInterface fun verifierMaj() = Maj.verifier(a)
    @JavascriptInterface fun installerMaj() = ui(Unit) { Maj.installer(a) }
    @JavascriptInterface fun annulerMaj() { Maj.annule = true }
}
