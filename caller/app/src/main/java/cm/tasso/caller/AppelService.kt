package cm.tasso.caller

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.ContactsContract
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.InCallService
import android.telecom.VideoProfile
import org.json.JSONObject

/** État des appels, partagé entre le service d'appel, l'écran et le pont JavaScript. */
object Telephonie {
    var service: AppelService? = null
    var appel: Call? = null
    var second: Call? = null                      // 2e appel : en sonnerie pendant un appel, ou mis en attente
    var ecouteur: ((String) -> Unit)? = null      // l'écran (WebView), s'il est ouvert
    val enAttente = mutableListOf<String>()       // événements à rejouer à l'ouverture de l'écran
    private val actifsVus = HashSet<Call>()
    private val debuts = HashMap<Call, Long>()
    private val main = Handler(Looper.getMainLooper())

    fun numero(c: Call): String = c.details?.handle?.schemeSpecificPart ?: ""
    fun sens(c: Call): String =
        if (c.details?.callDirection == Call.Details.DIRECTION_OUTGOING) "sortant" else "entrant"

    fun emettre(o: JSONObject) {
        val s = o.toString()
        val e = ecouteur
        if (e != null) main.post { e(s) } else synchronized(enAttente) { enAttente.add(s) }
    }

    fun etatJson(c: Call, etat: String) = JSONObject().apply {
        put("type", "etat"); put("etat", etat); put("num", numero(c)); put("sens", sens(c))
        put("cle", System.identityHashCode(c))
        val ct = c.details?.connectTimeMillis ?: 0L
        put("debut", if (ct > 0) ct else (debuts[c] ?: System.currentTimeMillis()))
        put("rec", Enregistreur.actif); put("auto", Enregistreur.auto)
        val a = service?.callAudioState
        put("muet", a?.isMuted == true); put("hp", a?.route == CallAudioState.ROUTE_SPEAKER)
        put("route", when (a?.route) {
            CallAudioState.ROUTE_BLUETOOTH -> "bluetooth"
            CallAudioState.ROUTE_WIRED_HEADSET -> "casque"
            CallAudioState.ROUTE_SPEAKER -> "hautparleur"
            else -> "ecouteur"
        })
    }

    fun etatCourant(): JSONObject? {
        val c = appel ?: return null
        val e = when (c.state) {
            Call.STATE_RINGING -> "sonnerie"
            Call.STATE_ACTIVE -> "actif"
            Call.STATE_HOLDING -> "attente"
            Call.STATE_DISCONNECTED -> return null
            else -> "composition"
        }
        return etatJson(c, e)
    }

    private fun jsonSecond(ctx: Context, c: Call, etat: String) =
        etatJson(c, etat).put("type", "second").put("nom", nomContact(ctx, numero(c)) ?: "")

    fun secondCourant(ctx: Context): JSONObject? {
        val c = second ?: return null
        return when (c.state) {
            Call.STATE_RINGING -> jsonSecond(ctx, c, "sonnerie")
            Call.STATE_HOLDING -> jsonSecond(ctx, c, "attente")
            Call.STATE_DISCONNECTED -> null
            else -> jsonSecond(ctx, c, "actif")
        }
    }

    fun changement(ctx: Context, c: Call) {
        debuts.getOrPut(c) { System.currentTimeMillis() }
        if (c == second && c != appel) {
            when (c.state) {
                Call.STATE_RINGING -> {
                    if (Reglages.bloquerArnaques(ctx) && Reglages.estArnaque(ctx, numero(c))) { c.reject(false, null); return }
                    emettre(jsonSecond(ctx, c, "sonnerie"))
                }
                Call.STATE_HOLDING -> emettre(jsonSecond(ctx, c, "attente"))
                Call.STATE_ACTIVE -> emettre(jsonSecond(ctx, c, "actif"))
                Call.STATE_DISCONNECTED -> terminer(ctx, c)
                else -> {}
            }
            return
        }
        when (c.state) {
            Call.STATE_RINGING -> {
                val num = numero(c)
                if (Reglages.bloquerArnaques(ctx) && Reglages.estArnaque(ctx, num)) { c.reject(false, null); return }
                emettre(etatJson(c, "sonnerie"))
                Notifs.sonnerie(ctx, num, nomContact(ctx, num))
                Annonceur.annoncerAppel(ctx, num, nomContact(ctx, num)) { c.state == Call.STATE_RINGING }
            }
            Call.STATE_DIALING, Call.STATE_CONNECTING, Call.STATE_PULLING_CALL -> {
                emettre(etatJson(c, "composition")); Notifs.enCours(ctx, numero(c))
            }
            Call.STATE_ACTIVE -> {
                Annonceur.arreter()
                if (actifsVus.add(c)) {
                    val num = numero(c)
                    if (sens(c) == "entrant" && Reglages.autoInconnus(ctx) && nomContact(ctx, num) == null && !Enregistreur.actif) {
                        if (Enregistreur.demarrer() == "ok") Enregistreur.auto = true
                    }
                }
                emettre(etatJson(c, "actif")); Notifs.enCours(ctx, numero(c))
            }
            Call.STATE_HOLDING -> emettre(etatJson(c, "attente"))
            Call.STATE_DISCONNECTED -> terminer(ctx, c)
        }
    }

    fun terminer(ctx: Context, c: Call) {
        if (!debuts.containsKey(c)) return
        val o = etatJson(c, "termine")
        val auto = Enregistreur.auto
        val ct = c.details?.connectTimeMillis ?: 0L
        o.put("duree", if (ct > 0) ((System.currentTimeMillis() - ct) / 1000).toInt() else 0)
        // Un seul appel à la fois est enregistré : on termine l'enregistrement avec le dernier appel.
        if (service?.calls?.none { it != c && it.state != Call.STATE_DISCONNECTED } != false) {
            Enregistreur.arreter()?.let { (temp, d) -> o.put("temp", temp); o.put("recDuree", d); o.put("auto", auto) }
        }
        val manque = sens(c) == "entrant" && ct <= 0L && c.details?.disconnectCause?.code == android.telecom.DisconnectCause.MISSED
        o.put("manque", manque)
        if (manque) Messages.appelManque(ctx, numero(c))
        debuts.remove(c); actifsVus.remove(c); Annonceur.arreter()
        if (c == second) { second = null; o.put("second", true) }
        emettre(o)
        if (appel == c) {
            appel = second ?: service?.calls?.lastOrNull { it != c && it.state != Call.STATE_DISCONNECTED }
            second = null
            // l'appel restant (en attente ou en sonnerie) devient l'appel principal à l'écran
            etatCourant()?.let { emettre(it) }
            appel?.let { if (it.state == Call.STATE_RINGING) Notifs.sonnerie(ctx, numero(it), nomContact(ctx, numero(it))) }
        }
        if (appel == null) Notifs.effacer(ctx)
    }

    fun nomContact(ctx: Context, num: String): String? {
        if (num.isBlank()) return null
        return try {
            ctx.contentResolver.query(
                Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(num)),
                arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null
            )?.use { if (it.moveToFirst()) it.getString(0) else null }
        } catch (_: Exception) { null }
    }

    // --- commandes venant de l'écran ---
    fun repondre() { appel?.answer(VideoProfile.STATE_AUDIO_ONLY) }
    fun refuser() { appel?.let { if (it.state == Call.STATE_RINGING) it.reject(false, null) else it.disconnect() } }
    fun raccrocher() { appel?.disconnect() }

    // --- double appel ---
    /** mode "attente" : l'appel en cours est mis en attente ; mode "terminer" : il est raccroché. */
    fun repondreSecond(mode: String) {
        val s = second ?: return
        val a = appel
        if (mode == "terminer") { appel = s; second = null; s.answer(VideoProfile.STATE_AUDIO_ONLY); a?.disconnect() }
        else { a?.hold(); appel = s; second = a; s.answer(VideoProfile.STATE_AUDIO_ONLY) }
    }
    fun refuserSecond() { second?.let { if (it.state == Call.STATE_RINGING) it.reject(false, null) else it.disconnect() } }
    fun ignorerSecond() {
        try { service?.getSystemService(android.telecom.TelecomManager::class.java)?.silenceRinger() } catch (_: Exception) { }
    }
    /** Passe à l'appel en attente ; l'appel en cours est mis en attente à son tour. */
    fun basculer() {
        val s = second ?: return
        val a = appel
        a?.hold(); appel = s; second = a; s.unhold()
    }
    fun attente(oui: Boolean) { appel?.let { if (oui) it.hold() else it.unhold() } }
    fun dtmf(ch: Char) { appel?.let { c -> c.playDtmfTone(ch); main.postDelayed({ c.stopDtmfTone() }, 180) } }
    @Suppress("DEPRECATION")
    fun muet(oui: Boolean) { service?.setMuted(oui) }
    @Suppress("DEPRECATION")
    fun hautParleur(oui: Boolean) {
        val s = service ?: return
        val routes = s.callAudioState?.supportedRouteMask ?: 0
        val sinon = when {
            routes and CallAudioState.ROUTE_BLUETOOTH != 0 -> CallAudioState.ROUTE_BLUETOOTH
            routes and CallAudioState.ROUTE_WIRED_HEADSET != 0 -> CallAudioState.ROUTE_WIRED_HEADSET
            else -> CallAudioState.ROUTE_EARPIECE
        }
        s.setAudioRoute(if (oui) CallAudioState.ROUTE_SPEAKER else sinon)
    }
}

/** Service appelé par Android pour chaque appel quand TASSO' caller est l'application Téléphone. */
class AppelService : InCallService() {
    override fun onCreate() { super.onCreate(); Plantages.installer(this) }
    private val rappel = object : Call.Callback() {
        override fun onStateChanged(call: Call, state: Int) { Telephonie.changement(this@AppelService, call); majProximite() }
    }

    /** Capteur de proximité : écran éteint quand le téléphone est à l'oreille. */
    private var verrouProximite: PowerManager.WakeLock? = null

    /** Actif pendant un appel sur l'écouteur ; jamais en sonnerie, ni en main libre, casque ou Bluetooth. */
    private fun majProximite() {
        try {
            val enLigne = calls.any {
                when (it.state) {
                    Call.STATE_ACTIVE, Call.STATE_HOLDING, Call.STATE_DIALING, Call.STATE_CONNECTING, Call.STATE_PULLING_CALL -> true
                    else -> false
                }
            }
            if (enLigne && callAudioState?.route == CallAudioState.ROUTE_EARPIECE) {
                val v = verrouProximite ?: run {
                    val pm = getSystemService(PowerManager::class.java)
                    if (!pm.isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK)) return
                    pm.newWakeLock(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK, "tassocaller:proximite")
                        .also { it.setReferenceCounted(false); verrouProximite = it }
                }
                if (!v.isHeld) v.acquire()
            } else libererProximite()
        } catch (_: Exception) { }
    }

    /** L'écran ne se rallume qu'une fois le téléphone éloigné de l'oreille. */
    private fun libererProximite() {
        try { verrouProximite?.let { if (it.isHeld) it.release(PowerManager.RELEASE_FLAG_WAIT_FOR_NO_PROXIMITY) } } catch (_: Exception) { }
    }

    override fun onCallAdded(call: Call) {
        super.onCallAdded(call)
        Telephonie.service = this
        val cur = Telephonie.appel
        if (cur != null && cur != call && cur.state != Call.STATE_DISCONNECTED) Telephonie.second = call   // appel pendant un autre appel
        else Telephonie.appel = call
        call.registerCallback(rappel)
        Telephonie.changement(this, call)
        majProximite()
        try {
            startActivity(Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra("appel", true))
        } catch (_: Exception) { /* la notification plein écran prend le relais */ }
    }

    /** « Revenir à l'appel » (bandeau ou pastille d'appel en haut de l'écran) : on réaffiche l'écran d'appel. */
    override fun onBringToForeground(showDialpad: Boolean) {
        super.onBringToForeground(showDialpad)
        try {
            startActivity(Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                .putExtra("appel", true))
        } catch (_: Exception) { }
    }

    override fun onCallRemoved(call: Call) {
        call.unregisterCallback(rappel)
        Telephonie.terminer(this, call)
        super.onCallRemoved(call)
        majProximite()
    }

    override fun onCallAudioStateChanged(audioState: CallAudioState?) {
        super.onCallAudioStateChanged(audioState)
        majProximite()
        Telephonie.appel?.let { Telephonie.etatCourant()?.let { o -> Telephonie.emettre(o) } }
    }

    override fun onDestroy() {
        libererProximite()
        Enregistreur.arreter()
        if (Telephonie.service === this) Telephonie.service = null
        super.onDestroy()
    }
}

/** Boutons des notifications (Répondre, Refuser, Raccrocher). */
class ActionsAppel : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            "repondre" -> Telephonie.repondre()
            "refuser" -> Telephonie.refuser()
            "raccrocher" -> Telephonie.raccrocher()
        }
    }
}

object Notifs {
    private const val CANAL = "appels"
    private const val CANAL_DISCRET = "appel_en_cours"
    private const val ID = 7

    private fun canal(ctx: Context): NotificationManager {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CANAL) == null) {
            nm.createNotificationChannel(NotificationChannel(CANAL, "Appels", NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(null, null); description = "Appels entrants et en cours"
            })
        }
        return nm
    }

    private fun canalDiscret(ctx: Context): NotificationManager {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CANAL_DISCRET) == null) {
            nm.createNotificationChannel(NotificationChannel(CANAL_DISCRET, "Appel en cours", NotificationManager.IMPORTANCE_LOW).apply {
                setSound(null, null); enableVibration(false); description = "Rappel discret de l'appel en cours (sans bandeau)"
            })
        }
        return nm
    }

    private fun ecran(ctx: Context) = PendingIntent.getActivity(ctx, 1,
        Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT).putExtra("appel", true),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    private fun action(ctx: Context, a: String, code: Int) = PendingIntent.getBroadcast(ctx, code,
        Intent(ctx, ActionsAppel::class.java).setAction(a), PendingIntent.FLAG_IMMUTABLE)

    fun sonnerie(ctx: Context, num: String, nom: String?) {
        // Écran allumé et déverrouillé : on ouvre directement l'écran d'appel de l'application,
        // avec une notification discrète (aucun bandeau en haut de l'écran).
        try {
            val pm = ctx.getSystemService(android.os.PowerManager::class.java)
            val kg = ctx.getSystemService(android.app.KeyguardManager::class.java)
            if (pm.isInteractive && !kg.isKeyguardLocked) {
                ctx.startActivity(Intent(ctx, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                    .putExtra("appel", true))
                val n = Notification.Builder(ctx, CANAL_DISCRET)
                    .setSmallIcon(android.R.drawable.sym_call_incoming)
                    .setContentTitle("Appel entrant")
                    .setContentText(nom ?: num.ifBlank { "Numéro masqué" })
                    .setCategory(Notification.CATEGORY_CALL)
                    .setOngoing(true).setOnlyAlertOnce(true)
                    .setContentIntent(ecran(ctx))
                    .addAction(Notification.Action.Builder(null, "Refuser", action(ctx, "refuser", 2)).build())
                    .addAction(Notification.Action.Builder(null, "Répondre", action(ctx, "repondre", 3)).build())
                    .build()
                canalDiscret(ctx).cancel(ID)
                canalDiscret(ctx).notify(ID, n)
                return
            }
        } catch (_: Exception) { }
        // Écran éteint ou verrouillé : notification plein écran (l'application s'ouvre par-dessus le verrouillage)
        try {
            val n = Notification.Builder(ctx, CANAL)
                .setSmallIcon(android.R.drawable.sym_call_incoming)
                .setContentTitle("Appel entrant")
                .setContentText(nom ?: num.ifBlank { "Numéro masqué" })
                .setCategory(Notification.CATEGORY_CALL)
                .setOngoing(true)
                .setFullScreenIntent(ecran(ctx), true)
                .setContentIntent(ecran(ctx))
                .addAction(Notification.Action.Builder(null, "Refuser", action(ctx, "refuser", 2)).build())
                .addAction(Notification.Action.Builder(null, "Répondre", action(ctx, "repondre", 3)).build())
                .build()
            canal(ctx).notify(ID, n)
        } catch (_: Exception) { }
    }

    fun enCours(ctx: Context, num: String) {
        // Style « appel en cours » d'Android : affiche la pastille d'appel (combiné + chrono) dans la barre d'état ;
        // la toucher ramène à l'écran d'appel de TASSO' caller.
        try {
            val nom = Telephonie.nomContact(ctx, num) ?: num.ifBlank { "Numéro masqué" }
            val personne = android.app.Person.Builder().setName(nom).setImportant(true).build()
            val debut = Telephonie.appel?.details?.connectTimeMillis?.takeIf { it > 0 } ?: System.currentTimeMillis()
            val n = Notification.Builder(ctx, CANAL_DISCRET)
                .setSmallIcon(android.R.drawable.sym_action_call)
                .setStyle(Notification.CallStyle.forOngoingCall(personne, action(ctx, "raccrocher", 4)))
                .setCategory(Notification.CATEGORY_CALL)
                .setOngoing(true).setOnlyAlertOnce(true)
                .setUsesChronometer(true).setWhen(debut)
                .setContentIntent(ecran(ctx))
                .setFullScreenIntent(ecran(ctx), false)   // exigé par Android pour ce style ; canal discret = pas d'ouverture forcée
                .build()
            canal(ctx).cancel(ID)
            canalDiscret(ctx).notify(ID + 1, n)
            return
        } catch (_: Exception) { }
        try {
            val n = Notification.Builder(ctx, CANAL_DISCRET)
                .setSmallIcon(android.R.drawable.sym_action_call)
                .setContentTitle("Appel en cours")
                .setContentText(Telephonie.nomContact(ctx, num) ?: num)
                .setCategory(Notification.CATEGORY_CALL)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(ecran(ctx))
                .addAction(Notification.Action.Builder(null, "Raccrocher", action(ctx, "raccrocher", 4)).build())
                .build()
            canal(ctx).cancel(ID)          // retire la notification de sonnerie (haute importance)
            canalDiscret(ctx).notify(ID + 1, n)
        } catch (_: Exception) { }
    }

    fun effacer(ctx: Context) { try { canal(ctx).cancel(ID); canalDiscret(ctx).cancel(ID + 1) } catch (_: Exception) { } }
}
