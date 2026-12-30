package cm.tasso.caller

import android.Manifest
import android.app.role.RoleManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentUris
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.CallLog
import android.provider.ContactsContract
import android.provider.Settings
import android.telecom.TelecomManager
import android.webkit.JavascriptInterface
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Fonctions du téléphone accessibles depuis l'interface (objet JavaScript « Android »). */
class Pont(private val a: MainActivity) {
    private val main = Handler(Looper.getMainLooper())
    private var lecteur: MediaPlayer? = null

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

    // ---------- Configuration ----------
    @JavascriptInterface fun etat(): String = JSONObject().apply {
        put("role", a.getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_DIALER))
        put("enregistreur", EnregistreurService.instance != null)
        put("autorisations", JSONObject().apply {
            put("micro", ok(Manifest.permission.RECORD_AUDIO))
            put("tel", ok(Manifest.permission.CALL_PHONE) && ok(Manifest.permission.READ_PHONE_STATE))
            put("contacts", ok(Manifest.permission.READ_CONTACTS))
            put("journal", ok(Manifest.permission.READ_CALL_LOG))
            put("notif", ok(Manifest.permission.POST_NOTIFICATIONS))
        })
    }.toString()
    @JavascriptInterface fun demanderRole() = ui(Unit) { a.demanderRole() }
    @JavascriptInterface fun demanderAutorisations() = ui(Unit) { a.demanderAutorisations() }
    @JavascriptInterface fun ouvrirAccessibilite() = ui(Unit) { a.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
    @JavascriptInterface fun ouvrirInfosAppli() = ui(Unit) {
        a.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${a.packageName}")))
    }
    @JavascriptInterface fun reglages(json: String) { try { Reglages.enregistrer(a, json) } catch (_: Exception) { } }
    @JavascriptInterface fun synchro(): String {
        val l = JSONArray()
        synchronized(Telephonie.enAttente) { Telephonie.enAttente.forEach { l.put(JSONObject(it)) }; Telephonie.enAttente.clear() }
        Telephonie.etatCourant()?.let { l.put(it) }
        Telephonie.secondCourant(a)?.let { l.put(it) }
        if (a.assistantDemande) { a.assistantDemande = false; l.put(JSONObject().put("type", "assistant")) }
        a.numeroAComposer?.let { l.put(JSONObject().put("type", "composer").put("num", it)); a.numeroAComposer = null }
        return l.toString()
    }

    // ---------- Contacts et journal ----------
    @JavascriptInterface fun contacts(): String {
        val l = JSONArray()
        if (!ok(Manifest.permission.READ_CONTACTS)) return l.toString()
        val vus = HashSet<String>()
        a.contentResolver.query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(ContactsContract.CommonDataKinds.Phone.CONTACT_ID, ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER, ContactsContract.CommonDataKinds.Phone.PHOTO_THUMBNAIL_URI,
                ContactsContract.CommonDataKinds.Phone.TYPE, ContactsContract.CommonDataKinds.Phone.LABEL), null, null,
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC")?.use { c ->
            while (c.moveToNext()) {
                val num = c.getString(2) ?: continue
                val cle = c.getLong(0).toString() + num.filter { it.isDigit() }.takeLast(9)
                if (!vus.add(cle)) continue
                val o = JSONObject().put("id", c.getLong(0)).put("nom", c.getString(1) ?: num).put("num", num)
                photo(c.getString(3))?.let { o.put("photo", it) }
                try {
                    val t = ContactsContract.CommonDataKinds.Phone.getTypeLabel(a.resources, c.getInt(4), c.getString(5) ?: "").toString()
                    if (t.isNotBlank()) o.put("type", t)
                } catch (_: Exception) { }
                l.put(o)
            }
        }
        return l.toString()
    }

    /**
     * Contacts présents sur WhatsApp : l'application WhatsApp inscrit elle-même ces informations
     * dans le carnet d'adresses du téléphone. Renvoie { "699123456": "wa" | "wab" } (wab = WhatsApp Business).
     */
    @JavascriptInterface fun whatsapp(): String {
        val o = JSONObject()
        if (!ok(Manifest.permission.READ_CONTACTS)) return o.toString()
        val types = mapOf("vnd.android.cursor.item/vnd.com.whatsapp.profile" to "wa",
                          "vnd.android.cursor.item/vnd.com.whatsapp.w4b.profile" to "wab")
        try {
            a.contentResolver.query(ContactsContract.Data.CONTENT_URI,
                arrayOf(ContactsContract.Data.MIMETYPE, ContactsContract.Data.DATA1),
                ContactsContract.Data.MIMETYPE + " IN (?,?)", types.keys.toTypedArray(), null)?.use { c ->
                while (c.moveToNext()) {
                    val jid = c.getString(1) ?: continue
                    val cle = jid.substringBefore("@").filter { it.isDigit() }.takeLast(9)
                    if (cle.length >= 6 && !o.has(cle)) o.put(cle, types[c.getString(0)])
                }
            }
        } catch (_: Exception) { }
        return o.toString()
    }
    @JavascriptInterface fun ouvrirWhatsApp(num: String) = ui(Unit) {
        var d = num.filter { it.isDigit() }
        if (num.trim().startsWith("00")) d = d.drop(2) else if (!num.trim().startsWith("+") && d.length == 9) d = "237$d"
        val u = Uri.parse("https://wa.me/$d")
        val essais = listOf("com.whatsapp", "com.whatsapp.w4b", null)
        for (p in essais) {
            try { a.startActivity(Intent(Intent.ACTION_VIEW, u).apply { if (p != null) setPackage(p) }); return@ui }
            catch (_: Exception) { }
        }
    }
    /** Icône de l'application WhatsApp installée sur le téléphone (lue telle quelle, comme dans le menu Partager). */
    private var iconeWA: String? = null
    @JavascriptInterface fun iconeWhatsApp(): String {
        iconeWA?.let { return it }
        for (p in listOf("com.whatsapp", "com.whatsapp.w4b")) {
            try {
                val d = a.packageManager.getApplicationIcon(p)
                val t = 96
                val bmp = android.graphics.Bitmap.createBitmap(t, t, android.graphics.Bitmap.Config.ARGB_8888)
                val cv = android.graphics.Canvas(bmp)
                d.setBounds(0, 0, t, t); d.draw(cv)
                val out = java.io.ByteArrayOutputStream()
                bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
                iconeWA = "data:image/png;base64," + android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP)
                return iconeWA!!
            } catch (_: Exception) { }
        }
        return ""
    }
    /** Bascule vers WhatsApp : raccroche (si demandé), ouvre la discussion et met TASSO' caller en arrière-plan. */
    @JavascriptInterface fun basculerWhatsApp(num: String, raccrocher: Boolean) = ui(Unit) {
        if (raccrocher) Telephonie.raccrocher()
        a.startActivity(Messages.intentWhatsApp(a, num, ""))
        if (raccrocher) a.moveTaskToBack(true)
    }

    /** Vignette de la photo du contact (si le téléphone en a une), en image intégrée. */
    private val photos = HashMap<String, String?>()
    private fun photo(uri: String?): String? {
        if (uri.isNullOrBlank()) return null
        return photos.getOrPut(uri) {
            try {
                a.contentResolver.openInputStream(Uri.parse(uri))?.use { s ->
                    val b = s.readBytes()
                    if (b.size > 60_000) null else "data:image/jpeg;base64," + android.util.Base64.encodeToString(b, android.util.Base64.NO_WRAP)
                }
            } catch (_: Exception) { null }
        }
    }

    @JavascriptInterface fun journal(): String {
        val l = JSONArray()
        if (!ok(Manifest.permission.READ_CALL_LOG)) return l.toString()
        a.contentResolver.query(CallLog.Calls.CONTENT_URI,
            arrayOf(CallLog.Calls._ID, CallLog.Calls.NUMBER, CallLog.Calls.TYPE, CallLog.Calls.DATE, CallLog.Calls.DURATION, CallLog.Calls.PHONE_ACCOUNT_COMPONENT_NAME),
            null, null, CallLog.Calls.DATE + " DESC")?.use { c ->
            var n = 0
            while (c.moveToNext() && n++ < 5000) {
                val sens = when (c.getInt(2)) {
                    CallLog.Calls.OUTGOING_TYPE -> "sortant"
                    CallLog.Calls.MISSED_TYPE, CallLog.Calls.REJECTED_TYPE -> "manqué"
                    CallLog.Calls.BLOCKED_TYPE -> "bloqué"
                    else -> "entrant"
                }
                l.put(JSONObject().put("id", c.getLong(0)).put("num", c.getString(1) ?: "").put("sens", sens)
                    .put("date", c.getLong(3)).put("duree", c.getInt(4)).put("compte", c.getString(5) ?: ""))
            }
        }
        return l.toString()
    }

    @JavascriptInterface fun supprimerAppel(id: String): String {
        if (!ok(Manifest.permission.WRITE_CALL_LOG)) { ui(Unit) { a.demanderAutorisations() }; return "Autorisez la modification du journal d'appels, puis recommencez" }
        return try {
            val n = a.contentResolver.delete(CallLog.Calls.CONTENT_URI, CallLog.Calls._ID + "=?", arrayOf(id))
            if (n > 0) "ok" else "Appel introuvable dans le journal"
        } catch (e: Exception) { "Suppression impossible : ${e.message}" }
    }
    @JavascriptInterface fun nouveauContact(num: String) = ui(Unit) {
        a.startActivity(Intent(Intent.ACTION_INSERT, ContactsContract.Contacts.CONTENT_URI)
            .putExtra(ContactsContract.Intents.Insert.PHONE, num))
    }
    /** Ouvre la fiche du contact dans l'application Contacts du téléphone. */
    @JavascriptInterface fun voirContact(id: String): String = ui("non") {
        // une seule fiche ouverte à la fois : la fiche précédente de l'application Contacts est refermée
        a.startActivity(Intent(Intent.ACTION_VIEW, ContentUris.withAppendedId(ContactsContract.Contacts.CONTENT_URI, id.toLong()))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        "ok"
    }

    // ---------- Journal des incidents ----------
    @JavascriptInterface fun incidents(): String = Plantages.lire(a)
    @JavascriptInterface fun effacerIncidents() = Plantages.effacer(a)
    @JavascriptInterface fun noterErreur(texte: String) = Plantages.noter(a, "Erreur de l'interface : " + texte.take(1500))

    // ---------- Sonnerie et animation propres à un contact ----------
    /** Ouvre le sélecteur de sonneries d'Android pour ce contact (réponse : évènement « sonnerieContact »). */
    @JavascriptInterface fun choisirSonnerie(id: String) = ui(Unit) { a.choisirSonnerie(id) }
    /** Titre de la sonnerie propre au contact ("" = sonnerie par défaut du téléphone, "silence" = muet). */
    @JavascriptInterface fun sonnerieContact(id: String): String = try {
        a.contentResolver.query(ContentUris.withAppendedId(ContactsContract.Contacts.CONTENT_URI, id.toLong()),
            arrayOf(ContactsContract.Contacts.CUSTOM_RINGTONE), null, null, null)?.use { c ->
            if (!c.moveToFirst()) "" else {
                val u = c.getString(0)
                when {
                    u == null -> ""
                    u.isEmpty() -> "silence"
                    else -> android.media.RingtoneManager.getRingtone(a, Uri.parse(u))?.getTitle(a) ?: "personnalisée"
                }
            }
        } ?: ""
    } catch (e: Exception) { "" }
    @JavascriptInterface fun retirerSonnerie(id: String): String = try { a.ecrireSonnerie(id, null); "ok" } catch (e: Exception) { e.message ?: "erreur" }
    /** Choisit une vidéo ou une image, copiée dans l'application (réponse : évènement « animation »). */
    @JavascriptInterface fun choisirAnimation(cle: String) = ui(Unit) { a.choisirAnimation(cle) }
    @JavascriptInterface fun supprimerAnimation(cle: String) {
        java.io.File(a.filesDir, "animations").listFiles()?.filter { it.name.startsWith(MainActivity.nomAnim(cle) + "_") }?.forEach { it.delete() }
    }
    /** Coupe la sonnerie du téléphone (le son de l'animation la remplace). */
    @JavascriptInterface fun couperSonnerie() { Telephonie.ignorerSecond() }
    @JavascriptInterface fun modifierContact(id: String) = ui(Unit) {
        a.startActivity(Intent(Intent.ACTION_EDIT, ContentUris.withAppendedId(ContactsContract.Contacts.CONTENT_URI, id.toLong())))
    }

    // ---------- Appels ----------
    @JavascriptInterface fun appeler(num: String): String = ui("Appel impossible") {
        if (!ok(Manifest.permission.CALL_PHONE)) { a.demanderAutorisations(); return@ui "Autorisez d'abord l'application à passer des appels" }
        a.getSystemService(TelecomManager::class.java).placeCall(Uri.fromParts("tel", num.trim(), null), Bundle())
        "ok"
    }
    /** Cartes SIM actives : identifiant, emplacement, nom de l'opérateur, code réseau (MCC+MNC). */
    @JavascriptInterface fun sims(): String = try {
        val l = JSONArray()
        if (ok(Manifest.permission.READ_PHONE_STATE)) {
            val sm = a.getSystemService(android.telephony.SubscriptionManager::class.java)
            sm.activeSubscriptionInfoList?.forEach { s ->
                // numéro de la SIM, s'il y est enregistré (beaucoup de SIM ne le contiennent pas)
                var numero = ""
                if (ok(Manifest.permission.READ_PHONE_NUMBERS)) try {
                    numero = if (android.os.Build.VERSION.SDK_INT >= 33) sm.getPhoneNumber(s.subscriptionId) else (@Suppress("DEPRECATION") s.number ?: "")
                } catch (_: Exception) { }
                l.put(JSONObject().put("id", s.subscriptionId).put("slot", s.simSlotIndex)
                    .put("nom", s.carrierName?.toString() ?: "").put("reseau", (s.mccString ?: "") + (s.mncString ?: ""))
                    .put("numero", numero).put("permNumero", ok(Manifest.permission.READ_PHONE_NUMBERS)))
            }
        }
        l.toString()
    } catch (e: Exception) { "[]" }

    @JavascriptInterface fun demanderNumeros() = ui(Unit) { a.demander(Manifest.permission.READ_PHONE_NUMBERS) }

    /** Appel (ou code USSD) passé avec une carte SIM précise ; subId < 0 = SIM par défaut. */
    @JavascriptInterface fun appelerSim(num: String, subId: Int): String = ui("Appel impossible") {
        if (!ok(Manifest.permission.CALL_PHONE)) { a.demanderAutorisations(); return@ui "Autorisez d'abord l'application à passer des appels" }
        val tm = a.getSystemService(TelecomManager::class.java)
        val extras = Bundle()
        if (subId >= 0) try {
            val tel = a.getSystemService(android.telephony.TelephonyManager::class.java)
            tm.callCapablePhoneAccounts.firstOrNull { h -> try { tel.getSubscriptionId(h) == subId } catch (_: Exception) { false } }
                ?.let { extras.putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, it) }
        } catch (_: Exception) { }
        tm.placeCall(Uri.fromParts("tel", num.trim(), null), extras)
        "ok"
    }

    @JavascriptInterface fun repondre() = ui(Unit) { Telephonie.repondre() }
    @JavascriptInterface fun refuser() = ui(Unit) { Telephonie.refuser() }
    @JavascriptInterface fun repondreSecond(mode: String) = ui(Unit) { Telephonie.repondreSecond(mode) }
    @JavascriptInterface fun refuserSecond() = ui(Unit) { Telephonie.refuserSecond() }
    @JavascriptInterface fun ignorerSecond() = ui(Unit) { Telephonie.ignorerSecond() }
    @JavascriptInterface fun basculer() = ui(Unit) { Telephonie.basculer() }
    @JavascriptInterface fun raccrocher() = ui(Unit) { Telephonie.raccrocher() }
    @JavascriptInterface fun muet(oui: Boolean) = ui(Unit) { Telephonie.muet(oui) }
    @JavascriptInterface fun hautParleur(oui: Boolean) = ui(Unit) { Telephonie.hautParleur(oui) }
    @JavascriptInterface fun attente(oui: Boolean) = ui(Unit) { Telephonie.attente(oui) }
    @JavascriptInterface fun dtmf(t: String) = ui(Unit) { t.firstOrNull()?.let { Telephonie.dtmf(it) } }
    @JavascriptInterface fun enregistrer(oui: Boolean): String = ui("Erreur") {
        if (!ok(Manifest.permission.RECORD_AUDIO)) return@ui "Autorisez d'abord le micro (Outils › Configuration)"
        if (oui) Enregistreur.demarrer() else Enregistreur.pause()
    }

    // ---------- Enregistrements ----------
    @JavascriptInterface fun conserver(temp: String, base: String): String = Coffre.conserver(a, temp, base)
    @JavascriptInterface fun supprimerTemp(temp: String) = Coffre.supprimerTemp(a, temp)
    @JavascriptInterface fun supprimerFichier(nom: String) = Coffre.supprimer(nom)
    @JavascriptInterface fun exporterAudio(nom: String): String = Coffre.exporterAudio(a, nom)
    @JavascriptInterface fun lire(nom: String): String = ui("Lecture impossible") {
        arreterLecteur()
        val f = Coffre.pourLecture(a, nom)
        lecteur = MediaPlayer().apply { setDataSource(f.absolutePath); prepare(); start() }
        "ok"
    }
    @JavascriptInterface fun duree(): Int = ui(0) { lecteur?.duration ?: 0 }
    @JavascriptInterface fun position(): Int = ui(0) { lecteur?.currentPosition ?: 0 }
    @JavascriptInterface fun enLecture(): Boolean = ui(false) { lecteur?.isPlaying == true }
    @JavascriptInterface fun pause() = ui(Unit) { lecteur?.let { if (it.isPlaying) it.pause() } }
    @JavascriptInterface fun reprendre() = ui(Unit) { lecteur?.start() }
    @JavascriptInterface fun allerA(ms: Int) = ui(Unit) { lecteur?.seekTo(ms.toLong(), MediaPlayer.SEEK_CLOSEST) }
    @JavascriptInterface fun verifierMaj() = Maj.verifier(a)
    @JavascriptInterface fun installerMaj() = ui(Unit) { Maj.installer(a) }
    @JavascriptInterface fun annulerMaj() { Maj.annule = true }
    @JavascriptInterface fun partager(nom: String) = partagerAvecTexte(nom, "")
    @JavascriptInterface fun partagerAvecTexte(nom: String, texte: String) = ui(Unit) {
        val f = java.io.File(Coffre.dossier(), nom)
        if (!f.exists()) { android.widget.Toast.makeText(a, "Fichier introuvable", android.widget.Toast.LENGTH_LONG).show(); return@ui }
        if (nom.endsWith(".tca")) { android.widget.Toast.makeText(a, Coffre.exporterAudio(a, nom), android.widget.Toast.LENGTH_LONG).show(); return@ui }
        android.media.MediaScannerConnection.scanFile(a, arrayOf(f.absolutePath), arrayOf("audio/mp4")) { _, uri ->
            main.post {
                if (uri == null) { android.widget.Toast.makeText(a, "Partage impossible pour le moment", android.widget.Toast.LENGTH_LONG).show(); return@post }
                val envoi = Intent(Intent.ACTION_SEND).setType("audio/mp4").putExtra(Intent.EXTRA_STREAM, uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (texte.isNotBlank()) envoi.putExtra(Intent.EXTRA_TEXT, texte).putExtra(Intent.EXTRA_SUBJECT, "Enregistrement d'appel – TASSO' caller")
                a.startActivity(Intent.createChooser(envoi, "Partager l'enregistrement"))
            }
        }
    }
    @JavascriptInterface fun stopLecture() = ui(Unit) { arreterLecteur() }
    private fun arreterLecteur() {
        try { lecteur?.stop() } catch (_: Exception) { }
        lecteur?.release(); lecteur = null
        java.io.File(a.cacheDir, "lecture.m4a").delete()
    }

    // ---------- Divers ----------
    @JavascriptInterface fun enregistrerFichier(nom: String, contenu: String): String = Coffre.ecrireTexte(nom, contenu)
    @JavascriptInterface fun partagerTexte(texte: String, titre: String) = ui(Unit) {
        val i = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, texte)
        if (titre.isNotBlank()) i.putExtra(Intent.EXTRA_SUBJECT, titre)
        a.startActivity(Intent.createChooser(i, "Partager le numéro"))
    }
    // ---------- Assistant vocal ----------
    private var tts: android.speech.tts.TextToSpeech? = null
    private var ttsPret = false
    private var enAttenteVoix: String? = null
    @JavascriptInterface fun ecouter() = ui(Unit) { a.ecouter() }
    @JavascriptInterface fun parler(t: String) = ui(Unit) {
        val propre = t.replace(Regex("[^\\p{L}\\p{N}\\s.,:;!?'’()+-]"), "")
        val m = tts
        if (m == null) {
            enAttenteVoix = propre
            tts = android.speech.tts.TextToSpeech(a) { st ->
                if (st == android.speech.tts.TextToSpeech.SUCCESS) {
                    tts?.language = java.util.Locale.FRANCE; ttsPret = true
                    // Prévenir l'interface quand la voix a fini (pour réécouter après une question)
                    tts?.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
                        override fun onStart(id: String?) { }
                        override fun onDone(id: String?) { Telephonie.emettre(JSONObject().put("type", "voixFinie")) }
                        @Deprecated("ancienne signature") override fun onError(id: String?) { Telephonie.emettre(JSONObject().put("type", "voixFinie")) }
                    })
                    enAttenteVoix?.let { tts?.speak(it, android.speech.tts.TextToSpeech.QUEUE_FLUSH, null, "tasso") }
                    enAttenteVoix = null
                }
            }
        } else if (ttsPret) m.speak(propre, android.speech.tts.TextToSpeech.QUEUE_FLUSH, null, "tasso")
        else enAttenteVoix = propre
    }
    @JavascriptInterface fun arreterVoix() = ui(Unit) { tts?.stop() }
    @JavascriptInterface fun voixAnnonce(): String = Annonceur.voix(a)
    @JavascriptInterface fun essaiAnnonce(texte: String) = ui(Unit) { Annonceur.dire(a, texte, true) }

    // ---------- Messages ----------
    @JavascriptInterface fun whatsappInstalle(): Boolean = Messages.whatsappInstalle(a)
    @JavascriptInterface fun whatsappTexte(num: String, texte: String) = ui(Unit) { a.startActivity(Messages.intentWhatsApp(a, num, texte)) }
    @JavascriptInterface fun smsGroupe(nums: String, texte: String) = ui(Unit) {
        a.startActivity(Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + nums.split(",").joinToString(";") { Uri.encode(it.trim()) })).putExtra("sms_body", texte))
    }
    @JavascriptInterface fun autoriserEnvoiSms() = ui(Unit) { a.demander(Manifest.permission.SEND_SMS) }
    @JavascriptInterface fun peutEnvoyerSms(): Boolean = ok(Manifest.permission.SEND_SMS)
    @JavascriptInterface fun autoriserLectureSms() = ui(Unit) { a.demander(Manifest.permission.READ_SMS) }
    @JavascriptInterface fun peutLireSms(): Boolean = ok(Manifest.permission.READ_SMS)
    /** SMS échangés avec un numéro (100 derniers). */
    @JavascriptInterface fun smsAvec(num: String): String {
        val l = JSONArray()
        if (!ok(Manifest.permission.READ_SMS)) return l.toString()
        val cle = num.filter { it.isDigit() }.takeLast(9)
        if (cle.length < 6) return l.toString()
        try {
            a.contentResolver.query(Uri.parse("content://sms"), arrayOf("address", "date", "type", "body"),
                "address LIKE ?", arrayOf("%" + cle.takeLast(8)), "date DESC")?.use { c ->
                var n = 0
                while (c.moveToNext() && n < 100) {
                    val ad = (c.getString(0) ?: "").filter { it.isDigit() }
                    if (!ad.endsWith(cle) && !cle.endsWith(ad.takeLast(9))) continue
                    n++
                    l.put(JSONObject().put("date", c.getLong(1)).put("envoye", c.getInt(2) == 2).put("texte", c.getString(3) ?: ""))
                }
            }
        } catch (_: Exception) { }
        return l.toString()
    }
    // ---------- Rappels et agenda ----------
    @JavascriptInterface fun programmerRappel(id: Int, num: String, nom: String, quand: Double, note: String): String = try {
        Messages.programmer(a, id, num, nom, quand.toLong(), note); "ok" } catch (e: Exception) { "Rappel impossible : ${e.message}" }
    @JavascriptInterface fun annulerRappel(id: Int) { try { Messages.annuler(a, id) } catch (_: Exception) { } }
    @JavascriptInterface fun agenda(titre: String, description: String, debut: Double, fin: Double, lieu: String) = ui(Unit) {
        a.startActivity(Intent(Intent.ACTION_INSERT).setData(android.provider.CalendarContract.Events.CONTENT_URI)
            .putExtra(android.provider.CalendarContract.Events.TITLE, titre)
            .putExtra(android.provider.CalendarContract.Events.DESCRIPTION, description)
            .putExtra(android.provider.CalendarContract.Events.EVENT_LOCATION, lieu)
            .putExtra(android.provider.CalendarContract.EXTRA_EVENT_BEGIN_TIME, debut.toLong())
            .putExtra(android.provider.CalendarContract.EXTRA_EVENT_END_TIME, fin.toLong()))
    }

    // ---------- Contacts du téléphone : stockage et doublons ----------
    @JavascriptInterface fun fichesContacts(): String = if (!ok(Manifest.permission.READ_CONTACTS)) "[]" else try { Stockage.lister(a) } catch (e: Exception) { "[]" }
    @JavascriptInterface fun peutModifierContacts(): Boolean = ok(Manifest.permission.WRITE_CONTACTS)
    @JavascriptInterface fun autoriserModifierContacts() = ui(Unit) { a.demander(Manifest.permission.WRITE_CONTACTS) }
    @JavascriptInterface fun supprimerFiches(ids: String, fiches: String): String =
        if (!ok(Manifest.permission.WRITE_CONTACTS)) "Autorisez d'abord la modification des contacts" else Stockage.supprimer(a, ids, fiches)
    @JavascriptInterface fun restaurerFiche(fiche: String): String =
        if (!ok(Manifest.permission.WRITE_CONTACTS)) "Autorisez d'abord la modification des contacts" else Stockage.restaurer(a, fiche)
    @JavascriptInterface fun comptesContacts(): String = try { Stockage.comptes(a) } catch (_: Exception) { "[]" }
    @JavascriptInterface fun detailFiche(id: String): String = try { Stockage.fiche(a, id.toLong()) } catch (_: Exception) { "{}" }
    @JavascriptInterface fun creerContact(json: String): String =
        if (!ok(Manifest.permission.WRITE_CONTACTS)) "Autorisez d'abord la modification des contacts" else Stockage.creer(a, json)
    @JavascriptInterface fun modifierFiche(json: String): String =
        if (!ok(Manifest.permission.WRITE_CONTACTS)) "Autorisez d'abord la modification des contacts" else Stockage.modifier(a, json)
    @JavascriptInterface fun sauvegardesContacts(): String = try { Stockage.sauvegardes() } catch (_: Exception) { "[]" }

    @JavascriptInterface fun copier(t: String) = ui(Unit) {
        a.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("TASSO caller", t))
    }
    @JavascriptInterface fun sms(num: String, texte: String) = ui(Unit) {
        a.startActivity(Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(num))).putExtra("sms_body", texte))
    }
    @JavascriptInterface fun ouvrirLien(u: String) = ui(Unit) {
        if (u.startsWith("https://")) a.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u)))
    }
    @JavascriptInterface fun imprimer(html: String) = ui(Unit) { a.imprimer(html) }
    @JavascriptInterface fun quitter() = ui(Unit) { a.finishAndRemoveTask() }
    @JavascriptInterface fun hacher(t: String): String =
        MessageDigest.getInstance("SHA-256").digest(t.toByteArray()).joinToString("") { "%02x".format(it) }
}
