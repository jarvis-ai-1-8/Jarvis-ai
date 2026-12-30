package ai.skydive.agent

import ai.skydive.agent.accessibility.SkydiveAccessibilityService as Screen
import ai.skydive.agent.automation.ScreenVoice
import ai.skydive.agent.control.ExecutionControlGate
import ai.skydive.agent.control.ExecutionOwner
import ai.skydive.agent.voice.LaunchAudioProtection
import ai.skydive.agent.voice.VoiceDrain
import android.app.Activity
import android.app.Instrumentation
import android.app.UiAutomation
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Bundle
import android.os.SystemClock
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import ai.skydive.agent.service.McpState
import kotlin.math.PI
import kotlin.math.sin

/** Run one explicit module with am instrument -w -e module 1 ai.skydive.agent.test/ai.skydive.agent.DeviceProbe. */
class DeviceProbe : Instrumentation() {
    private var module = ""

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        module = arguments?.getString("module").orEmpty()
        start()
    }

    override fun onStart() {
        val result = Bundle()
        val code = try {
            val measurement = when (module) {
                "1" -> playbackAcrossLaunch()
                "2" -> windowSwitchGate()
                "3" -> visionDigestAndOverlayProbe()
                "5" -> nonDegenerateTapPathProbe()
                "6" -> mistakeRulePrefsReloadProbe()
                "7" -> clockNavigation()
                "8" -> documentsNavigation()
                else -> error("Unknown module '$module'")
            }
            result.putString(REPORT_KEY_STREAMRESULT, "\nPASS module=$module $measurement\n")
            Activity.RESULT_OK
        } catch (failure: Throwable) {
            result.putString(REPORT_KEY_STREAMRESULT, "\nFAIL module=$module ${failure.stackTraceToString()}\n")
            Activity.RESULT_CANCELED
        }
        finish(code, result)
    }

    /** Run on a disposable emulator with Screen Control enabled. No timer is started. */
    private fun documentsNavigation():String=runBlocking {
        checkNotNull(getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES))
        val pkg="demo.filemanager"
        McpState.setMode(ai.skydive.agent.core.AgentMode.ACT)
        check(ai.skydive.agent.core.AutomationSettings.setEnabled(targetContext,ai.skydive.agent.core.AutomationFeature.SCREEN_CONTROL,true))
        val backend=ai.skydive.agent.agent.PhoneAgentBackend(targetContext)
        val times=mutableListOf<Long>()
        for (phrase in listOf("document ko click karo","डॉक्यूमेंट फ़ोल्डर को ओपन करो","जो डॉक्यूमेंट फोल्डर है उसको ओपन करो")) {
            targetContext.startActivity(Intent().setClassName(pkg,"demo.filemanager.Files").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            withTimeout(12000) {
                while(Screen.instance==null || Screen.foregroundPackage()!=pkg ||
                    Screen.instance?.captureUiTree(220)?.nodes?.none { it.label=="Documents" }!=false) delay(100)
            }
            val svc=checkNotNull(Screen.instance)
            val started=SystemClock.elapsedRealtime()
            val cmd=checkNotNull(ScreenVoice.parse(phrase,pkg))
            val result=ScreenVoice.run(cmd,pkg,backend) { Screen.foregroundPackage()==pkg }
            check(withTimeoutOrNull(2500) {
                while(svc.captureUiTree(220,updateActionCache=false).nodes.none { it.label=="Opened Documents" }) delay(40)
                true
            }==true) { "No documents screen after $phrase ($result)" }
            times.add(SystemClock.elapsedRealtime()-started)
        }
        "Documents callbacks verified, elapsedMs=$times"
    }

    private fun clockNavigation(): String = runBlocking {
        checkNotNull(getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES))
        val pkg = "com.google.android.deskclock"
        val intent = checkNotNull(targetContext.packageManager.getLaunchIntentForPackage(pkg))
        targetContext.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        withTimeout(16000) {
            while (Screen.instance==null || Screen.foregroundPackage()!=pkg) delay(100)
        }
        val svc=checkNotNull(Screen.instance)
        check(McpState.mode.value==ai.skydive.agent.core.AgentMode.ACT)
        val backend=ai.skydive.agent.agent.PhoneAgentBackend(targetContext)
        val start=SystemClock.elapsedRealtime()
        for (name in listOf("Stopwatch","Timer","Clock")) {
            val command=checkNotNull(ScreenVoice.parse("$name पर क्लिक करो",pkg))
            val outcome=ScreenVoice.run(command,pkg,backend) { Screen.foregroundPackage()==pkg }
            val selected=withTimeoutOrNull(2200) {
                while (svc.captureUiTree(220,updateActionCache=false).nodes.none {
                    it.selected && it.label.substringBefore(',').equals(name,true)
                }) delay(80)
                true
            }
            check(selected==true) { "$name not selected ($outcome)" }
        }
        "selected=Stopwatch,Timer,Clock elapsedMs="+(SystemClock.elapsedRealtime()-start)
    }

    private fun visionDigestAndOverlayProbe(): String {
        val tree = ai.skydive.agent.accessibility.UiTreeSnapshot(
            epochId = 1L,
            foregroundPackage = "com.google.android.youtube",
            screenWidth = 1080,
            screenHeight = 2400,
            capturedAtMs = System.currentTimeMillis(),
            nodes = listOf(
                ai.skydive.agent.accessibility.UiNodeSnapshot(
                    id = "#P1",
                    label = "Notifications",
                    hint = "",
                    className = "ImageView",
                    viewIdResourceName = "com.google.android.youtube:id/notification_toggle_button",
                    leftPx = 880, topPx = 120, rightPx = 990, bottomPx = 220,
                    normCenterX = 0.86f, normCenterY = 0.08f,
                    clickable = true, editable = false, scrollable = false,
                    checked = false, focused = false, password = false, selected = true
                )
            )
        )
        val digest = ai.skydive.agent.accessibility.SkydiveAccessibilityService.buildCompactTreeString(tree)
        check(digest.contains("[TOP] #P1[btn] \"Notifications\" #notification_toggle_button (selected)")) {
            "Digest missing zone/full resId/state: $digest"
        }
        runBlocking {
            val event = async(start=CoroutineStart.UNDISPATCHED) {
                withTimeout(2000L) { McpState.cursorEvents.first { it.label=="Probe" } }
            }
            McpState.notifyCursorPoint(930f,160f,press=true,label="Probe")
            val received = event.await()
            check(received.press && received.xPx==930f && received.yPx==160f)
        }
        val a11yLive = ai.skydive.agent.accessibility.SkydiveAccessibilityService.instance != null
        return "digestOk=true fullResIdLen=27 cursorDelivery=true a11yLive=$a11yLive"
    }

    private fun nonDegenerateTapPathProbe(): String {
        val startNs = System.nanoTime()
        var minLen = Float.MAX_VALUE
        repeat(25) { i ->
            val p = ai.skydive.agent.accessibility.SkydiveAccessibilityService.buildNonDegenerateTapPath(
                100f + i * 10f,
                500f + i * 20f
            )
            val len = android.graphics.PathMeasure(p, false).length
            check(len >= 0.25f) { "Tap path $i degenerate: $len" }
            if (len < minLen) minLen = len
        }
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
        return "paths=25 minStrokeLenPx=${"%.3f".format(minLen)} elapsedMs=$elapsedMs strokeDurationMs=${ai.skydive.agent.accessibility.SkydiveAccessibilityService.TAP_STROKE_DURATION_MS}"
    }

    private fun mistakeRulePrefsReloadProbe(): String {
        val prefs = targetContext.getSharedPreferences(
            ai.skydive.agent.automation.MistakeRuleEngine.PREFS_NAME,
            android.content.Context.MODE_PRIVATE
        )
        val backup = prefs.getString(ai.skydive.agent.automation.MistakeRuleEngine.KEY_RULES_JSON, null)
        try {
            prefs.edit().clear().commit()
            ai.skydive.agent.automation.MistakeRuleEngine.init(targetContext)
            val pkg = "com.example.verify"
            val wrong = ai.skydive.agent.accessibility.UiNodeSnapshot(
                "#P1", "Shop", "", "View", "$pkg:id/wrong_promo_tab",
                500, 2200, 580, 2300, 0.50f, 0.94f, true, false, false, false, false, false
            )
            val right = ai.skydive.agent.accessibility.UiNodeSnapshot(
                "#P2", "Account", "", "View", "$pkg:id/account_tab",
                900, 2200, 990, 2300, 0.88f, 0.94f, true, false, false, false, false, false
            )
            val banner = ai.skydive.agent.accessibility.UiNodeSnapshot(
                "#P3", "Promo", "", "View", "$pkg:id/bad_banner",
                450, 400, 650, 520, 0.50f, 0.20f, true, false, false, false, false, false
            )
            ai.skydive.agent.automation.MistakeRuleEngine.recordUiAction(
                pkg, "tap", "open profile", "#P1", "Shop", "wrong_promo_tab", 0.50f, 0.94f, "h1", 1L
            )
            check(ai.skydive.agent.automation.MistakeRuleEngine.detectAndLearnCorrection(
                "नहीं, shop नहीं account_tab खोलो, ये गलती मत करो", pkg
            ) != null)
            ai.skydive.agent.automation.MistakeRuleEngine.recordUiAction(
                pkg, "tap", "dismiss", "#P3", "Promo", "bad_banner", 0.50f, 0.20f, "h2", 2L
            )
            check(ai.skydive.agent.automation.MistakeRuleEngine.detectAndLearnCorrection(
                "यह mistake दोबारा मत करना", pkg
            ) != null)
            // Reload straight from Android SharedPreferences to prove persistence
            ai.skydive.agent.automation.MistakeRuleEngine.init(targetContext)
            val wrongScore = ai.skydive.agent.automation.SemanticNodeScorer.scoreSemanticMatchForApp(pkg, "shop", wrong, 2400)
            val redirected = ai.skydive.agent.automation.SemanticNodeScorer.resolveEffectiveQuery(pkg, "open profile")
            val rightScore = ai.skydive.agent.automation.SemanticNodeScorer.scoreSemanticMatchForApp(pkg, redirected, right, 2400)
            val bannerScore = ai.skydive.agent.automation.SemanticNodeScorer.scoreSemanticMatchForApp(pkg, "Promo", banner, 2400)
            check(wrongScore <= -500) { "wrongScore=$wrongScore" }
            check(redirected == "account_tab") { "redirected=$redirected" }
            check(rightScore >= 220) { "rightScore=$rightScore" }
            check(bannerScore <= -500) { "bannerScore=$bannerScore" }
            return "prefsReload=true wrongScore=$wrongScore redirected=$redirected rightScore=$rightScore bannerScore=$bannerScore"
        } finally {
            if (backup == null) prefs.edit().clear().commit()
            else prefs.edit().putString(ai.skydive.agent.automation.MistakeRuleEngine.KEY_RULES_JSON, backup).commit()
            ai.skydive.agent.automation.MistakeRuleEngine.init(targetContext)
        }
    }

    private fun windowSwitchGate(): String {
        val gate = ExecutionControlGate
        val automation = checkNotNull(getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES))
        val pm = targetContext.packageManager
        val clock = listOf("com.google.android.deskclock", "com.android.deskclock")
            .firstOrNull { pm.getLaunchIntentForPackage(it) != null } ?: error("DeskClock unavailable")
        val apps = listOf("com.google.android.youtube", clock, "com.android.settings")
        fun open(pkg: String) {
            val intent = checkNotNull(pm.getLaunchIntentForPackage(pkg)) { "Missing launcher for $pkg" }
            targetContext.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            val end = SystemClock.elapsedRealtime() + 8_000L
            while (automation.rootInActiveWindow?.packageName?.toString() != pkg) {
                check(SystemClock.elapsedRealtime() < end) { "Did not reach $pkg" }
                SystemClock.sleep(80L)
            }
        }
        check(!gate.isUserPaused() && gate.activeOwner() == null && gate.unresolvedCount() == 0)
        for (pkg in apps) {
            val stale = checkNotNull(gate.beginRun(ExecutionOwner.MCP_TOOL))
            open(pkg)
            // Explicitly exercise the production interlock even without an enabled accessibility service.
            gate.noteHumanWindowSwitch()
            check(!gate.markAttempt(stale) && !gate.finishCompleted(stale)) { "Stale lease survived $pkg" }
            check(!gate.isUserPaused()) { "Window switch latched Pause at $pkg" }
            val fresh = checkNotNull(gate.beginRun(ExecutionOwner.MCP_TOOL)) { "New run blocked at $pkg" }
            check(gate.finishCompleted(fresh))
        }
        gate.pauseByUserTakeover()
        open(clock)
        gate.noteHumanWindowSwitch()
        check(gate.isUserPaused() && gate.beginRun(ExecutionOwner.MCP_TOOL) == null)
        check(!gate.resumeAfterUserConfirmation(false) && gate.isUserPaused())
        check(gate.resumeAfterUserConfirmation(true) && !gate.isUserPaused())
        check(gate.finishCompleted(checkNotNull(gate.beginRun(ExecutionOwner.MCP_TOOL))))
        return "apps=${apps.joinToString()} staleRejected=3 freshAccepted=3 explicitPausePreserved=true resumed=true"
    }

    /** Tests local PCM transport and the hardware head, not speech recognition or perceived audio quality. */
    private fun playbackAcrossLaunch(): String {
        val youtube = "com.google.android.youtube"
        val intent = checkNotNull(targetContext.packageManager.getLaunchIntentForPackage(youtube)) {
            "YouTube is not installed or has no launcher"
        }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val automation = checkNotNull(getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES))
        fun youtubeVisible() = automation.rootInActiveWindow?.packageName?.toString() == youtube
        check(!youtubeVisible()) { "Start from Home so the launch is a real app transition" }

        val rate = 24_000
        val format = AudioFormat.Builder().setSampleRate(rate)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()
        val minimum = AudioTrack.getMinBufferSize(rate, format.channelMask, format.encoding)
        check(minimum > 0) { "24 kHz mono PCM unsupported: $minimum" }
        // Generate a quiet, tapered signal entirely in memory. No microphone, files, or API requests.
        val pcm = ShortArray(rate * 5) { i ->
            val t = i.toDouble() / rate
            val envelope = minOf(i, rate * 5 - 1 - i, 240) / 240.0
            (850.0 * envelope * (0.65 + 0.3 * sin(2 * PI * 4 * t)) * sin(2 * PI * 220 * t)).toInt().toShort()
        }
        val track = AudioTrack.Builder().setAudioFormat(format)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setBufferSizeInBytes(maxOf(minimum * 4, 19_200))
            .setTransferMode(AudioTrack.MODE_STREAM).build()
        try {
            check(track.state == AudioTrack.STATE_INITIALIZED)
            var written = track.write(pcm, 0, pcm.size, AudioTrack.WRITE_NON_BLOCKING)
            check(written > 0) { "AudioTrack prefill failed: $written" }
            val start = SystemClock.elapsedRealtime()
            var lastAdvance = start
            var nextWindowCheck = start
            var lastHead = 0L
            var launchHead = -1L
            var visibleHead = -1L
            var maxGap = 0L
            var tailStart = 0L
            track.play()
            while (true) {
                if (written < pcm.size) {
                    val n = track.write(pcm, written, pcm.size - written, AudioTrack.WRITE_NON_BLOCKING)
                    check(n >= 0) { "AudioTrack write error $n" }
                    written += n
                }
                val now = SystemClock.elapsedRealtime()
                val head = track.playbackHeadPosition.toLong() and 0xffffffffL
                check(now - start < 12_000L) { "Drain timeout, head=$head written=$written" }
                check(head >= lastHead) { "Playback head reset from $lastHead to $head" }
                check(head >= pcm.size || now - lastAdvance < 1_000L) {
                    "Playback stalled for over a second, head=$head written=$written"
                }
                if (head > lastHead) {
                    maxGap = maxOf(maxGap, now - lastAdvance)
                    lastAdvance = now
                    lastHead = head
                }
                if (launchHead < 0 && head >= rate / 4) {
                    launchHead = head
                    LaunchAudioProtection.arm()
                    check(LaunchAudioProtection.suppressInterruption())
                    targetContext.startActivity(intent)
                } else if (launchHead >= 0 && visibleHead < 0 && now >= nextWindowCheck) {
                    if (youtubeVisible()) visibleHead = track.playbackHeadPosition.toLong() and 0xffffffffL
                    nextWindowCheck = now + 100L
                }
                val pendingBytes = (pcm.size - written) * 2L
                if (head >= pcm.size && tailStart == 0L) tailStart = now
                if (VoiceDrain.canDrain(pendingBytes, written.toLong(), head, tailStart > 0 && now - tailStart >= 100L)) break
                SystemClock.sleep(6L)
            }
            check(launchHead > 0 && visibleHead in launchHead until lastHead) {
                "YouTube did not become foreground during playback, launch=$launchHead visible=$visibleHead end=$lastHead"
            }
            check(lastHead >= pcm.size && written == pcm.size) { "Incomplete playback: $lastHead/$written" }
            val underruns = track.underrunCount
            track.stop()
            track.flush()
            return "rate=$rate frames=$written launchHead=$launchHead visibleHead=$visibleHead " +
                "finalHead=$lastHead maxObservedAdvanceGapMs=$maxGap underruns=$underruns elapsedMs=${SystemClock.elapsedRealtime() - start}"
        } finally {
            track.release()
        }
    }
}
