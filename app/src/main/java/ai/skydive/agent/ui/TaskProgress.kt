package ai.skydive.agent.ui

import ai.skydive.agent.brain.LocalModelManager
import ai.skydive.agent.control.*
import ai.skydive.agent.service.McpState
import ai.skydive.agent.service.VoiceOrbState
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*

internal data class CompanionStatus(
    val label: String,
    val percent: Int? = null,
    val isDeepTask: Boolean = false
) {
    fun format(count: Int): String = label + ".".repeat(count).padEnd(3, '\u2008') +
        (percent?.let { "  ${it.coerceIn(1, 99)}%" } ?: "")
}

internal val companionStatus by lazy {
    combine(
        McpState.holoDossier,
        LocalModelManager.downloadState,
        McpState.remoteProgress,
        ExecutionControlGate.timeline,
        McpState.orbState
    ) { dossier, download, remote, timeline, orb ->
        val brief = dossier?.brief
        val run = timeline.records.lastOrNull()
        val isDeepBrief = brief != null && !brief.presentable &&
            (brief.pending || brief.progress in 1..99)
        val isDeepRun = run != null && run.finishedAtMs == null &&
            run.route in setOf(ExecutionRoute.ANTIGEM_MCP, ExecutionRoute.BRIEFING)
        when {
            isDeepBrief && brief != null -> CompanionStatus(
                label = brief.stage.ifBlank { "Researching" },
                percent = brief.progress.coerceIn(1, 99),
                isDeepTask = true
            )
            download.activeModelId != null && download.error == null -> CompanionStatus(
                label = "Downloading",
                percent = if (download.totalBytes > 0) (download.progress * 100).toInt().coerceIn(1, 99) else null,
                isDeepTask = true
            )
            remote != null && remote.end == null && remote.showPercent -> CompanionStatus(
                label = remote.stage.ifBlank { "Working" },
                percent = remote.percent.coerceIn(1, 99),
                isDeepTask = true
            )
            remote != null && remote.end == null -> CompanionStatus(
                label = remote.stage.ifBlank { "Thinking" },
                percent = null,
                isDeepTask = false
            )
            isDeepRun -> CompanionStatus(
                label = if (run?.route == ExecutionRoute.BRIEFING) "Researching" else "Working",
                percent = null,
                isDeepTask = true
            )
            orb == VoiceOrbState.THINKING -> CompanionStatus("Thinking", percent = null, isDeepTask = false)
            else -> null
        }
    }.distinctUntilChanged()
}

@Composable
internal fun TaskProgress() {
    val status by companionStatus.collectAsState(null)
    val current = status ?: return
    var dots by remember { mutableIntStateOf(1) }
    LaunchedEffect(Unit) {
        while (android.animation.ValueAnimator.areAnimatorsEnabled()) {
            delay(420)
            dots = dots % 3 + 1
        }
    }
    Row(Modifier.fillMaxWidth().padding(vertical=6.dp), horizontalArrangement=Arrangement.Center) {
        Text(current.format(dots), style=MaterialTheme.typography.labelLarge)
    }
}
