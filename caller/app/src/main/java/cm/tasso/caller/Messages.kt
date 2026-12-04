package cm.tasso.caller

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.telephony.SmsManager

/** Ouvertures de messages (SMS, WhatsApp), rappels programmés et appels manqués. */
object Messages {
    private const val CANAL = "rappels"

    fun numeroInternational(num: String): String {
        var d = num.filter { it.isDigit() }
        if (num.trim().startsWith("00")) d = d.drop(2) else if (!num.trim().startsWith("+") && d.length == 9) d = "237$d"
        return d
    }

    fun intentSms(num: String, texte: String): Intent =
        Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(num))).putExtra("sms_body", texte)

    fun intentWhatsApp(c: Context, num: String, texte: String): Intent {
        val u = Uri.parse("https://wa.me/" + numeroInternational(num) + if (texte.isNotBlank()) "?text=" + Uri.encode(texte) else "")
        val i = Intent(Intent.ACTION_VIEW, u)
        for (p in listOf("com.whatsapp", "com.whatsapp.w4b")) {
            try { c.packageManager.getPackageInfo(p, 0); return i.setPackage(p) } catch (_: Exception) { }
        }
        return i
    }

    fun whatsappInstalle(c: Context) = listOf("com.whatsapp", "com.whatsapp.w4b").any {
        try { c.packageManager.getPackageInfo(it, 0); true } catch (_: Exception) { false }
    }

    private fun canal(c: Context): NotificationManager {
        val nm = c.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CANAL) == null)
            nm.createNotificationChannel(NotificationChannel(CANAL, "Rappels et appels manqués", NotificationManager.IMPORTANCE_HIGH))
        return nm
    }

    private fun pi(c: Context, code: Int, i: Intent) =
        PendingIntent.getActivity(c, code, i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    private fun appeler(c: Context, num: String) = Intent(c, MainActivity::class.java)
        .setAction("cm.tasso.caller.APPELER").setData(Uri.fromParts("tel", num, null))

    /** Notification avec boutons Appeler / SMS / WhatsApp. */
    fun notifier(c: Context, id: Int, titre: String, texte: String, num: String, message: String) {
        try {
            val b = Notification.Builder(c, CANAL)
                .setSmallIcon(android.R.drawable.ic_popup_reminder)
                .setContentTitle(titre).setContentText(texte)
                .setStyle(Notification.BigTextStyle().bigText(texte))
                .setAutoCancel(true)
                .setContentIntent(pi(c, id * 10, Intent(c, MainActivity::class.java)))
                .addAction(Notification.Action.Builder(null, "📞 Appeler", pi(c, id * 10 + 1, appeler(c, num))).build())
                .addAction(Notification.Action.Builder(null, "SMS", pi(c, id * 10 + 2, intentSms(num, message))).build())
            if (whatsappInstalle(c)) b.addAction(Notification.Action.Builder(null, "WhatsApp", pi(c, id * 10 + 3, intentWhatsApp(c, num, message))).build())
            canal(c).notify(id, b.build())
        } catch (_: Exception) { }
    }

    // ---------- Rappels programmés ----------
    fun programmer(c: Context, id: Int, num: String, nom: String, quand: Long, note: String) {
        val i = Intent(c, RappelRecepteur::class.java).putExtra("id", id).putExtra("num", num).putExtra("nom", nom).putExtra("note", note)
        val p = PendingIntent.getBroadcast(c, id, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val am = c.getSystemService(AlarmManager::class.java)
        if (am.canScheduleExactAlarms()) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, quand, p)
        else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, quand, p)
    }
    fun annuler(c: Context, id: Int) {
        val p = PendingIntent.getBroadcast(c, id, Intent(c, RappelRecepteur::class.java), PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE)
        if (p != null) { c.getSystemService(AlarmManager::class.java).cancel(p); p.cancel() }
    }

    // ---------- Appels manqués ----------
    fun appelManque(c: Context, num: String) {
        if (num.isBlank()) return
        val p = c.getSharedPreferences("natif", Context.MODE_PRIVATE)
        val mode = p.getString("manqueMode", "notification") ?: "notification"
        if (mode == "non") return
        val nom = Telephonie.nomContact(c, num)
        if (p.getString("manqueCible", "contacts") == "contacts" && nom == null) return
        val msg = p.getString("manqueTexte", "") ?: ""
        if (mode == "sms" && msg.isNotBlank() && c.checkSelfPermission(Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED) {
            try {
                val sm = c.getSystemService(SmsManager::class.java)
                sm.sendMultipartTextMessage(num, null, sm.divideMessage(msg), null, null)
                notifierSimple(c, "SMS envoyé à ${nom ?: num}", "Réponse automatique à l'appel manqué : « $msg »")
                return
            } catch (_: Exception) { }
        }
        notifier(c, 9000 + (num.hashCode() and 0x3ff), "Appel manqué : ${nom ?: num}", "Touchez SMS ou WhatsApp pour envoyer : « $msg »", num, msg)
    }

    private fun notifierSimple(c: Context, titre: String, texte: String) {
        try { canal(c).notify((System.currentTimeMillis() % 100000).toInt(), Notification.Builder(c, CANAL)
            .setSmallIcon(android.R.drawable.stat_notify_chat).setContentTitle(titre).setContentText(texte).setAutoCancel(true).build()) } catch (_: Exception) { }
    }
}

/** Réveil d'un rappel programmé. */
class RappelRecepteur : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val num = i.getStringExtra("num") ?: return
        val nom = i.getStringExtra("nom")?.ifBlank { null } ?: num
        val note = i.getStringExtra("note") ?: ""
        Messages.notifier(c, i.getIntExtra("id", 1) and 0x7fffffff, "⏰ Rappeler $nom", if (note.isBlank()) "C'est l'heure de rappeler $nom ($num)." else note, num, "")
        Telephonie.emettre(org.json.JSONObject().put("type", "rappelEchu").put("id", i.getIntExtra("id", 0)))
    }
}
