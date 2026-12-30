package ai.skydive.agent.brain

import ai.skydive.agent.control.ExecutionControlGate
import ai.skydive.agent.control.ExecutionOwner
import ai.skydive.agent.control.ExecutionRoute
import ai.skydive.agent.control.OneTaskModelOverride
import ai.skydive.agent.core.ActivityJournal
import ai.skydive.agent.core.AgentPrefs
import ai.skydive.agent.service.McpState
import ai.skydive.agent.service.VoiceOrbState
import ai.skydive.agent.voice.JarvisSessionManager
import ai.skydive.agent.voice.SmartLocalBrain
import ai.skydive.agent.automation.ScreenCommands
import android.content.Context
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Single Unified Coordinated 4-Layer Brain & Command Router for Voice, Chat, and Floating Overlay.
 *
 * Strict Execution Pipeline:
 *   USER SPEECH
 *   -> INTENT UNDERSTANDING
 *   -> CONTEXT RESOLUTION (`JarvisContextMemory`: active app, follow-up pronouns, ordinal screen items)
 *   -> COMMAND ROUTING (`<100 ms` target; non-blocking status checks)
 *   -> MCP TOOL SELECTION & EXECUTION
 *   -> RESULT VERIFICATION (never claims "Done" on failed execution)
 *   -> NATURAL VOICE RESPONSE
 *
 * 4 Intelligence Layers:
 *   - Layer 0 (<5 ms): Stop / cancel / barge-in / repeat / natural human small-talk
 *   - Layer 1 (<30 ms): Context-resolved deterministic phone reflex & compound step engine (`SmartLocalBrain`)
 *   - Layer 2 (<400 ms): Live screen visual scan & verified briefing cards
 *   - Layer 3 (Coordinated AI): Fast On-Device Qwen/Gemma (`LiteRT-LM` / `Ollama`),
 *                               Cloud Gemini (`BidiGenerateContent` Live WS / Keep-Alive SSE),
 *                               and AntiGem MCP tool orchestration.
 */
object JarvisCommandRouter {

    @Volatile
    var lastAssistantReply: String = ""
        private set

    private val previews = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
    @Volatile private var preview: kotlinx.coroutines.Job? = null
    fun stopPreview() { preview?.cancel(); preview=null }
    internal val voiceRevision = java.util.concurrent.atomic.AtomicLong()

    interface Callbacks {
        val speakReply: Boolean
        fun onBargeIn()
        fun onSpeak(text: String, fastLocal: Boolean)
        fun onEnqueueSpeak(text: String, fastLocal: Boolean)
        fun onPauseVoiceLoop() {}
        fun onKeepVoiceLoop() {}
        fun onStateUpdated() {}
        fun onWaitForMcpReply(seqBefore: Long) {}
    }

    fun classifyHeavyAntiGemTask(rawText: String): String? {
        val low = rawText.trim().lowercase()
        val imageGenPatterns = listOf(
            "generate image", "generate an image", "create image", "create an image",
            "make image", "make an image", "draw a ", "draw an ", "generate photo",
            "create photo", "make a poster", "generate poster", "design a logo",
            "generate art", "generate a photo", "फोटो बनाओ", "इमेज बनाओ", "image banao", "photo banao", "tasveer banao"
        )
        if (imageGenPatterns.any { low.contains(it) }) return "image_gen"

        if (Regex("""(?i)^(?:(?:please|jarvis) )*(?:make|create|generate|render|animate|produce|edit) (?:me )?(?:(?:a|an|the|my) )?(?:[a-z0-9-]+ ){0,4}(?:video|animation|clip|short film)\b|(?:वीडियो|video) (?:बनाओ|बना दो|banao|bana do)""").containsMatchIn(low)) return "video_gen"
        val emailPatterns = listOf(
            "send email", "send an email", "write an email", "write email",
            "compose email", "email to ", "mail bhejo", "email bhejo", "send a mail"
        )
        // If the user explicitly provided an email address ("send email to a@b.com..."), let fast local email draft handle it when AntiGem isn't needed
        if (emailPatterns.any { low.contains(it) }) return "email"

        val deepPatterns = listOf(
            "write code", "write a script", "write python", "debug ", "deep research",
            "research ", "coding", "कोड लिख", "रिसर्च", "build a website", "summarize my emails", "analyze this"
        )
        if (deepPatterns.any { low.contains(it) }) return "deep_task"
        return null
    }

    suspend fun handle(
        context: Context,
        backend: ai.skydive.agent.agent.PhoneAgentBackend,
        rawText: String,
        source: String,
        callbacks: Callbacks,
        finalTranscript: Boolean = true
    ) {
        val revision = voiceRevision.incrementAndGet()
        stopPreview()
        val routingStartNs = System.nanoTime()
        if (ai.skydive.agent.core.JarvisPolicy.exits(rawText)) {
            ai.skydive.agent.core.JarvisPolicy.exit(context, goHome = true)
            return
        }
        val trimmed = ScreenCommands.clean(ai.skydive.agent.voice.JarvisPlan.command(rawText))
        if (trimmed.isEmpty()) return
        if (ai.skydive.agent.core.JarvisPolicy.sleeping) return
        ai.skydive.agent.automation.MistakeRuleEngine.detectAndLearnCorrection(
            trimmed,
            ai.skydive.agent.accessibility.SkydiveAccessibilityService.foregroundPackage()
        )?.let {
            callbacks.onBargeIn()
            emitReply(trimmed, "Saved. I’ll avoid that control in this app.", source, true, callbacks)
            return
        }
        if (ai.skydive.agent.voice.StandaloneTools.blocked() &&
            !SmartLocalBrain.isImmediateStopPhrase(trimmed) &&
            !ai.skydive.agent.automation.PlaybackControl.stopPhrase(trimmed)) {
            val reply = if (SmartLocalBrain.isResumePhrase(trimmed)) {
                SmartLocalBrain.tryHandle(context, backend, trimmed)?.reply
            } else null
            emitReply(trimmed, reply ?: "Phone control is paused. Say ‘resume’ to allow actions.", source, true, callbacks)
            return
        }
        if (source == "voice" && finalTranscript) {
            val decision = ai.skydive.agent.voice.VoiceApproval.capture(trimmed)
            if (decision != null || ai.skydive.agent.automation.WhatsAppGroup.parse(trimmed) != null || ai.skydive.agent.voice.VoiceOrder.message(trimmed) != null ||
                ai.skydive.agent.voice.VoiceOrder.callTarget(trimmed) != null) {
                callbacks.onBargeIn()
                val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    val current = { revision == voiceRevision.get() && !ai.skydive.agent.core.JarvisPolicy.sleeping }
                    if (decision != null) ai.skydive.agent.voice.VoiceApproval.execute(decision, backend, current)
                    else ai.skydive.agent.voice.VoiceOrder.run(trimmed, backend, current)
                }
                if (revision == voiceRevision.get()) emitReply(trimmed,result,source,true,callbacks)
                return
            }
        }
        val previousTitle = ai.skydive.agent.education.VisualLessonState.lesson.value?.title
        ai.skydive.agent.education.LessonPresenter.handle(context, rawText)?.let { narration ->
            emitReply(trimmed, narration, source, fastSpeech = true, callbacks = callbacks)
            return
        }
        ai.skydive.agent.automation.BackNavigation.parse(trimmed)?.let { target ->
            callbacks.onBargeIn()
            val result=kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                ai.skydive.agent.automation.BackNavigation.perform(context,target) { revision==voiceRevision.get() }
            }
            if (revision==voiceRevision.get()) emitReply(trimmed,result.detail,source,true,callbacks)
            return
        }
        if (ai.skydive.agent.automation.PlaybackControl.stopPhrase(trimmed)) {
            val scrolling = McpState.autoScrollRunning.value || McpState.reelsAutoScrollRunning.value
            ai.skydive.agent.automation.PlaybackControl.stopNow()
            if (scrolling || !SmartLocalBrain.isImmediateStopPhrase(trimmed) ||
                ai.skydive.agent.automation.PlaybackControl.justStopped()) {
                callbacks.onBargeIn()
                emitReply(trimmed, "Stopped scrolling.", source, true, callbacks)
                return
            }
        }
        val hindi = RichExplanationHub.containsDevanagari(trimmed)
        val owner = if (source == "voice") ExecutionOwner.VOICE_TASK else ExecutionOwner.CHAT_TASK

        // --- LAYER 0A: Immediate Stop / Cancel / Barge-In (<5 ms) ---
        if (SmartLocalBrain.isImmediateStopPhrase(trimmed)) {
            JarvisSessionManager.recordRoutingLatency((System.nanoTime() - routingStartNs) / 1_000_000L)
            ContinuousTaskController.pause("voice_stop")
            ai.skydive.agent.capabilities.ImportantContacts.clear()
            InboxReview.clear()
            VisualKnowledge.stopBackground()
            ExecutionControlGate.pauseByUserTakeover(reason = "voice_stop")
            McpState.stopAllSpeechAndHud()
            val stopped = SmartLocalBrain.tryHandle(context, backend, trimmed)
            val reply = stopped?.reply ?: if (hindi) "रोक दिया।" else "Stopped."
            JarvisContextMemory.recordTurn(trimmed, reply, "stop")
            emitReply(trimmed, reply, source, fastSpeech = true, callbacks = callbacks)
            return
        }
        DeviceShortcuts.parse(rawText)?.let { action ->
            val detail = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                if (revision != voiceRevision.get()) return@withContext null
                DeviceShortcuts.perform(context, backend, action)
            }
            if (detail != null && revision == voiceRevision.get()) emitReply(trimmed, detail, source, true, callbacks)
            return
        }
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { ai.skydive.agent.core.JarvisPolicy.deviceCommand(context, trimmed) }?.let {
            emitReply(trimmed, it, source, true, callbacks)
            return
        }

        ai.skydive.agent.core.JarvisIdentity.reply(context, ai.skydive.agent.voice.JarvisPlan.command(trimmed))?.let {
            callbacks.onKeepVoiceLoop()
            emitReply(trimmed, it, source, true, callbacks)
            return
        }
        val screenPkg = ai.skydive.agent.accessibility.SkydiveAccessibilityService.foregroundPackage()
        ai.skydive.agent.automation.ScreenVoice.parse(trimmed, screenPkg)?.let { command ->
            callbacks.onBargeIn()
            val detail = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                ai.skydive.agent.automation.ScreenVoice.run(command, screenPkg, backend, ai.skydive.agent.automation.VoiceNavigation.requestsRow(trimmed)) { revision == voiceRevision.get() }
            }
            if (revision == voiceRevision.get()) emitReply(trimmed, detail, source, true, callbacks)
            return
        }
        val reviewResult = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            if (revision != voiceRevision.get() || ai.skydive.agent.core.JarvisPolicy.sleeping) return@withContext ""
            ai.skydive.agent.capabilities.ImportantContacts.handle(context, backend, trimmed, source)
                ?.let { InboxReview.clear(); return@withContext it }
            InboxReview.handle(context,trimmed,source) { revision == voiceRevision.get() }
        }
        if (!reviewResult.isNullOrEmpty()) {
            if (revision == voiceRevision.get() && !ai.skydive.agent.core.JarvisPolicy.sleeping) {
                emitReply(trimmed, reviewResult, source, true, callbacks)
            }
            return
        }

        ai.skydive.agent.voice.JarvisPlan.route(context, trimmed, McpState.isAgentActivelyListening(), {
            McpState.enqueueUserMessage(it, source)
        })?.let {
            emitReply(trimmed, it, source, true, callbacks)
            return
        }

        // Duplicate mutating command protection across rapid re-dispatches
        if (source == "voice" && JarvisContextMemory.isDuplicateMutatingInstruction(trimmed, windowMs = 1_600L)) {
            JarvisSessionManager.recordDuplicatePrevented()
            McpState.appendLog("Deduplicated rapid repeat command: $trimmed")
            callbacks.onKeepVoiceLoop()
            return
        }

        val requestedModel = ExecutionControlGate.takeOneTaskModel()
        val oneTaskOverride = if (requestedModel == OneTaskModelOverride.ANTIGEM &&
            !McpState.isAgentActivelyListening() && ai.skydive.agent.voice.StandaloneTools.localApp(trimmed) != null
        ) OneTaskModelOverride.AUTO else requestedModel
        val connected = FastRoute.online(context)
        val offline = FastRoute.offlineTurn(oneTaskOverride, connected)

        val preHeavyTask = classifyHeavyAntiGemTask(trimmed)
        if (!BriefingRequest.wantsImage(trimmed) && preHeavyTask !in setOf("image_gen", "video_gen")) {
            ai.skydive.agent.education.VisualLessonEngine.requestedDeck(trimmed)?.let { lesson ->
                callbacks.onBargeIn()
                callbacks.onKeepVoiceLoop()
                ai.skydive.agent.education.VisualLessonState.show(lesson)
                emitReply(trimmed, lesson.spokenIntro, source, true, callbacks)
                return
            }
        }
        val visual = if (preHeavyTask in setOf("image_gen", "video_gen")) null else BriefingRequest.parse(trimmed, last = previousTitle ?: RichExplanationHub.lastTopicTitle)
        if (trimmed.lowercase().trimEnd('.', '?') in setOf("how far along are you", "visual progress", "how much is done", "are you done")) {
            McpState.remoteProgress.value?.takeIf { it.end == null }?.let { remote ->
                val msg = if (remote.showPercent) "${remote.stage}: ${remote.percent}% complete." else "${remote.stage}."
                emitReply(trimmed, msg, source, true, callbacks)
                return
            }
            McpState.holoDossier.value?.brief?.let { brief ->
                val status = if (brief.failed) brief.stage else if (brief.progress == 100) "The explanation is ready." else
                    "${brief.progress} percent of the steps are complete. ${brief.stage}."
                emitReply(trimmed, status, source, true, callbacks)
                return
            }
        }
        if (!offline && visual != null && (visual.explicitVisual || visual.explicitCards || visual.headlines || FastRoute.liveFact(trimmed)) && oneTaskOverride == OneTaskModelOverride.AUTO) {
            callbacks.onBargeIn()
            callbacks.onKeepVoiceLoop()
            if (visual.explicitVisual) ai.skydive.agent.education.VisualLessonState.dismiss()
            val ack = if (visual.hindi) "अभी देखता हूँ।" else
                "Sure, give me a moment."
            emitReply(trimmed, ack, source, true, callbacks)
            val speechBefore = McpState.chatTimeline.value.lastOrNull()
            VisualKnowledge.startBackground(visual, AgentPrefs.getEffectiveGeminiApiKey(context)) { answer ->
                val canSpeak = revision == voiceRevision.get() && callbacks.speakReply && McpState.chatTimeline.value.lastOrNull() == speechBefore &&
                    !McpState.callMuted.value
                val response = answer?.speech ?: "I couldn’t verify the topic. Please check your connection or Google AI Studio key."
                if (canSpeak) callbacks.onEnqueueSpeak(response, false)
                if (revision == voiceRevision.get() && McpState.chatTimeline.value.lastOrNull() == speechBefore) {
                    lastAssistantReply = response
                    McpState.recordLocalExchange("", response, source)
                }
            }
            return
        }
        HybridJarvisBrain.cancelActiveTurn()
        if (!VisualKnowledge.busy) McpState.holoDossier.value?.brief?.let { McpState.replaceBrief(it.id, null) }
        callbacks.onBargeIn()

        val lease = ExecutionControlGate.beginRun(
            owner = owner,
            route = ExecutionRoute.PENDING,
            preemptPrevious = true,
            ignoreUserPause = false
        ) ?: return

        // --- LAYER 0B: Repeat Last Reply (<5 ms) ---
        val norm = trimmed.lowercase().trimEnd('.', '?', '!', '।').trim()
        if (norm in setOf("repeat", "repeat that", "say that again", "what did you say", "phir se bolo", "dobara bolo", "दोबारा बोलो")) {
            JarvisSessionManager.recordRoutingLatency((System.nanoTime() - routingStartNs) / 1_000_000L)
            lease.let {
                ExecutionControlGate.selectRoute(it, ExecutionRoute.SMALL_TALK)
                ExecutionControlGate.finishCompleted(it, "repeat")
            }
            val reply = lastAssistantReply.ifBlank {
                if (hindi) "मैंने अभी कुछ कहा नहीं है — बताइए क्या करना है?" else "I haven't said anything yet — what would you like to do?"
            }
            emitReply(trimmed, reply, source, fastSpeech = true, callbacks = callbacks)
            return
        }

        // --- LAYER 0C: Natural Instant Small Talk (<10 ms, ONLY when no live AI brain is ready!) ---
        // When a real AI brain is configured, let it answer naturally with friend persona & SQLite memory instead of canned lines.
        val networkFirst = FastRoute.preferNetwork(context,oneTaskOverride)
        val hasLiveAiForChat = AgentPrefs.hasLiveHybridBrainConfigured(context) ||
            LocalModelManager.activeReadyModel(context) != null ||
            QwenLocalHub.triggerBackgroundProbeIfStale().online
        if (!hasLiveAiForChat) {
            val smallTalk = SmartLocalBrain.tryInstantSmallTalk(context, trimmed)
            if (smallTalk != null && smallTalk.handled) {
                JarvisSessionManager.recordRoutingLatency((System.nanoTime() - routingStartNs) / 1_000_000L)
                lease.let {
                    ExecutionControlGate.selectRoute(it, ExecutionRoute.SMALL_TALK)
                    ExecutionControlGate.finishCompleted(it, "small_talk")
                }
                if (smallTalk.shouldPauseVoiceLoop) callbacks.onPauseVoiceLoop() else callbacks.onKeepVoiceLoop()
                McpState.appendLog("Conversational reflex: ${smallTalk.actionSummary}")
                JarvisContextMemory.recordTurn(trimmed, smallTalk.reply, smallTalk.actionSummary)
                emitReply(trimmed, smallTalk.reply, source, fastSpeech = true, callbacks = callbacks)
                return
            }
        }

        // Check heavy AntiGem/LLM tasks BEFORE deterministic type/write reflexes so "write an email" or "write code" is never hijacked!
        val jarvisLive = !offline && ai.skydive.agent.mcp.AntiGemSuperBridge.listenerReady()
        val isLongTask = ContinuousTaskEngine.isLongTaskRequest(trimmed)
        val isResumeTask = !isLongTask && ContinuousTaskEngine.isResumeRequest(trimmed) && ContinuousTaskController.canResume()
        val heavyTask = if (isLongTask || isResumeTask) null else classifyHeavyAntiGemTask(trimmed)
        val isScreenVisual = RichExplanationHub.isScreenVisualExplanationQuery(trimmed)
        val isDeepKnowledge = !isLongTask && !isResumeTask && !IntelligenceDirector.shouldBypassEncyclopedia(trimmed) && (
            RichExplanationHub.isDeepKnowledgeQuestion(trimmed) ||
                BriefingRequest.parse(trimmed, last = previousTitle ?: RichExplanationHub.lastTopicTitle) != null
            )

        val directScreen = !isLongTask && !isResumeTask && (ai.skydive.agent.automation.PlaybackControl.requestedReels(norm) || ai.skydive.agent.automation.PlaybackControl.endMode(trimmed) || ScreenCommands.isClick(trimmed) || ScreenCommands.isReels(trimmed) ||
            ScreenCommands.isSend(trimmed) || ScreenCommands.isNumber(trimmed) ||
            ai.skydive.agent.automation.SmartTaskPilot.parseMessageOrder(trimmed) != null ||
            norm.startsWith("type ") || norm in setOf("open whatsapp", "open messenger", "open instagram", "whatsapp", "messenger"))
        val useConnectedAgent = !isLongTask && !isResumeTask && !directScreen && jarvisLive && oneTaskOverride == OneTaskModelOverride.AUTO &&
            heavyTask == null && !isScreenVisual && !isDeepKnowledge &&
            Regex("""(?i)\b(?:send|message|text|reply|whatsapp|sms|dm|bhejo|भेजो|मैसेज|संदेश)\b""").containsMatchIn(trimmed)
        // --- LAYER 1: Context-Aware Deterministic Single & Multi-Step Execution (<30 ms) ---
        if (!isLongTask && !isResumeTask && (directScreen || (heavyTask == null && !isScreenVisual && !isDeepKnowledge)) && oneTaskOverride == OneTaskModelOverride.AUTO) {
            val single = backend.withinTurn(lease) { SmartLocalBrain.tryHandle(context, backend, trimmed) }
            if (single != null && single.handled && !single.isOfflineNotice) {
                val routeMs = (System.nanoTime() - routingStartNs) / 1_000_000L
                JarvisSessionManager.recordRoutingLatency(routeMs)
                lease.let {
                    ExecutionControlGate.selectRoute(it, ExecutionRoute.LOCAL_REFLEX)
                    ExecutionControlGate.markAttempt(it, single.actionSummary)
                    ExecutionControlGate.finishCompleted(it, single.actionSummary)
                }
                if (single.shouldPauseVoiceLoop) callbacks.onPauseVoiceLoop() else callbacks.onKeepVoiceLoop()
                ActivityJournal.record(context, "reflex", trimmed)
                McpState.appendLog("Executed (${routeMs}ms): ${single.actionSummary}")
                JarvisContextMemory.recordTurn(trimmed, single.reply, single.actionSummary)
                emitReply(trimmed, single.reply, source, fastSpeech = single.fastSpeech, callbacks = callbacks)
                callbacks.onStateUpdated()
                return
            }

            val compound = backend.withinTurn(lease) { SmartLocalBrain.tryHandleCompound(context, backend, trimmed) }
            if (compound != null && compound.handled && !compound.isOfflineNotice) {
                val routeMs = (System.nanoTime() - routingStartNs) / 1_000_000L
                JarvisSessionManager.recordRoutingLatency(routeMs)
                lease.let {
                    ExecutionControlGate.selectRoute(it, ExecutionRoute.MULTI_REFLEX)
                    ExecutionControlGate.markAttempt(it, compound.actionSummary)
                    ExecutionControlGate.finishCompleted(it, compound.actionSummary)
                }
                if (compound.shouldPauseVoiceLoop) callbacks.onPauseVoiceLoop() else callbacks.onKeepVoiceLoop()
                ActivityJournal.record(context, "multi_reflex", trimmed)
                McpState.appendLog("Executed chain (${routeMs}ms): ${compound.actionSummary}")
                JarvisContextMemory.recordTurn(trimmed, compound.reply, compound.actionSummary)
                emitReply(trimmed, compound.reply, source, fastSpeech = true, callbacks = callbacks)
                callbacks.onStateUpdated()
                return
            }
        }

        // --- LAYER 1B: AntiGem MCP Agent Routing ---
        val onlineChat = connected && jarvisLive && !networkFirst && !directScreen && !isLongTask && !isResumeTask &&
            !isScreenVisual && !isDeepKnowledge && heavyTask == null && oneTaskOverride == OneTaskModelOverride.AUTO
        if (useConnectedAgent || onlineChat || oneTaskOverride == OneTaskModelOverride.ANTIGEM) {
            JarvisSessionManager.recordRoutingLatency((System.nanoTime() - routingStartNs) / 1_000_000L)
            if (jarvisLive) {
                lease.let {
                    ExecutionControlGate.selectRoute(it, ExecutionRoute.ANTIGEM_MCP)
                    ExecutionControlGate.markAttempt(it, "one_task_antigem")
                }
                val seqBefore = McpState.currentReplySeq()
                McpState.enqueueUserMessage(text = trimmed, source = source)
                McpState.setOrbState(VoiceOrbState.THINKING)
                McpState.setCaption("Working with AntiGem…")
                lease.let { ExecutionControlGate.finishCompleted(it, "handed_to_antigem") }
                callbacks.onWaitForMcpReply(seqBefore)
                return
            } else {
                lease.let { ExecutionControlGate.finishBlocked(it, "desktop_required") }
                val msg = if (hindi) {
                    "AntiGem अभी कनेक्ट नहीं है — Settings में कनेक्ट करें या Auto चुनें।"
                } else {
                    "AntiGem isn't connected right now. Pair AntiGem in Settings or switch back to Auto."
                }
                emitReply(trimmed, msg, source, fastSpeech = true, callbacks = callbacks)
                return
            }
        }

        if (heavyTask == "image_gen" || heavyTask == "video_gen") {
            JarvisSessionManager.recordRoutingLatency((System.nanoTime() - routingStartNs) / 1_000_000L)
            if (jarvisLive) {
                lease.let {
                    ExecutionControlGate.selectRoute(it, ExecutionRoute.ANTIGEM_MCP)
                    ExecutionControlGate.markAttempt(it, heavyTask)
                }
                val seqBefore = McpState.currentReplySeq()
                McpState.enqueueUserMessage(text = trimmed, source = source)
                val ack = if (hindi) "अनुरोध AntiGem को भेज दिया है।"
                    else "I’ve sent your ${if (heavyTask == "video_gen") "video" else "image"} request to AntiGem."
                lease.let { ExecutionControlGate.finishCompleted(it, "dispatched_$heavyTask") }
                JarvisContextMemory.recordTurn(trimmed, ack, "antigem_$heavyTask")
                emitReply(trimmed, ack, source, fastSpeech = true, callbacks = callbacks)
                callbacks.onWaitForMcpReply(seqBefore)
                return
            } else {
                lease.let { ExecutionControlGate.finishBlocked(it, "desktop_required") }
                val msg = if (hindi) {
                    "इमेज या वीडियो बनाने के लिए पहले AntiGem जोड़ें।"
                } else {
                    "Connect AntiGem in Settings to request an image or video."
                }
                emitReply(trimmed, msg, source, fastSpeech = true, callbacks = callbacks)
                return
            }
        }

        if ((heavyTask == "email" || heavyTask == "deep_task") && jarvisLive) {
            JarvisSessionManager.recordRoutingLatency((System.nanoTime() - routingStartNs) / 1_000_000L)
            val hasApiKey = AgentPrefs.getEffectiveGeminiApiKey(context).isNotEmpty()
            val lane = RealtimeKnowledgeEngine.routeParallelLanes(
                query = trimmed,
                hasApiKey = hasApiKey,
                hasAntiGem = true,
                isHeavyTask = true
            )
            lease.let {
                ExecutionControlGate.selectRoute(it, ExecutionRoute.ANTIGEM_MCP)
                ExecutionControlGate.markAttempt(it, if (lane == DualBrainLane.PARALLEL_SPLIT) "parallel_$heavyTask" else heavyTask)
            }
            val seqBefore = McpState.currentReplySeq()
            val taggedTask = if (lane == DualBrainLane.PARALLEL_SPLIT && heavyTask == "deep_task") {
                "[PARALLEL_TASK] $trimmed"
            } else {
                trimmed
            }
            McpState.enqueueUserMessage(text = taggedTask, source = source)

            // Keep the microphone available while a public research preview is in flight.
            if (lane == DualBrainLane.PARALLEL_SPLIT && heavyTask == "deep_task" &&
                Regex("""(?i)research|रिसर्च|latest|trending""").containsMatchIn(trimmed) &&
                !Regex("""(?i)password|private|my messages|api key|secret|@""").containsMatchIn(trimmed)) {
                preview = previews.launch {
                    val result = RealtimeKnowledgeEngine.groundedFallback(trimmed,AgentPrefs.getEffectiveGeminiApiKey(context))
                    if (result?.ok == true && result.answer.isNotBlank() && revision == voiceRevision.get() &&
                        seqBefore == McpState.currentReplySeq() && !ai.skydive.agent.core.JarvisPolicy.sleeping) {
                        McpState.recordLocalExchange("", result.answer, source)
                    }
                }
            }

            val ack = when (heavyTask) {
                "email" -> if (hindi) {
                    "AntiGem के साथ ईमेल ड्राफ्ट तैयार कर रहा हूँ।"
                } else {
                    "Drafting that email with AntiGem now — I'll show it for your review shortly."
                }
                else -> if (hindi) {
                    "AntiGem इस पर काम कर रहा है। तब तक आप कोई और काम बोल सकते हैं।"
                } else {
                    "AntiGem is working on that in the background. I'm still listening if you need anything else."
                }
            }
            lease.let { ExecutionControlGate.finishCompleted(it, "dispatched_$heavyTask") }
            JarvisContextMemory.recordTurn(trimmed, ack, "antigem_$heavyTask")
            emitReply(trimmed, ack, source, fastSpeech = true, callbacks = callbacks)
            callbacks.onWaitForMcpReply(seqBefore)
            return
        }

        // Public research can run on the phone when the desktop worker is absent.
        if (!offline && !jarvisLive && heavyTask=="deep_task" && oneTaskOverride==OneTaskModelOverride.AUTO &&
            Regex("""(?i)research|रिसर्च""").containsMatchIn(trimmed) &&
            !Regex("""(?i)password|private|my messages|api key|secret|@|my emails|मेरे|मेरी|otp|clipboard|screen|contact|https?://""").containsMatchIn(trimmed)) {
            val key = AgentPrefs.getEffectiveGeminiApiKey(context)
            if (key.isNotBlank()) {
                val answer = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    RealtimeKnowledgeEngine.groundedFallback(trimmed,key)
                }
                if (revision!=voiceRevision.get() || !ExecutionControlGate.ownsTurn(lease)) return
                if (answer?.ok==true) {
                    ExecutionControlGate.finishCompleted(lease,"grounded_research")
                    emitReply(trimmed,answer.answer,source,true,callbacks)
                    return
                }
            }
        }

        // --- LAYER 2 & 3: Screen Vision / Verified Briefing / Fast On-Device Qwen & Gemma / Cloud Gemini ---
        val hybridReady = !offline && AgentPrefs.hasLiveHybridBrainConfigured(context)
        val onDeviceSpec = if (networkFirst) null else LocalModelManager.activeReadyModel(context)
        // Non-blocking cached probe: ZERO synchronous TCP blocking on the hot voice path!
        val externalQwenOnline = !networkFirst && onDeviceSpec == null && QwenLocalHub.triggerBackgroundProbeIfStale().online
        val anyBrainOnline = onDeviceSpec != null || hybridReady || isDeepKnowledge || isScreenVisual || externalQwenOnline

        JarvisSessionManager.recordRoutingLatency((System.nanoTime() - routingStartNs) / 1_000_000L)

        if (!anyBrainOnline) {
            if (jarvisLive && oneTaskOverride == OneTaskModelOverride.AUTO) {
                lease.let {
                    ExecutionControlGate.selectRoute(it, ExecutionRoute.ANTIGEM_MCP)
                    ExecutionControlGate.markAttempt(it, "fallback_antigem")
                }
                val seqBefore = McpState.currentReplySeq()
                McpState.enqueueUserMessage(text = trimmed, source = source)
                McpState.setOrbState(VoiceOrbState.THINKING)
                McpState.setCaption("Working with AntiGem…")
                lease.let { ExecutionControlGate.finishCompleted(it, "handed_to_antigem") }
                callbacks.onWaitForMcpReply(seqBefore)
                return
            }
            lease.let { ExecutionControlGate.finishBlocked(it, "no_brain_ready") }
            val hint = QwenLocalHub.friendlySetupHint(context, hindi = hindi)
            McpState.setOrbState(VoiceOrbState.IDLE)
            emitReply(trimmed, hint, source, fastSpeech = true, callbacks = callbacks)
            return
        }

        val initialRoute = when {
            offline && onDeviceSpec != null -> ExecutionRoute.ON_DEVICE_QWEN
            isScreenVisual -> ExecutionRoute.SCREEN_VISUAL
            isDeepKnowledge -> ExecutionRoute.BRIEFING
            oneTaskOverride == OneTaskModelOverride.CLOUD && hybridReady -> ExecutionRoute.CLOUD_AI
            onDeviceSpec != null -> ExecutionRoute.ON_DEVICE_QWEN
            hybridReady -> ExecutionRoute.CLOUD_AI
            else -> ExecutionRoute.EXTERNAL_QWEN
        }
        lease.let {
            ExecutionControlGate.selectRoute(it, initialRoute)
            ExecutionControlGate.markAttempt(it, oneTaskOverride.id)
        }

        McpState.setOrbState(VoiceOrbState.THINKING)
        McpState.setCaption(
            when {
                offline && onDeviceSpec != null -> "Offline · ${onDeviceSpec.displayName}"
                isScreenVisual -> "Scanning display…"
                isDeepKnowledge -> "Opening briefing…"
                oneTaskOverride == OneTaskModelOverride.CLOUD && hybridReady -> "Cloud AI…"
                onDeviceSpec != null -> "${onDeviceSpec.displayName}…"
                else -> "On it…"
            }
        )

        val reasonStartMs = System.currentTimeMillis()
        var spokeStreaming = false
        val res = try {
            backend.withinTurn(lease) { HybridJarvisBrain.processStreamingTurn(
                context = context,
                userText = trimmed,
                backend = backend,
                oneTaskOverride = oneTaskOverride
            ) { sentence, isFirst, isActionAck ->
                if (isFirst) {
                    JarvisSessionManager.recordReasoningLatency(System.currentTimeMillis() - reasonStartMs)
                }
                if (callbacks.speakReply) {
                    spokeStreaming = true
                    if (isFirst) {
                        callbacks.onSpeak(sentence, isActionAck)
                    } else {
                        callbacks.onEnqueueSpeak(sentence, isActionAck)
                    }
                }
            } }
        } catch (t: Throwable) {
            lease.let { ExecutionControlGate.finishBlocked(it, t.javaClass.simpleName) }
            throw t
        }

        if (!spokeStreaming) {
            JarvisSessionManager.recordReasoningLatency(System.currentTimeMillis() - reasonStartMs)
        }

        if (res.handled) {
            lease.let { ExecutionControlGate.finishCompleted(it, res.providerUsed) }
            ActivityJournal.record(context, res.providerUsed, trimmed)
            lastAssistantReply = res.spokenReply
            JarvisContextMemory.recordTurn(trimmed, res.spokenReply, res.providerUsed)
            if (res.richCard != null) {
                McpState.recordRichExchange(trimmed, res.richCard, source = source)
            } else {
                McpState.recordLocalExchange(trimmed, res.spokenReply, source = source)
            }
            callbacks.onStateUpdated()
            if (callbacks.speakReply && !spokeStreaming && res.spokenReply.isNotBlank()) {
                callbacks.onSpeak(res.spokenReply, HybridJarvisBrain.isShortActionAck(res.spokenReply))
            } else if (!callbacks.speakReply) {
                McpState.setOrbState(VoiceOrbState.IDLE)
            }
            return
        }

        if (jarvisLive && FastRoute.online(context) && oneTaskOverride == OneTaskModelOverride.AUTO) {
            lease.let { ExecutionControlGate.selectRoute(it, ExecutionRoute.ANTIGEM_MCP) }
            val seqBefore = McpState.currentReplySeq()
            McpState.enqueueUserMessage(text = trimmed, source = source)
            McpState.setCaption("Working with AntiGem…")
            lease.let { ExecutionControlGate.finishCompleted(it, "fallback_antigem") }
            callbacks.onWaitForMcpReply(seqBefore)
            return
        }

        lease.let { ExecutionControlGate.finishBlocked(it, "unhandled") }
        delay(20L)
        val fallbackMsg = QwenLocalHub.friendlySetupHint(context, hindi = hindi)
        McpState.setOrbState(VoiceOrbState.IDLE)
        emitReply(trimmed, fallbackMsg, source, fastSpeech = true, callbacks = callbacks)
    }

    private fun emitReply(
        userText: String,
        reply: String,
        source: String,
        fastSpeech: Boolean,
        callbacks: Callbacks
    ) {
        lastAssistantReply = reply
        McpState.recordLocalExchange(userText, reply, source = source)
        McpState.setCaption(reply)
        if (callbacks.speakReply) {
            callbacks.onSpeak(reply, fastSpeech)
        } else {
            McpState.setOrbState(VoiceOrbState.IDLE)
        }
    }
}
