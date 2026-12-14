package cm.tasso.momo

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Telephony
import android.telephony.SubscriptionManager
import org.json.JSONArray
import org.json.JSONObject

/** Événements envoyés à l'interface quand elle est ouverte. */
object Evenements {
    @Volatile var ecouteur: ((String) -> Unit)? = null
    fun emettre(o: JSONObject) { ecouteur?.invoke(o.toString()) }
}

/** Reconnaît un SMS d'opération Mobile Money. */
object Filtre {
    fun norm(s: String) = s.lowercase().replace(Regex("[^a-z0-9]"), "")
    private val montant = Regex("\\d\\s*(F\\s?CFA|FCFA|XAF)", RegexOption.IGNORE_CASE)
    private val momo = Regex("(mobile money|momo|argent mobile)", RegexOption.IGNORE_CASE)
    private val operation = Regex("(solde|balance|transaction|retrait|transfert|re[çc]u|paiement)", RegexOption.IGNORE_CASE)

    fun liste(c: Context): List<String> =
        (c.getSharedPreferences("momo", 0).getString("expediteurs", "") ?: "")
            .split(",").map { norm(it) }.filter { it.isNotEmpty() }

    /** Expéditeur MoMo connu, ou SMS qui parle lui-même de Mobile Money ; il faut un montant et une opération. */
    fun estMomo(adresse: String, texte: String, liste: List<String>): Boolean {
        val a = norm(adresse)
        val expediteur = liste.any { a == it || a.contains(it) }
        return (expediteur || momo.containsMatchIn(texte)) && montant.containsMatchIn(texte) && operation.containsMatchIn(texte)
    }
}

/** SMS reçus pendant que l'interface est fermée : gardés jusqu'à la prochaine ouverture. */
object Attente {
    fun ajouter(c: Context, o: JSONObject) {
        val p = c.getSharedPreferences("momo", 0)
        val l = try { JSONArray(p.getString("attente", "[]")) } catch (_: Exception) { JSONArray() }
        l.put(o)
        p.edit().putString("attente", l.toString()).apply()
    }
    fun vider(c: Context): String {
        val p = c.getSharedPreferences("momo", 0)
        val s = p.getString("attente", "[]") ?: "[]"
        p.edit().putString("attente", "[]").apply()
        return s
    }
}

object Notif {
    private const val CANAL = "operations"
    fun canal(c: Context) {
        val nm = c.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CANAL) == null)
            nm.createNotificationChannel(NotificationChannel(CANAL, "Opérations Mobile Money", NotificationManager.IMPORTANCE_DEFAULT))
    }
    fun nouvelle(c: Context, texte: String) {
        if (c.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        canal(c)
        // on retire la publicité placée avant l'opération
        val debut = Regex("(Vous avez|Une transaction de|Transfert de|Votre paiement|Retrait de|You have)", RegexOption.IGNORE_CASE).find(texte)?.range?.first ?: 0
        val utile = texte.substring(debut).take(220)
        val pi = PendingIntent.getActivity(c, 1, Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(c, CANAL)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle("TASSO' MoMo : nouvelle opération")
            .setContentText(utile)
            .setStyle(Notification.BigTextStyle().bigText(utile))
            .setContentIntent(pi).setAutoCancel(true).build()
        c.getSystemService(NotificationManager::class.java).notify((System.currentTimeMillis() % 100000).toInt(), n)
    }
}

/** Nouveau SMS : s'il s'agit d'une opération MoMo, il est transmis au journal (ou mis en attente) et signalé. */
class SmsRecepteur : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val msgs = try { Telephony.Sms.Intents.getMessagesFromIntent(i) } catch (_: Exception) { null } ?: return
        if (msgs.isEmpty()) return
        val adresse = msgs[0].originatingAddress ?: ""
        val texte = msgs.joinToString("") { it.messageBody ?: "" }
        if (!Filtre.estMomo(adresse, texte, Filtre.liste(c))) return
        val sub = i.getIntExtra(SubscriptionManager.EXTRA_SUBSCRIPTION_INDEX, i.getIntExtra("subscription", -1))
        val o = JSONObject().put("type", "sms").put("from", adresse).put("body", texte)
            .put("date", msgs[0].timestampMillis.takeIf { it > 0 } ?: System.currentTimeMillis())
            .put("subId", if (sub >= 0) sub.toString() else "")
        if (Evenements.ecouteur != null) Evenements.emettre(o) else Attente.ajouter(c, o)
        Notif.nouvelle(c, texte)
    }
}
