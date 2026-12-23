package io.nekohasekai.sfa.secure

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.sp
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

// A static illustration avoids a perpetual animation while the VPN is idle.
@Composable
private fun Passage(active: Boolean) {
    Canvas(Modifier.fillMaxWidth().height(132.dp)) {
        val w = size.width
        val h = size.height
        val x = w / 2f
        val accent = if (active) Color(0xFF52E7D1) else Color(0xFF9CAFFF)
        val ink = Color(0xFF0D1C39)
        drawRect(Brush.radialGradient(listOf(accent, Color(0xFF224982), ink), Offset(x,h*.8f), h*1.65f))
        // Distant stars and a crescent.
        repeat(27) { i ->
            drawCircle(Color.White.copy(alpha=.65f), h * (if (i % 5 == 0) .007f else .004f),
                Offset(w * ((i * 73 + 5) % 101) / 101f, h * ((i * i + 13) % 47) / 100f))
        }
        drawCircle(Color(0xFFFFDEA5),h*.074f,Offset(w*.76f,h*.31f))
        drawCircle(Color(0xFF224377),h*.07f,Offset(w*.78f,h*.28f))
        fun ridge(points: List<Float>, color: Color) {
            val path = Path().apply {
                moveTo(0f,h)
                points.forEachIndexed { index, y -> lineTo(index*w/points.lastIndex, y*h) }
                lineTo(w,h);close()
            }
            drawPath(path,color)
        }
        ridge(listOf(.48f,.57f,.36f,.59f,.46f,.68f,.65f,.51f,.63f,.41f,.59f,.50f), Color(0xFF2F5991))
        ridge(listOf(.66f,.50f,.68f,.56f,.71f,.64f,.74f,.60f,.49f,.65f,.53f), Color(0xFF183463))
        ridge(listOf(.64f,.76f,.70f,.81f,.74f,.73f,.79f,.66f,.75f,.63f), ink)
        // Portal and illuminated ribs.
        fun arch(r: Float, color: Color, width: Float) {
            val y=h*.64f
            val path=Path().apply {
                moveTo(x-r,h*.84f); lineTo(x-r,y)
                cubicTo(x-r,y-r*1.334f,x+r,y-r*1.334f,x+r,y)
                lineTo(x+r,h*.84f)
            }
            drawPath(path,color,style=Stroke(width))
        }
        drawCircle(ink,h*.415f,Offset(x,h*.64f))
        drawRect(ink,Offset(x-h*.415f,h*.64f),Size(h*.83f,h*.36f))
        arch(h*.43f, Color(0xFFC6DCFF), h*.047f)
        arch(h*.34f, accent, h*.035f)
        arch(h*.25f, accent.copy(alpha=.48f), h*.026f)
        arch(h*.17f, accent.copy(alpha=.28f), h*.02f)
        drawCircle(Brush.radialGradient(listOf(accent,accent.copy(alpha=0f)),Offset(x,h*.76f), h*.24f),h*.24f,Offset(x,h*.76f))
        val road=Path().apply {
            moveTo(x-h*.045f,h*.76f); lineTo(x+h*.045f,h*.76f)
            lineTo(x+h*.73f,h); lineTo(x-h*.73f,h);close()
        }
        drawPath(road,Color(0xFF233F6C))
        for (dir in listOf(-1f,1f)) {
            drawLine(accent,Offset(x+dir*h*.048f,h*.76f),Offset(x+dir*h*.74f,h),h*.014f)
        }
        drawLine(Color.White,Offset(x,h*.78f),Offset(x,h*.807f),h*.011f)
        drawLine(Color.White,Offset(x,h*.835f),Offset(x,h*.91f),h*.02f)
        drawRect(Brush.verticalGradient(listOf(ink.copy(alpha=0f),ink),startY=h*.86f,endY=h))
    }
}

@Composable
internal fun ConnectionControl(
    action: HomeAction, title: String, detail: String, active: Boolean, onClick: () -> Unit
) {
    val ink = Color(0xFF0D1C39)
    val light = if (active) Color(0xFF62E9D1) else Color(0xFFCDDAFF)
    Surface(Modifier.fillMaxWidth(), shape=RoundedCornerShape(30.dp), color=ink, contentColor=Color.White) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Passage(active)
            Column(Modifier.fillMaxWidth().padding(start=22.dp,end=22.dp,bottom=20.dp),
                horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(5.dp)) {
                Text(title, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style=MaterialTheme.typography.headlineSmall, fontWeight=FontWeight.Bold,
                    letterSpacing=(-.5).sp,textAlign=TextAlign.Center)
                if (detail.isNotBlank()) Text(detail, textAlign=TextAlign.Center,
                    style=MaterialTheme.typography.bodyMedium,color=Color(0xFFBFCEEA))
                Spacer(Modifier.height(6.dp))
                Button(onClick=onClick, enabled=action!=HomeAction.WAIT,
                    modifier=Modifier.fillMaxWidth().heightIn(min=52.dp),
                    shape=RoundedCornerShape(18.dp), colors=ButtonDefaults.buttonColors(
                        containerColor=light,contentColor=ink,disabledContainerColor=Color(0xFF243A60),
                        disabledContentColor=Color.White)) {
                    if (action == HomeAction.WAIT) CircularProgressIndicator(Modifier.size(20.dp),color=Color.White,strokeWidth=2.dp)
                    else Icon(when (action) {
                        HomeAction.ADD -> Icons.Default.Add
                        HomeAction.CHOOSE -> Icons.Default.FolderOpen
                        else -> Icons.Default.PowerSettingsNew
                    },null, Modifier.size(22.dp))
                    Spacer(Modifier.width(10.dp))
                    Text(action.label,style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Bold)
                }
            }
        }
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
        Box(Modifier.size(40.dp).background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(14.dp)),
            contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier=Modifier.size(21.dp))
        }
        Column(Modifier.weight(1f)) {
            if (subtitle.isBlank()) Text(title, style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Medium)
            else Text(title,style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
            if (subtitle.isNotBlank()) Text(subtitle, style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun TrafficRates(download: String, upload: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        for ((label, rate) in listOf("↓ Download" to download, "↑ Upload" to upload)) {
            Column(Modifier.weight(1f).background(MaterialTheme.colorScheme.surfaceContainerLow, RoundedCornerShape(20.dp)).padding(14.dp)) {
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
