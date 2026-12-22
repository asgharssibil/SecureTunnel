package io.nekohasekai.sfa.secure

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun ConnectionControl(
    action: HomeAction, title: String, detail: String, active: Boolean, onClick: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val fill by animateColorAsState(
        if (active) colors.primary else colors.primaryContainer, label = "Connection state"
    )
    val ink = if (active) colors.onPrimary else colors.onPrimaryContainer
    Column(
        Modifier.fillMaxWidth().padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(title, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center)
        Box(Modifier.size(150.dp).background(fill.copy(alpha = .14f), CircleShape),
            contentAlignment = Alignment.Center) {
            Surface(onClick = onClick, enabled = action != HomeAction.WAIT,
                modifier = Modifier.size(124.dp), shape = CircleShape, color = fill, contentColor = ink) {
                Box(contentAlignment = Alignment.Center) {
                    if (action == HomeAction.WAIT) CircularProgressIndicator(color = ink)
                    else Icon(when (action) {
                        HomeAction.ADD -> Icons.Default.Add
                        HomeAction.CHOOSE -> Icons.Default.FolderOpen
                        else -> Icons.Default.PowerSettingsNew
                    }, action.label, Modifier.size(54.dp))
                }
            }
        }
        if (action != HomeAction.WAIT) {
            Text(action.label, style = MaterialTheme.typography.titleMedium, color = colors.primary)
        }
        if (detail.isNotBlank()) Text(detail, textAlign = TextAlign.Center,
            style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
    }
}

@Composable
internal fun HomeRow(
    icon: ImageVector, title: String, subtitle: String = "", enabled: Boolean = true,
    onClick: () -> Unit
) {
    Row(Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick)
        .heightIn(min = 60.dp).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            if (subtitle.isNotBlank()) Text(subtitle, style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun TrafficRates(download: String, upload: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
        for ((label, rate) in listOf("↓ Download" to download, "↑ Upload" to upload)) {
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(label, style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(rate, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
internal fun ActionNotice(message: String, dismiss: () -> Unit) {
    if (message.isBlank()) return
    Snackbar(modifier = Modifier.padding(8.dp).semantics { liveRegion = LiveRegionMode.Polite },
        action = { TextButton(onClick = dismiss) {
            Text("OK", color = MaterialTheme.colorScheme.inversePrimary)
        } }) { Text(message) }
}
