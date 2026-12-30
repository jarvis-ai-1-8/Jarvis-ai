package ai.skydive.agent.core

import android.content.Context

object JarvisPolicy {
    private const val name = "(?:jarvis(?:[- ]?ai)?|जार्विस|deep ?dive|skydive)"
    private const val exit = "(?:close|quit|exit|end|stop|bye|good ?bye|shut ?down|turn off|band karo|band kar do|बंद करो|बंद कर दो)"
    private val quit = Regex("""(?:(?:hey |please |can you |could you ){0,3}(?:$exit (?:the )?$name(?: app)?|$name (?:please )?(?:ko )?$exit(?: yourself)?|$name (?:ko )?बंद कर दो))(?: please)?""")
    private val farewell = Regex("""(?:(?:hey|please|अब|ab|चलो|chalo) )*(?:$name (?:को |ko )?)?(?:good ?night|good ?bye|bye|see you next time|sleep|go to sleep|quit|shut ?down|switch off|turn off|बंद हो जाओ|बंद कर दो|बंद करो|बंद हो जाओ अब|ऑफ कर दो|off kar do|band ho jao|band kar do|सो जाओ|सोने चलते हैं|मैं सोने जा रहा हूँ|मैं सोने जा रहा हूं|sone chalte hain|so jao|अलविदा|शुभ ?रात्रि|गुड नाइट|गुड बाय|मिलते हैं (?:फिर|next time|नेक्स्ट टाइम))(?: (?:$name|please|अब|ab))?""")
    // Whole utterances only. Quoted text, a named third-party app and negated commands
    // must never close the assistant just because they contain "quit" or "बंद".
    private val endConversation = Regex(
        """(?:(?:ok(?:ay)?|ओके|ठीक है|अच्छा|चलो|chalo|ab|अब|please|hey|$name) )*(?:quit it|exit now|quit now|close yourself|shut yourself down|end (?:this |the )?session|(?:end|एंड|बंद|band|ऑफ|off) (?:हो जाओ|हो जावो|ho jao|ho jaao|hojao)|(?:हम |hum )?(?:कल|kal) (?:फिर |phir )?(?:बात करेंगे|बात करते हैं|baat karenge|bat karenge|baat karte hain)|(?:we['’]ll |we will |let['’]s )?talk (?:to you )?tomorrow|see you tomorrow|कल मिलते हैं|kal milte hain|(?:stop|close|quit|shut down) (?:the )?(?:$name )?(?:mcp )?server|(?:सर्वर|server) (?:बंद कर दो|बंद करो|band kar do|band karo))(?: (?:$name|please|अब|ab|ok(?:ay)?|ओके|bye|गुड नाइट))*"""
    )
    fun exits(input: String): Boolean {
        val clean = input.lowercase().replace("जारविस","जार्विस").replace("जार्विस को","जार्विस ko").replace(Regex("""[,.?!।\s]+"""), " ").trim()
        return Regex("""(?:please |अब |ab )?(?:$name )?(?:पूरी |puri |poori |the whole |the )?(?:app|application|ऐप|एप|ऐप्लिकेशन)(?: को| ko)? (?:quit(?: कर दो| karo| kar do)?|सो जाओ|so jao|बंद हो जाओ|बंद कर दो|बंद करो|band kar do|band ho jao|shut down|go to sleep)""").matches(clean) ||
            Regex("""(?:please )?(?:quit|close|shut down|exit) (?:the )?(?:whole |entire )?(?:$name )?(?:application|app)(?: completely)?""").matches(clean) ||
            clean in setOf("quit and go home","quit and go to homepage","quit and go to the home screen","क्विट","क्विट कर दो","quit kar do","क्विट करके होम पेज पे चले जाओ") ||
            quit.matches(clean) || farewell.matches(clean) || endConversation.matches(clean) ||
            Regex("""(?:अब |ab )?(?:बंद कर दो|बंद करो|ऑफ कर दो|band kar do|turn off|shut down) $name(?: को| ko)?""").matches(clean) ||
            Regex("""(?:चलो |chalo )?(?:अब |ab )?(?:सोने चलते हैं|sone chalte hain|good ?bye|good ?night|गुड बाय) (?:बंद कर दो $name को|$name को बंद कर दो|मिलते हैं नेक्स्ट टाइम|good ?bye|good ?night)""").matches(clean)
    }

    @Volatile var sleeping = false
        private set
    @Volatile private var pendingCloseServer: Runnable? = null
    private val mainHandler by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }

    fun restore(context: Context) {
        sleeping = context.getSharedPreferences("jarvis_session",0).getBoolean("asleep",false)
    }
    fun asleep(context: Context) = sleeping || context.getSharedPreferences("jarvis_session",0).getBoolean("asleep",false)
    fun wake(context: Context) {
        pendingCloseServer?.let { mainHandler.removeCallbacks(it); pendingCloseServer = null }
        val wasAsleep = asleep(context)
        if (!wasAsleep) return
        context.getSharedPreferences("jarvis_session",0).edit().putBoolean("asleep",false).apply()
        sleeping = false
        ai.skydive.agent.control.ExecutionControlGate.resetForSession()
        ai.skydive.agent.service.McpState.setMode(AgentPrefs.getMode(context))
        val awaken = Runnable {
            runCatching { ai.skydive.agent.accessibility.SkydiveAccessibilityService.instance?.setDormant(false) }
        }
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) awaken.run()
        else mainHandler.post(awaken)
    }

    fun deviceCommand(context: Context, input: String): String? {
        val text = input.lowercase().trim().trimEnd('.', '!', '?', '।')
        if (ai.skydive.agent.automation.PlaybackControl.closeVideo(text)) {
            val svc = ai.skydive.agent.accessibility.SkydiveAccessibilityService.instance ?: return "Enable Screen Control first."
            if (sleeping || ai.skydive.agent.service.McpState.mode.value != AgentMode.ACT ||
                !AutomationSettings.isEnabled(context,AutomationFeature.SCREEN_CONTROL)) return "Enable Screen Control and Act mode first."
            return svc.closePlayback(text)
        }
        val power = Regex("""(?:(?:turn|switch|power) off (?:my |the )?phone|(?:power|shut) down (?:my |the )?phone|(?:phone|फोन|मोबाइल) (?:को |ko )?(?:off kar do|off करो|ऑफ करो|बंद करो|band kar do|बंद कर दो|ऑफ कर दो))""").matches(text)
        val target = Regex("""(?:close|quit|exit) (.{1,50})""").matchEntire(text)?.groupValues?.get(1)
            ?: Regex("""(.{1,50}?) (?:को |ko )?(?:बंद करो|बंद कर दो|quit kar do|band kar do|band karo)""").matchEntire(text)?.groupValues?.get(1)
        if (!power && target == null) return null
        val svc = ai.skydive.agent.accessibility.SkydiveAccessibilityService.instance ?: return "Enable Screen Control first."
        if (power) return if (svc.performGlobal("power_dialog").ok) "Choose Power off in the phone menu." else "I couldn't open the power menu."
        val pkg = ai.skydive.agent.accessibility.SkydiveAccessibilityService.foregroundPackage()
        if (pkg.isBlank() || protected(context,pkg)) return "I can't control this screen."
        val label = runCatching { context.packageManager.getApplicationLabel(context.packageManager.getApplicationInfo(pkg,0)).toString().lowercase() }.getOrNull()
        val aliases = when (pkg) {
            "com.instagram.android" -> setOf("insta","instagram","इंस्टाग्राम")
            "com.whatsapp" -> setOf("whatsapp","व्हाट्सएप","व्हाट्सऐप")
            else -> emptySet()
        }
        if (target !in aliases && target != label && target != pkg && target !in setOf("this app","this","इस ऐप","इसको")) return null
        return if (svc.performGlobal("home").ok) "Returning home." else "I couldn't return home."
    }

    private val financial = Regex("""bank|बैंक|बैंकिंग|wallet|paypal|paytm|phonepe|googlepay|gpay|tez\.app|esewa|khalti|fonepay|connectips|authenticator|password|bitwarden|1password|keepass|vault|private space|securefolder|upiapp|mobilemoney|google pay|com\.google\.android\.apps\.nbu\.paisa""")
    fun protected(context: Context, pkg: String, label: String = ""): Boolean {
        if (pkg == context.packageName) return false
        if (context.getSharedPreferences("private_apps", 0).getBoolean(pkg, false)) return true
        if (financial.containsMatchIn("$pkg $label".lowercase())) return true
        if (pkg.isBlank() || label.isNotBlank()) return false
        val title = runCatching {
            val pm = context.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
        }.getOrDefault("")
        return financial.containsMatchIn(title.lowercase())
    }

    fun protectCommand(context: Context, input: String): String? {
        if (!input.startsWith("protect app ", true)) return null
        val label = input.substringAfter(' ').substringAfter(' ').trim()
        val match = context.packageManager.queryIntentActivities(
            android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_LAUNCHER), 0
        ).distinctBy { it.activityInfo.packageName }.singleOrNull {
            it.loadLabel(context.packageManager).toString().equals(label, true) || it.activityInfo.packageName == label
        } ?: return "Give me the exact app name or package to protect."
        if (match.activityInfo.packageName == context.packageName) return "Choose another app."
        context.getSharedPreferences("private_apps", 0).edit().putBoolean(match.activityInfo.packageName, true).apply()
        return "Screen control is blocked for ${match.loadLabel(context.packageManager)}."
    }

    fun exit(context: Context, goHome: Boolean = false) {
        val app = context.applicationContext
        synchronized(this) {
            if (sleeping) return
            sleeping = true
        }
        app.getSharedPreferences("jarvis_session",0).edit().putBoolean("asleep",true).apply()
        val state = ai.skydive.agent.service.McpState
        val notifyListener = state.activeListenerCount.value > 0
        state.setRunning(false)
        ai.skydive.agent.brain.ContinuousTaskController.cancel("exit")
        ai.skydive.agent.brain.JarvisCommandRouter.stopPreview()
        ai.skydive.agent.brain.JarvisCommandRouter.voiceRevision.incrementAndGet()
        val shutdown = Runnable {
            // Closing a socket before the long poll writes jarvis_sleep makes the Mac retry forever.
            val closeServer = Runnable {
                pendingCloseServer = null
                if (sleeping) runCatching { app.stopService(android.content.Intent(app, ai.skydive.agent.service.McpService::class.java)) }
            }
            pendingCloseServer?.let { mainHandler.removeCallbacks(it) }
            if (notifyListener) {
                pendingCloseServer = closeServer
                mainHandler.postDelayed(closeServer, 300L)
            } else {
                closeServer.run()
            }
            ai.skydive.agent.automation.PlaybackControl.stopNow()
            if (goHome && !app.getSystemService(android.app.KeyguardManager::class.java).isDeviceLocked) {
                runCatching { ai.skydive.agent.accessibility.SkydiveAccessibilityService.instance
                    ?.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME) }
            }
            ai.skydive.agent.education.VisualLessonState.dismiss()
            ai.skydive.agent.overlay.OverlayService.stop(app)
            runCatching { ai.skydive.agent.accessibility.SkydiveAccessibilityService.instance?.setDormant(true) }
            ai.skydive.agent.vision.LiveScreenMemoryEngine.clearForSleep()
            ai.skydive.agent.brain.VisualKnowledge.stopBackground()
            ai.skydive.agent.brain.HybridJarvisBrain.cancelActiveTurn()
            ai.skydive.agent.brain.LocalModelManager.cancelDownload()
            ai.skydive.agent.brain.OnDeviceLiteRtBrain.unload()
            ai.skydive.agent.control.ExecutionControlGate.resetForSession()
            state.clearConfirmation()
            state.stopAllSpeechAndHud()
            (app as? ai.skydive.agent.SkydiveApplication)?.endJarvisSession()
            state.setLiveCall(false)
            state.clearChatTimeline()
            state.clearHoloDossier()
            state.clearCursor()
            state.setCaption("")
            ai.skydive.agent.brain.HybridJarvisBrain.clearHistory()
            ai.skydive.agent.brain.JarvisContextMemory.clear()
            ai.skydive.agent.brain.InboxReview.clear()
            ai.skydive.agent.capabilities.ImportantContacts.clear()
            app.getSystemService(android.app.ActivityManager::class.java).appTasks.forEach { task ->
                runCatching { task.finishAndRemoveTask() }
            }
        }
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) shutdown.run()
        else android.os.Handler(android.os.Looper.getMainLooper()).postAtFrontOfQueue(shutdown)
    }
}
