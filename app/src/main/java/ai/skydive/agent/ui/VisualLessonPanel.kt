package ai.skydive.agent.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.skydive.agent.education.LessonKind
import ai.skydive.agent.education.VisualLesson
import ai.skydive.agent.education.VisualLessonCard
import ai.skydive.agent.education.VisualLessonState
import android.graphics.BitmapFactory
import android.util.Base64
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Interactive 60-120fps Visual Education & Flashcard Panel.
 * Renders cleanly in Live Voice Call, Chat, and all 3 build flavors with zero overlay permission.
 */
@Composable
fun VisualLessonPanel(
    lesson: VisualLesson,
    darkMode: Boolean,
    modifier: Modifier = Modifier,
    onSpeakCard: ((String) -> Unit)? = null,
    onRequestFlowMedia: ((VisualLesson, VisualLessonCard) -> Unit)? = null,
    onClose: () -> Unit = { VisualLessonState.dismiss() }
) {
    var autoPlay by remember(lesson.id) { mutableStateOf(false) }

    LaunchedEffect(autoPlay, lesson.id, lesson.activeIndex) {
        if (!autoPlay) return@LaunchedEffect
        val waitMs = if (lesson.kind == LessonKind.NUMBER_GRID) 1100L else 2300L
        delay(waitMs)
        if (lesson.activeIndex < lesson.cards.lastIndex) {
            val updated = VisualLessonState.step(1)
            if (updated != null) onSpeakCard?.invoke(updated.spokenLineFor())
        } else {
            autoPlay = false
        }
    }

    val surfaceBg = if (darkMode) Color(0xE80D1624) else Color(0xF6F8FAFC)
    val inkPrimary = if (darkMode) Color(0xFFF1F5F9) else Color(0xFF0F172A)
    val inkSecondary = if (darkMode) Color(0xFF94A3B8) else Color(0xFF475569)
    val activeCard = lesson.activeCard ?: return
    val accent by animateColorAsState(
        targetValue = Color(activeCard.accentHex),
        animationSpec = tween(260),
        label = "lesson_accent"
    )

    Surface(
        shape = RoundedCornerShape(26.dp),
        color = surfaceBg,
        border = BorderStroke(1.dp, accent.copy(alpha = if (darkMode) 0.42f else 0.32f)),
        shadowElevation = 10.dp,
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = lesson.title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = inkPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${lesson.activeIndex + 1} / ${lesson.cards.size} · ${lesson.subtitle}",
                        style = MaterialTheme.typography.labelSmall,
                        color = inkSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (onRequestFlowMedia != null) {
                        IconButton(
                            onClick = { onRequestFlowMedia(lesson, activeCard) },
                            modifier = Modifier.size(34.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.AutoAwesome,
                                contentDescription = "Generate transparent visual via Google Flow",
                                tint = if (activeCard.mediaPending) inkSecondary else accent
                            )
                        }
                    }
                    if (onSpeakCard != null) {
                        IconButton(
                            onClick = { onSpeakCard(lesson.spokenLineFor()) },
                            modifier = Modifier.size(36.dp)
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.VolumeUp,
                                contentDescription = "Read aloud",
                                tint = accent
                            )
                        }
                    }
                    IconButton(
                        onClick = { autoPlay = !autoPlay },
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(accent.copy(alpha = 0.16f))
                    ) {
                        Icon(
                            imageVector = if (autoPlay) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = if (autoPlay) "Pause slideshow" else "Auto-play lesson",
                            tint = accent
                        )
                    }
                    Spacer(Modifier.width(4.dp))
                    IconButton(onClick = onClose, modifier = Modifier.size(34.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Close visual lesson",
                            tint = inkSecondary
                        )
                    }
                }
            }

            // Content body by lesson type
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                when (lesson.kind) {
                    LessonKind.FLASHCARDS -> FlashcardBody(
                        lesson = lesson,
                        activeCard = activeCard,
                        accent = accent,
                        darkMode = darkMode,
                        inkPrimary = inkPrimary,
                        inkSecondary = inkSecondary,
                        onSelect = { idx ->
                            val updated = VisualLessonState.setIndex(idx)
                            if (updated != null) onSpeakCard?.invoke(updated.spokenLineFor())
                        }
                    )
                    LessonKind.NUMBER_GRID -> NumberGridBody(
                        lesson = lesson,
                        activeCard = activeCard,
                        accent = accent,
                        darkMode = darkMode,
                        inkPrimary = inkPrimary,
                        inkSecondary = inkSecondary,
                        onSelect = { idx ->
                            val updated = VisualLessonState.setIndex(idx)
                            if (updated != null) onSpeakCard?.invoke(updated.spokenLineFor())
                        }
                    )
                    LessonKind.TABLE -> TableBody(
                        lesson = lesson,
                        accent = accent,
                        darkMode = darkMode,
                        inkPrimary = inkPrimary,
                        inkSecondary = inkSecondary,
                        onSelect = { idx ->
                            val updated = VisualLessonState.setIndex(idx)
                            if (updated != null) onSpeakCard?.invoke(updated.spokenLineFor())
                        }
                    )
                    LessonKind.STEPS -> StepsBody(
                        lesson = lesson,
                        accent = accent,
                        darkMode = darkMode,
                        inkPrimary = inkPrimary,
                        inkSecondary = inkSecondary,
                        onSelect = { idx ->
                            val updated = VisualLessonState.setIndex(idx)
                            if (updated != null) onSpeakCard?.invoke(updated.spokenLineFor())
                        }
                    )
                }
            }

            // Footer Prev / Next controls
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = accent.copy(alpha = if (lesson.activeIndex > 0) 0.14f else 0.06f),
                    modifier = Modifier.clickable(enabled = lesson.activeIndex > 0) {
                        val updated = VisualLessonState.step(-1)
                        if (updated != null) onSpeakCard?.invoke(updated.spokenLineFor())
                    }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                            contentDescription = "Previous",
                            tint = if (lesson.activeIndex > 0) accent else inkSecondary.copy(alpha = 0.4f),
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            "Prev",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (lesson.activeIndex > 0) inkPrimary else inkSecondary.copy(alpha = 0.4f)
                        )
                    }
                }

                Text(
                    text = lesson.mediaStatus.ifBlank {
                        if (autoPlay) "Playing automatically…" else "Tap any card to explore"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (lesson.mediaStatus.isNotBlank()) accent else inkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = accent.copy(alpha = if (lesson.activeIndex < lesson.cards.lastIndex) 0.22f else 0.06f),
                    modifier = Modifier.clickable(enabled = lesson.activeIndex < lesson.cards.lastIndex) {
                        val updated = VisualLessonState.step(1)
                        if (updated != null) onSpeakCard?.invoke(updated.spokenLineFor())
                    }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "Next",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (lesson.activeIndex < lesson.cards.lastIndex) inkPrimary else inkSecondary.copy(alpha = 0.4f)
                        )
                        Icon(
                            Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = "Next",
                            tint = if (lesson.activeIndex < lesson.cards.lastIndex) accent else inkSecondary.copy(alpha = 0.4f),
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FlashcardBody(
    lesson: VisualLesson,
    activeCard: VisualLessonCard,
    accent: Color,
    darkMode: Boolean,
    inkPrimary: Color,
    inkSecondary: Color,
    onSelect: (Int) -> Unit
) {
    val chipListState = rememberLazyListState()
    LaunchedEffect(lesson.activeIndex) {
        chipListState.animateScrollToItem((lesson.activeIndex - 2).coerceAtLeast(0))
    }

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        AnimatedContent(
            targetState = activeCard,
            transitionSpec = {
                (fadeIn(tween(220)) + scaleIn(initialScale = 0.92f) + slideInHorizontally { it / 5 }) togetherWith
                    (fadeOut(tween(150)) + scaleOut(targetScale = 0.94f) + slideOutHorizontally { -it / 5 })
            },
            modifier = Modifier.weight(1f).fillMaxWidth(),
            label = "flashcard_hero"
        ) { card ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(22.dp))
                    .background(
                        Brush.radialGradient(
                            colors = listOf(
                                accent.copy(alpha = if (darkMode) 0.28f else 0.18f),
                                if (darkMode) Color(0xFF111D30) else Color(0xFFFFFFFF)
                            )
                        )
                    )
                    .padding(horizontal = 18.dp, vertical = 14.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    if (card.imageDataUri.isNotBlank()) {
                        var decodedImg by remember(card.imageDataUri) { mutableStateOf<ImageBitmap?>(null) }
                        LaunchedEffect(card.imageDataUri) {
                            decodedImg = decodeDataUriCached(card.imageDataUri)
                        }
                        if (decodedImg != null) {
                            Image(
                                bitmap = decodedImg!!,
                                contentDescription = card.title,
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.size(128.dp)
                            )
                            Spacer(Modifier.height(6.dp))
                        } else if (card.emoji.isNotBlank()) {
                            Text(text = card.emoji, fontSize = 54.sp)
                            Spacer(Modifier.height(4.dp))
                        }
                    } else if (card.emoji.isNotBlank()) {
                        Text(text = card.emoji, fontSize = 54.sp)
                        Spacer(Modifier.height(4.dp))
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Text(
                            text = card.badge,
                            fontSize = if (card.badge.length <= 2) 52.sp else 26.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = accent,
                            modifier = Modifier.alignByBaseline()
                        )
                        if (card.badge.length == 1) {
                            Text(
                                text = " for ",
                                fontSize = 20.sp,
                                color = inkSecondary,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.alignByBaseline()
                            )
                        } else {
                            Spacer(Modifier.width(8.dp))
                        }
                        Text(
                            text = card.title,
                            fontSize = if (card.badge.length == 1) 34.sp else 26.sp,
                            fontWeight = FontWeight.Bold,
                            color = inkPrimary,
                            maxLines = 2,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.alignByBaseline()
                        )
                    }
                    if (card.phonetic.isNotBlank()) {
                        Spacer(Modifier.height(6.dp))
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = accent.copy(alpha = 0.16f)
                        ) {
                            Text(
                                text = card.phonetic,
                                style = MaterialTheme.typography.labelMedium,
                                color = accent,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                            )
                        }
                    }
                    if (card.example.isNotBlank()) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = card.example,
                            style = MaterialTheme.typography.bodyMedium,
                            color = inkPrimary.copy(alpha = 0.9f),
                            textAlign = TextAlign.Center
                        )
                    }
                    if (card.subtitle.isNotBlank()) {
                        Spacer(Modifier.height(3.dp))
                        Text(
                            text = card.subtitle,
                            style = MaterialTheme.typography.labelSmall,
                            color = inkSecondary,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
        }

        // Quick horizontal jumper strip (A B C D ... Z)
        LazyRow(
            state = chipListState,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            contentPadding = PaddingValues(horizontal = 2.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            itemsIndexed(lesson.cards) { idx, card ->
                val selected = idx == lesson.activeIndex
                val chipScale by animateFloatAsState(
                    targetValue = if (selected) 1.1f else 1f,
                    animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                    label = "chip_scale"
                )
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (selected) Color(card.accentHex) else if (darkMode) Color(0xFF1E293B) else Color(0xFFE2E8F0),
                    modifier = Modifier
                        .scale(chipScale)
                        .clickable { onSelect(idx) }
                ) {
                    Text(
                        text = card.badge.take(4),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        color = if (selected) Color.White else inkPrimary,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun NumberGridBody(
    lesson: VisualLesson,
    activeCard: VisualLessonCard,
    accent: Color,
    darkMode: Boolean,
    inkPrimary: Color,
    inkSecondary: Color,
    onSelect: (Int) -> Unit
) {
    val gridState = rememberLazyGridState()
    LaunchedEffect(lesson.activeIndex) {
        gridState.animateScrollToItem((lesson.activeIndex - 5).coerceAtLeast(0))
    }
    val cols = if (lesson.cards.size <= 20) 5 else 10

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Spotlight banner for active number
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = accent.copy(alpha = if (darkMode) 0.22f else 0.14f),
            border = BorderStroke(1.dp, accent.copy(alpha = 0.45f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        text = activeCard.badge,
                        fontSize = 34.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = accent
                    )
                    Column {
                        Text(
                            text = activeCard.title,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = inkPrimary
                        )
                        Text(
                            text = activeCard.example.ifBlank { activeCard.subtitle },
                            style = MaterialTheme.typography.labelSmall,
                            color = inkSecondary
                        )
                    }
                }
                if (activeCard.emoji.isNotBlank()) {
                    Text(activeCard.emoji, fontSize = 24.sp)
                }
            }
        }

        // Interactive 1..100 grid
        LazyVerticalGrid(
            state = gridState,
            columns = GridCells.Fixed(cols),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.weight(1f).fillMaxWidth()
        ) {
            itemsIndexed(lesson.cards) { idx, card ->
                val selected = idx == lesson.activeIndex
                val cellBg = when {
                    selected -> Color(card.accentHex)
                    (card.numericValue ?: 0) % 10 == 0 -> Color(card.accentHex).copy(alpha = if (darkMode) 0.24f else 0.16f)
                    darkMode -> Color(0xFF172236)
                    else -> Color(0xFFFFFFFF)
                }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .aspectRatio(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .background(cellBg)
                        .clickable { onSelect(idx) }
                ) {
                    Text(
                        text = card.badge,
                        fontSize = if (cols == 10) 11.sp else 15.sp,
                        fontWeight = if (selected || (card.numericValue ?: 0) % 10 == 0) FontWeight.Bold else FontWeight.Medium,
                        color = if (selected) Color.White else inkPrimary
                    )
                }
            }
        }
    }
}

@Composable
private fun TableBody(
    lesson: VisualLesson,
    accent: Color,
    darkMode: Boolean,
    inkPrimary: Color,
    inkSecondary: Color,
    onSelect: (Int) -> Unit
) {
    val listState = rememberLazyListState()
    LaunchedEffect(lesson.activeIndex) {
        listState.animateScrollToItem((lesson.activeIndex - 2).coerceAtLeast(0))
    }
    LazyColumn(
        state = listState,
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        itemsIndexed(lesson.cards) { idx, card ->
            val selected = idx == lesson.activeIndex
            val rowAccent = Color(card.accentHex)
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = if (selected) rowAccent.copy(alpha = if (darkMode) 0.26f else 0.16f)
                else if (darkMode) Color(0xFF141E30) else Color.White,
                border = if (selected) BorderStroke(1.5.dp, rowAccent) else null,
                modifier = Modifier.fillMaxWidth().clickable { onSelect(idx) }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "${card.badge}  =  ${card.title}",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = if (selected) rowAccent else inkPrimary
                    )
                    Text(
                        text = card.example.ifBlank { card.subtitle },
                        style = MaterialTheme.typography.labelSmall,
                        color = inkSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun StepsBody(
    lesson: VisualLesson,
    accent: Color,
    darkMode: Boolean,
    inkPrimary: Color,
    inkSecondary: Color,
    onSelect: (Int) -> Unit
) {
    val listState = rememberLazyListState()
    LaunchedEffect(lesson.activeIndex) {
        listState.animateScrollToItem((lesson.activeIndex - 1).coerceAtLeast(0))
    }
    LazyColumn(
        state = listState,
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        itemsIndexed(lesson.cards) { idx, card ->
            val selected = idx == lesson.activeIndex
            val cAccent = Color(card.accentHex)
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = if (selected) cAccent.copy(alpha = if (darkMode) 0.24f else 0.14f)
                else if (darkMode) Color(0xFF141E30) else Color.White,
                border = if (selected) BorderStroke(1.5.dp, cAccent) else null,
                modifier = Modifier.fillMaxWidth().clickable { onSelect(idx) }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(cAccent.copy(alpha = 0.20f))
                    ) {
                        Text(
                            text = card.emoji.ifBlank { card.badge.take(3) },
                            fontSize = if (card.emoji.isNotBlank()) 22.sp else 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = cAccent
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "${card.badge} · ${card.title}",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = inkPrimary
                        )
                        if (card.subtitle.isNotBlank()) {
                            Text(
                                text = card.subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = inkSecondary
                            )
                        }
                        if (card.example.isNotBlank()) {
                            Text(
                                text = card.example,
                                style = MaterialTheme.typography.labelSmall,
                                color = cAccent
                            )
                        }
                    }
                }
            }
        }
    }
}

private val lessonBitmapCache = object : LruCache<Int, ImageBitmap>(12) {}

private suspend fun decodeDataUriCached(dataUri: String): ImageBitmap? = withContext(Dispatchers.IO) {
    val key = dataUri.hashCode()
    lessonBitmapCache.get(key)?.let { return@withContext it }
    runCatching {
        val comma = dataUri.indexOf(',')
        if (comma < 0) return@withContext null
        val bytes = Base64.decode(dataUri.substring(comma + 1), Base64.DEFAULT)
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return@withContext null
        bmp.asImageBitmap().also { lessonBitmapCache.put(key, it) }
    }.getOrNull()
}
