package io.nekohasekai.sfa.secure

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.AltRoute
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.nekohasekai.sfa.bg.BoxService
import io.nekohasekai.sfa.compose.theme.Theme

// All manual stop controls enter this private activity. System revocation and
// internal profile reloads must never wait for user input.
class DisconnectActivity : ComponentActivity() {
    companion object {
        fun intent(context: Context) = Intent(context, DisconnectActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        fun pending(context: Context): PendingIntent = PendingIntent.getActivity(
            context, 72, intent(context), PendingIntent.FLAG_IMMUTABLE
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val session = BoxService.stopOptions()
        if (session == null) { finish(); return }
        setContent {
            Theme(dynamicColor = false) {
                var confirmFull by remember { mutableStateOf(false) }
                fun stop(keep: Boolean) {
                    if (isFinishing) return
                    if (!session.submit(keep)) android.widget.Toast.makeText(this@DisconnectActivity,
                        "Connection changed. Review it and try again.", android.widget.Toast.LENGTH_LONG).show()
                    finish()
                }
                AlertDialog(
                    onDismissRequest = { finish() },
                    title = { Text(if (confirmFull) "Release protection?" else "Disconnect VPN?") },
                    text = {
                        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            if (confirmFull) {
                                Text("All apps, including guarded apps, may use your real IP. Android Always-on or lockdown can restart the VPN or block traffic.")
                            } else {
                                val routes = session.routes
                                if (routes != null) {
                                    OutlinedCard(onClick = { stop(true) }, modifier = Modifier.fillMaxWidth()) {
                                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Icon(Icons.AutoMirrored.Filled.AltRoute, null, tint = MaterialTheme.colorScheme.primary)
                                            Text(if (routes.hasDirect) "Keep direct apps online" else "Block all traffic",
                                                fontWeight = FontWeight.Bold)
                                            Text(routes.description, style = MaterialTheme.typography.bodyMedium)
                                            if (session.lockdown) Text("Android lockdown may block direct apps.",
                                                color = MaterialTheme.colorScheme.error)
                                        }
                                    }
                                }
                                OutlinedCard(onClick = { confirmFull = true }, modifier = Modifier.fillMaxWidth()) {
                                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Icon(Icons.Default.PowerSettingsNew, null, tint = MaterialTheme.colorScheme.error)
                                        Text("Stop completely", fontWeight = FontWeight.Bold)
                                        Text("Close the tunnel and release local protection.", style = MaterialTheme.typography.bodyMedium)
                                    }
                                }
                            }
                        }
                    },
                    confirmButton = {
                        if (confirmFull) TextButton(onClick = { stop(false) }) {
                            Text("Stop completely", color = MaterialTheme.colorScheme.error)
                        }
                    },
                    dismissButton = { TextButton(onClick = { finish() }) { Text("Stay connected") } }
                )
            }
        }
    }
}
