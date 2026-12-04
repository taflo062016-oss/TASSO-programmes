package cm.tasso.installateur

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.widget.Toast

/** Reçoit la réponse d'Android après une installation. */
class ResultatInstallation : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val statut = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        when (statut) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirmation = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                if (confirmation != null) {
                    confirmation.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(confirmation)
                }
            }
            PackageInstaller.STATUS_SUCCESS ->
                Toast.makeText(context, "✅ Installation réussie.", Toast.LENGTH_LONG).show()
            PackageInstaller.STATUS_FAILURE_ABORTED ->
                Toast.makeText(context, "Installation annulée.", Toast.LENGTH_LONG).show()
            PackageInstaller.STATUS_FAILURE_CONFLICT ->
                Toast.makeText(context, "❌ Échec : une version de cette application est déjà installée avec une autre signature. Désinstallez-la d'abord.", Toast.LENGTH_LONG).show()
            PackageInstaller.STATUS_FAILURE_BLOCKED ->
                Toast.makeText(context, "❌ Installation bloquée (Play Protect ?). Désactivez Play Protect quelques minutes et recommencez.", Toast.LENGTH_LONG).show()
            else -> {
                val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "erreur inconnue"
                Toast.makeText(context, "❌ Échec de l'installation : $msg", Toast.LENGTH_LONG).show()
            }
        }
    }
}
