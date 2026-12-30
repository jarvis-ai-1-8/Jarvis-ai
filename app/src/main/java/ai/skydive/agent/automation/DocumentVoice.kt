package ai.skydive.agent.automation

import ai.skydive.agent.accessibility.SkydiveAccessibilityService as Screen
import ai.skydive.agent.control.ExecutionControlGate as Gate
import ai.skydive.agent.control.ExecutionOwner
import kotlinx.coroutines.delay

/** Scope document commands to file browsers. Never interpret arbitrary screen text as an order. */
internal object DocumentVoice {
    private val browsers = setOf(
        "com.google.android.documentsui","com.android.documentsui","com.google.android.apps.nbu.files",
        "com.sec.android.app.myfiles","com.mi.android.globalFileexplorer","com.android.fileexplorer",
        "com.coloros.filemanager","com.oplus.filemanager","com.oneplus.filemanager","com.vivo.filemanager",
        "com.android.filemanager","com.huawei.hidisk","com.transsion.filemanager","com.asus.filemanager",
        "com.google.android.apps.docs","com.motorola.filemanager","com.realme.filemanager"
    )
    private val forward = Regex("""^(?:please )?(?:open|show|click|tap|ओपन|क्लिक|खोलो)(?: on)? (?:the |my |a |मेरी |मेरे )?(.+)$""")
    private val reverse = Regex("""^(.+?) (?:को |पर |पे |ko |pe |par )?(?:open|click|tap|ओपन|क्लिक|टैप|खोल|खोलो|kholo|khol)(?: कर दो| करो| करदो| दो| karo| kar do| kardo| do)?$""")
    private val avoid = Regex("""(?:^| )(?:not|don't|don’t|never|mat|nahi|नहीं|मत|और|फिर|then|and|delete|remove|share|send|rename|install|upload|move|copy|trash|डिलीट|भेजो|हटाओ|cancel|allow|confirm|save|ok|password|pin|otp|pay)(?: |$)""")
    private val categories = setOf("document","documents","document file","document files","documents file","documents files","documents folder","document section","documents section","डाक्यूमेंट्स","डॉक्यूमेंट्स फाइल","डॉक्यूमेंट्स फ़ाइल","डॉक्यूमेंट्स file","डॉक्यूमेंट्स ऑप्शन","डॉक्यूमेंट ऑप्शन","document folder","दस्तावेज़","दस्तावेज","डॉक्यूमेंट","डॉक्यूमेंट्स","डॉक्युमेंट","डॉक्यूमेंट फाइल","डॉक्यूमेंट फ़ाइल","डॉक्यूमेंट file","document फाइल","document फ़ाइल","documents and other","documents & other","documents & other files")
    private val ext = Regex("""\.(?:pdf|docx?|xlsx?|pptx?|txt|odt|csv|rtf|epub)$""")
    private val count = Regex("""(?:\s*[,•·:]\s*|\s+)\(?[0-9०-९,]+\)?(?:\s+(?:items?|files?|फ़ाइलें|फाइलें))?$""")
    private val metadata = Regex("""(?i)\s*(?:[,•·]\s*|\s+)(?:\d+(?:[.,]\d+)?\s*(?:kb|mb|gb|bytes|files?|items?|फ़ाइलें|फाइलें)|folder|button|pdf document)(?:[ ,•·].*)?$""")
    private fun clean(s:String) = s.lowercase().trim().replace(Regex("""\s+""")," ")
    private val bookWord=Regex("""(?:^| )(?:books?|ebook|किताब|बुक|kitab|kitaab)(?: |$)""")
    private val numbered=Regex("""\s*\([0-9]+\)(?=\.(?:pdf|epub)$)""")
    private val separator=Regex("""[^\p{L}\p{M}\p{N}]+""")
    private fun tokens(s:String)=s.lowercase().replace("एंटरप्रेन्योर","entrepreneur").replace("एंटरप्रेन्यूर","entrepreneur").replace("एंटरप्रेन्योरशिप","entrepreneurship").replace("माइंड","mind").replace(separator," ").trim().split(" ")
        .filter { it.isNotBlank() && it !in setOf("the","a","an","of","and","book","pdf","epub","वाली","वाला","wali","wala") }
    fun bookKey(raw:String):String? {
        val name=clean(raw).replace(metadata,"").trim()
        if(!name.endsWith(".pdf") && !name.endsWith(".epub")) return null
        return name
    }
    fun original(name:String)=name.replace(numbered,"").trim()
    private fun bookRank(cmd:ScreenVoice.Document,raw:String):Int {
        val name=bookKey(raw) ?: return 0
        val title=tokens(original(name))
        val query=tokens(cmd.name)
        if(query.isEmpty()) {
            val spoken=tokens(cmd.reference).toSet()
            return if(title.take(2).size==2 && title.take(2).all { it in spoken }) 1 else 0
        }
        if(title==query) return 3
        if(query.any { it.length>=3 } && title.windowed(query.size).any { it==query }) return 2
        // Cross-script / partial spoken book title matching via unified ScreenTargetResolver
        val score = ai.skydive.agent.screen.ScreenTargetResolver.scoreFileMatch(
            query.joinToString(" "), query, original(name)
        )
        return when {
            score >= 90 -> 3
            score >= 86 -> 2
            score >= 82 -> 1
            else -> 0
        }
    }
    // Canonicalize only a complete category command. Never rewrite a user filename.
    private val documentToken=Regex("""(?:documents?|ड[ॉा]क्?य[ुू]मेंट्स?|ड[ॉा]क्?य[ुू]मेंट|दस्तावेज़?)""")
    private val categoryOrder=Regex("""^(?:(?:please|प्लीज|प्लीज़|जरा|ज़रा) )?(?:(?:जो|jo) )?(?:document)(?: (?:वाला|वाले|वाली|wala|wale|wali))?(?: (?:folder|फोल्डर|फ़ोल्डर|button|बटन|option|ऑप्शन|section|सेक्शन))?(?: (?:है|hai))?(?: (?:उसको|उसे|isko|usko|use|इसको|इसे|को|पर|पे|ko|pe|par))? (?:open|ओपन|खोलो|खोल|खोलना|kholo|khol|click|क्लिक|tap|टैप|press|दबाओ)(?: (?:कर दो|करदो|करो|दो|karo|kar do|kardo|do|दीजिए))?$""")
    private val listLead=Regex("""^(?:जो |jo )?(?:(?:files?|music|audio|photos?|videos?|फाइल|फ़ाइल|म्यूजिक|म्यूज़िक|फोटो|वीडियो) ){1,6}(?:वगैरह|वगेरा|wagairah|etc) (?=जो |jo )""")
    private fun categoryCommand(text:String):Boolean {
        val normalized=clean(text.replace(',', ' ')).replaceFirst(listLead,"")
            .split(" ").joinToString(" ") { if(documentToken.matches(it)) "document" else it }
        return categoryOrder.matches(normalized)
    }
    private val leadingCount=Regex("""^[0-9०-९,]+\s+""")
    private val roleSuffix=Regex("""(?:[, ]+)(?:button|folder|बटन|फोल्डर|फ़ोल्डर)$""")
    private val mediaNames=listOf(
        setOf("videos","video","वीडियो","वीडियोज","वीडियोज़","विडियो"),
        setOf("photos","photo","images","image","pictures","फोटो","फ़ोटो","तस्वीरें"),
        setOf("audio","music","ऑडियो","म्यूजिक","म्यूज़िक"),
        setOf("downloads","download","डाउनलोड","डाउनलोड्स","डॉउनलोड"),
        setOf("archives","archive","आर्काइव"),
        setOf("apks","apk","एपीके")
    )
    private fun mediaName(value:String)=mediaNames.firstOrNull { value in it }?.first()
    private val mediaRole=Regex("""(?: (?:वाला|वाले|वाली|wala|wale))? (?:folder|फोल्डर|फ़ोल्डर|tab|button|option|icon|टैब|बटन|ऑप्शन|आइकन)$""")
    private val spokenRole=Regex("""(?: (?:वाले|वाला|वाली|wala|wale|ka|का))? (?:option|ऑप्शन|विकल्प|icon|आइकन|button|बटन|folder|फोल्डर|फ़ोल्डर|section|सेक्शन|file|फाइल|फ़ाइल)$""")
    private fun categoryPhrase(text:String):Boolean {
        val cleanText=clean(text.replace(',', ' ')).removeSuffix(" please").removeSuffix(" प्लीज")
            .removePrefix("please ").removePrefix("प्लीज ").removePrefix("प्लीज़ ")
        if(avoid.containsMatchIn(cleanText)) return false
        val words=(forward.matchEntire(cleanText) ?: reverse.matchEntire(cleanText))?.groupValues?.get(1)
            ?.removeSuffix(" pe")?.removeSuffix(" पर")?.removeSuffix(" पे")?.trim() ?: return false
        val base=words.replace(spokenRole,"").replace(spokenRole,"").trim()
        return documentToken.matches(base) || base in categories
    }

    // Match only a recognizable category grid, not an arbitrary filename in a list.
    fun gridLabel(raw:String):String? {
        val name=clean(raw.substringBefore('\n')).replace(roleSuffix,"").replace(leadingCount,"").replace(count,"").trim()
        return when {
            documentToken.matches(name) || name in categories -> "documents"
            name in setOf("apps","all files","sd card") -> name
            else -> mediaName(name)
        }
    }
    fun gridTarget(cmd:ScreenVoice.Document):String? =
        if(cmd.category) "documents" else if(cmd.folder) mediaName(cmd.name) else null

    fun parse(text:String,pkg:String):ScreenVoice.Document? {
        if(pkg !in browsers && !pkg.lowercase().contains("filemanager") && !pkg.endsWith(".myfiles")) return null
        if(categoryCommand(text) || categoryPhrase(text)) return ScreenVoice.Document("documents",true)
        val normalized=text.replace("किताब को खोल दो","किताब को खोलो").replace("बुक को ओपन कर दो","बुक को ओपन करो").replace("document folder","documents").replace("documents folder","documents")
            .replace("डॉक्यूमेंट फोल्डर","documents").replace("डॉक्यूमेंट्स फोल्डर","documents")
            .replace("डॉक्यूमेंट folder","documents").replace("डॉक्यूमेंट्स folder","documents")
            .replace("document वाला folder","documents").replace("documents वाला folder","documents")
        val words = (forward.matchEntire(normalized) ?: reverse.matchEntire(normalized))?.groupValues?.get(1)
            ?.removeSuffix(" button")?.removeSuffix(" option")?.removeSuffix(" वाला")?.removeSuffix(" पर")?.removeSuffix(" पे")?.trim() ?: return null
        if(words in setOf("यहाँ","यहां","यहाँ पर","यहां पर","the marked point","that one","उसमें","इसमें","उस","this one","on this","show numbers")) return null
        if(!avoid.containsMatchIn(text)) {
            val media=words.replace(mediaRole,"")
            if(mediaName(media)!=null) return ScreenVoice.Document(media,false,folder=true)
        }
        if(bookWord.containsMatchIn(words) && !avoid.containsMatchIn(text)) {
            val title=words.replace(bookWord," ").trim().removePrefix("the ").trim()
            val ref=title in setOf("","the","this","that","that one","same","वही","वो","उस","यह","ये","वह","wo","wahi","is","us")
            return ScreenVoice.Document(if(ref) "" else title,false,book=true)
        }
        if(words in categories) return ScreenVoice.Document("documents",true)
        if(avoid.containsMatchIn(text) || words in setOf("settings","about","back","home","it","this","here","there","files","file","my files","search","paste","more options","menu","open","select","options","new folder","add","recent apps","camera","play store")) return null
        val folderName=words.removePrefix("folder named ").removePrefix("folder ")
            .removeSuffix(" folder").removeSuffix(" फोल्डर").removeSuffix(" फ़ोल्डर")
            .removeSuffix(" वाला").removeSuffix(" वाले").trim()
        if(folderName!=words && folderName.length in 1..100 && '/' !in folderName && !folderName.endsWith(".apk")) {
            if(folderName in categories || documentToken.matches(folderName)) return ScreenVoice.Document("documents",true)
            return ScreenVoice.Document(folderName,false,folder=true)
        }
        val name = words.removePrefix("file named ").removePrefix("document named ").removeSuffix(" file")
            .removeSuffix(" फाइल").removeSuffix(" फ़ाइल").removeSuffix(" document").trim().trim('"','“','”')
            .replace(Regex(""" (?:dot |डॉट )?(pdf|docx|xlsx|pptx|txt|csv|पीडीएफ)$""")) { "."+it.groupValues[1].replace("पीडीएफ","pdf") }
        val explicit = words!=name || ext.containsMatchIn(name) || words in setOf("downloads","download","recent","recents","images","pictures","videos","audio","internal storage","डॉउनलोड","डाउनलोड")
        // Leave plain app launch requests and global commands to their normal routers.
        if (!explicit && !Regex("""(?:^| )(?:click|tap|क्लिक|टैप)(?: |$)""").containsMatchIn(text)) return null
        if(name.length !in 1..180 || '/' in name || name.endsWith(".apk") || name.startsWith("open ")) return null
        return ScreenVoice.Document(name,false)
    }

    fun rank(cmd:ScreenVoice.Document,raw:String):Int {
        if(cmd.book) return bookRank(cmd,raw)
        val first = clean(raw.substringBefore('\n'))
        val title = first.replace(metadata,"").trim()
        if(cmd.category) {
            val category=first.replace(roleSuffix,"").replace(leadingCount,"").replace(count,"").trim()
            return if(category in categories || documentToken.matches(category)) 3 else 0
        }
        if(cmd.folder) {
            if(first==cmd.name) return 3
            val base=first.replace(roleSuffix,"").replace(leadingCount,"").replace(count,"").trim()
            if(base==cmd.name) return 3
            val group=mediaName(cmd.name)
            return if(group!=null && group==mediaName(base)) 2 else 0
        }
        if(first==cmd.name || title==cmd.name) return 3
        val head = title.substringBefore(", ").trim()
        if(ext.containsMatchIn(head) && head==cmd.name) return 3
        if(!ext.containsMatchIn(cmd.name) && ext.containsMatchIn(head) && head.replace(ext,"")==cmd.name) return 2
        return 0
    }

    suspend fun run(svc:Screen,pkg:String,cmd:ScreenVoice.Document,valid:()->Boolean):String {
        val lease=Gate.beginRun(ExecutionOwner.VOICE_TASK) ?: return "Another phone action is still running."
        val takeover=Screen.takeoverEpoch()
        var applied=false
        try {
            fun current() = valid() && Screen.takeoverEpoch()==takeover && Gate.ownsTurn(lease)
            val folder=cmd.category || cmd.folder
            val title=if(cmd.category) "Documents" else cmd.name.replaceFirstChar { it.uppercase() }
            fun observe():String {
                val tree=runCatching { svc.captureUiTree(220,updateActionCache=false) }.getOrNull() ?: return "unknown"
                if(tree.foregroundPackage!=pkg || tree.nodes.any { it.password && it.focused }) return "unknown"
                val controls=tree.nodes.filter { !it.password && !it.editable && it.topPx>=0 }
                val back=controls.any { it.centerY<tree.screenHeight*.16f &&
                    (it.label.lowercase() in setOf("back","navigate up","go back","वापस","पीछे") ||
                        it.viewIdResourceName.substringAfterLast('/') in setOf("up","back","back_button","navigate_up")) }
                val grid=controls.mapNotNull { mediaName(clean(it.label.substringBefore('\n')).replace(count,"").trim()) }.distinct().size>=3
                val targets=controls.filter { rank(cmd,it.label)>0 }
                val heading=targets.any { node ->
                    val id=node.viewIdResourceName.substringAfterLast('/').lowercase()
                    val titleId=id in setOf("toolbar_title","action_bar_title","breadcrumb","breadcrumb_title","page_title")
                    val tile=controls.any { it.clickable && it.bottomPx-it.topPx>tree.screenHeight*.09f &&
                        TapTarget.contains(it,node.centerX,node.centerY) }
                    node.centerY<tree.screenHeight*.19f && !tile &&
                        (titleId || node.selected || (back && !grid) || (!grid && !node.clickable &&
                            controls.none { it.clickable && TapTarget.contains(it,node.centerX,node.centerY) }))
                }
                return when {
                    heading -> "open"
                    targets.isNotEmpty() -> "tile"
                    else -> "unknown"
                }
            }
            fun receipt():String {
                if(!folder) { applied=true; return "File selection requested." }
                // Bursts of accessibility events must not consume the entire verification window.
                val until=android.os.SystemClock.elapsedRealtime()+1550L
                var state="unknown"
                while(current()) {
                    state=observe()
                    if(state=="open") { applied=true; return "$title is open." }
                    val left=until-android.os.SystemClock.elapsedRealtime()
                    if(left<=0) break
                    val start=android.os.SystemClock.elapsedRealtime()
                    svc.waitForWindowChange(minOf(145L,left))
                    val elapsed=android.os.SystemClock.elapsedRealtime()-start
                    if(elapsed<45L) android.os.SystemClock.sleep(45L-elapsed)
                }
                return if(state=="tile") "$title is still on the same page." else "I don’t see the $title page yet."
            }
            if(folder && current() && observe()=="open") return "$title is already open."
            val grid=gridTarget(cmd)
            if(grid!=null && current()) {
                val attempt=svc.tapFileGrid(pkg,grid,::current)
                ai.skydive.agent.service.McpState.appendLog("File navigation: grid=$attempt")
                when(attempt) {
                    "accepted" -> return receipt()
                    "multiple" -> return "Which $title tile should I open?"
                }
            }
            var result="missing"
            for(wait in listOf(0L,45L,95L,180L)) {
                if(wait>0) svc.waitForWindowChange(wait)
                if(!current()) return "Stopped."
                result=svc.openDocumentRow(pkg,cmd,::current)
                ai.skydive.agent.service.McpState.appendLog("File navigation: native=$result")
                if(result=="accepted") {
                    return receipt()
                }
                if(result=="blocked") return "That control isn’t a file or folder."
                if(result=="rejected") return "Files didn’t accept the tap."
            }
            if(result=="missing" && current()) {
                val targetKind = when {
                    cmd.category || cmd.folder -> ai.skydive.agent.screen.ScreenTargetResolver.TargetKind.CATEGORY_FOLDER
                    else -> ai.skydive.agent.screen.ScreenTargetResolver.TargetKind.DOCUMENT_FILE
                }
                val unified = svc.executeUnifiedTap(
                    query = if (cmd.category) "documents" else cmd.name,
                    kind = targetKind,
                    allowVisualOcr = cmd.category || cmd.folder,
                    stillAllowed = ::current,
                    verifyPostcondition = if (folder) { _, after, _ ->
                        ai.skydive.agent.screen.ActionVerifier.verifyFolderOpen(null, after, title)
                    } else null
                )
                if (unified.ok) {
                    if (folder) return receipt()
                    applied = true
                    return "Opened ${cmd.name}."
                }
                if (unified.method == "ambiguous_target") return unified.detail
                if (cmd.category && current()) {
                    result = svc.visualDocuments(pkg, ::current)
                    if (result == "accepted") return receipt()
                }
            }
            return when(result) {
                "multiple" -> if(cmd.book) "Which book title?" else "Several files match. Say the full filename with its extension."
                else -> if(cmd.book) "Which title should I look for?" else if(folder) "Which visible folder should I open?" else "I couldn’t match that filename."
            }
        } finally {
            ai.skydive.agent.service.McpState.appendLog("File navigation: verified=$applied")
            if(applied) Gate.finishCompleted(lease,"file_navigation") else Gate.finishBlocked(lease,"file_not_opened")
        }
    }
}
