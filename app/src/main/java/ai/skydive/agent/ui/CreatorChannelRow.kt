package ai.skydive.agent.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import ai.skydive.agent.R

@Composable
internal fun CreatorChannelRow(youtube: Boolean, original: Boolean, open: () -> Unit) {
    // Creator social links removed by owner request.
    return
    val platform = if (youtube) "YouTube" else "WhatsApp"
    val title = if (!original) "$platform channel" else if (youtube) "Balaram Reddy" else "Jarvis AI"
    val action = if (youtube) "Subscribe" else "Follow"
    val dark = MaterialTheme.colorScheme.surface.luminance() < .45f
    val ink = if (dark) Color.White else Color(0xFF101010)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val stacked = maxWidth < 268.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
        val cta: @Composable () -> Unit = {
            Button(onClick = open, shape = CircleShape,
                modifier = if (stacked) Modifier.fillMaxWidth() else Modifier,
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (youtube) ink else if (dark) Color(0xFF80E4AC) else Color(0xFF006C43),
                    contentColor = if (dark) Color.Black else Color.White
                )) {
                Text(action, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(),verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(Modifier.weight(1f).clip(MaterialTheme.shapes.medium).clickable(
                    onClickLabel = "Open $platform channel", onClick = open
                ).padding(vertical = 4.dp),verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (original) Image(painterResource(if (youtube) R.drawable.creator_youtube else R.drawable.creator_whatsapp),
                        contentDescription = null, modifier = Modifier.size(48.dp).clip(CircleShape), contentScale = ContentScale.Crop)
                    Column {
                        Text(title,style = MaterialTheme.typography.titleMedium,fontWeight = FontWeight.SemiBold)
                        if (original) Text(platform,style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (!stacked) cta()
            }
            if (stacked) cta()
        }
    }
}
