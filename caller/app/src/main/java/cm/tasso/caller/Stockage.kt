package cm.tasso.caller

import android.content.ContentProviderOperation
import android.content.Context
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds
import android.provider.ContactsContract.RawContacts
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Fiches de contacts telles qu'elles sont rangées dans le téléphone :
 * chaque « fiche » (raw contact) appartient à un lieu de stockage (carte SIM, téléphone, compte Google…).
 */
object Stockage {
    fun source(type: String?): String {
        val t = (type ?: "").lowercase()
        return when {
            t.isBlank() || t.contains("local") || t.contains("phone") && !t.contains("sim") || t == "com.motorola.android.contacts.phone" -> "telephone"
            t.contains("sim") || t.contains("icc") || t.contains("usim") -> "sim"
            t == "com.google" -> "google"
            t.contains("whatsapp") -> "whatsapp"
            else -> "autre"
        }
    }

    fun lister(c: Context): String {
        val fiches = LinkedHashMap<Long, JSONObject>()
        c.contentResolver.query(RawContacts.CONTENT_URI,
            arrayOf(RawContacts._ID, RawContacts.CONTACT_ID, RawContacts.ACCOUNT_TYPE, RawContacts.ACCOUNT_NAME, RawContacts.DISPLAY_NAME_PRIMARY),
            RawContacts.DELETED + "=0", null, null)?.use { k ->
            while (k.moveToNext()) {
                val type = k.getString(2)
                fiches[k.getLong(0)] = JSONObject().put("id", k.getLong(0)).put("contactId", k.getLong(1))
                    .put("nom", k.getString(4) ?: "").put("source", source(type))
                    .put("compte", k.getString(3) ?: "").put("typeCompte", type ?: "").put("nums", JSONArray())
            }
        }
        c.contentResolver.query(ContactsContract.Data.CONTENT_URI,
            arrayOf(ContactsContract.Data.RAW_CONTACT_ID, CommonDataKinds.Phone.NUMBER),
            ContactsContract.Data.MIMETYPE + "=?", arrayOf(CommonDataKinds.Phone.CONTENT_ITEM_TYPE), null)?.use { d ->
            while (d.moveToNext()) fiches[d.getLong(0)]?.getJSONArray("nums")?.put(d.getString(1) ?: "")
        }
        return JSONArray(fiches.values).toString()
    }

    /** Sauvegarde les fiches puis les supprime. Renvoie un message en français. */
    fun supprimer(c: Context, idsCsv: String, fichesJson: String): String {
        val ids = idsCsv.split(",").mapNotNull { it.trim().toLongOrNull() }
        if (ids.isEmpty()) return "Rien à supprimer"
        val sauvegarde = try {
            val nom = "contacts-supprimes-" + SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.FRANCE).format(Date()) + ".json"
            File(Coffre.dossier(), nom).writeText(fichesJson); nom
        } catch (e: Exception) { return "Sauvegarde impossible avant suppression : ${e.message}" }
        var n = 0
        for (id in ids) {
            try { n += c.contentResolver.delete(RawContacts.CONTENT_URI, RawContacts._ID + "=?", arrayOf(id.toString())) } catch (_: Exception) { }
        }
        return "ok|$n|$sauvegarde"
    }

    /** Recrée une fiche dans la mémoire du téléphone (nom + numéros). */
    fun restaurer(c: Context, ficheJson: String): String = try {
        val f = JSONObject(ficheJson)
        val ops = ArrayList<ContentProviderOperation>()
        ops.add(ContentProviderOperation.newInsert(RawContacts.CONTENT_URI)
            .withValue(RawContacts.ACCOUNT_TYPE, null).withValue(RawContacts.ACCOUNT_NAME, null).build())
        ops.add(ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
            .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
            .withValue(ContactsContract.Data.MIMETYPE, CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE)
            .withValue(CommonDataKinds.StructuredName.DISPLAY_NAME, f.optString("nom")).build())
        val nums = f.optJSONArray("nums") ?: JSONArray()
        for (i in 0 until nums.length()) ops.add(ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
            .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
            .withValue(ContactsContract.Data.MIMETYPE, CommonDataKinds.Phone.CONTENT_ITEM_TYPE)
            .withValue(CommonDataKinds.Phone.NUMBER, nums.getString(i))
            .withValue(CommonDataKinds.Phone.TYPE, CommonDataKinds.Phone.TYPE_MOBILE).build())
        c.contentResolver.applyBatch(ContactsContract.AUTHORITY, ops); "ok"
    } catch (e: Exception) { "Restauration impossible : ${e.message}" }

    fun sauvegardes(): String {
        val l = JSONArray()
        Coffre.dossier().listFiles { f -> f.name.startsWith("contacts-supprimes-") }?.sortedByDescending { it.name }?.take(20)?.forEach {
            l.put(JSONObject().put("nom", it.name).put("contenu", try { JSONArray(it.readText()) } catch (_: Exception) { JSONArray() }))
        }
        return l.toString()
    }
}
