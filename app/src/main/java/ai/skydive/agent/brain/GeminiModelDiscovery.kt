package ai.skydive.agent.brain

import ai.skydive.agent.service.McpState
import kotlinx.serialization.json.*
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest

/** IO only. Keep the catalog in memory and never retain or print a credential. */
internal object GeminiModelDiscovery {
    data class Catalog(val live:List<String>, val search:List<String>, val tts:List<String>, val image:List<String>)
    // Official Google AI Studio GA Live models first (Sep 2026+):
    // - gemini-3.8-live: real-time voice + screen/image/audio + function calling + Google Search
    // - gemini-3.8-live-extended-thinking: complex reasoning + long-horizon async tools
    // - gemini-3.5-transcribe-live: dedicated bidirectional streaming STT (80+ langs, customVocab)
    private val liveOrder = listOf(
        "gemini-3.8-live",
        "gemini-3.8-live-extended-thinking",
        "gemini-3.5-transcribe-live",
        "gemini-live-1",
        "gemini-3.1-flash-live-preview",
        "gemini-2.5-flash-native-audio-preview-12-2025"
    )
    // Official Google AI Studio GA fast grounded search models (Nov 2026+): gemini-4-hydrogen is free-tier capable!
    private val searchOrder = listOf(
        "gemini-4-hydrogen",
        "gemini-3.8-flash",
        "gemini-3.5-flash-lite",
        "gemini-2.5-flash",
        "gemini-2.5-flash-lite",
        "gemini-2.0-flash"
    )
    private val valid = Regex("gemini-[a-z0-9._-]+")
    private val specialized = Regex("tts|image|embedding|robotics|computer-use|native-audio|live|deep-research|audio-dialog|music|video")
    private fun rank(names:List<String>, order:List<String>) = names.distinct().sortedWith(
        compareBy<String> { order.indexOf(it).let { i -> if(i<0) Int.MAX_VALUE else i } }
            .thenBy { "flash" !in it }.thenBy { "preview" in it }.thenByDescending { it })
    internal fun parse(body:String) = parsePages(listOf(Json.parseToJsonElement(body).jsonObject))
    private fun parsePages(pages:List<JsonObject>):Catalog {
        val live = mutableListOf<String>()
        val rest = mutableListOf<String>()
        for(page in pages) for(entry in page["models"] as? JsonArray ?: continue) {
            val obj = entry as? JsonObject ?: continue
            val id = (obj["name"] as? JsonPrimitive)?.contentOrNull?.removePrefix("models/") ?: continue
            if(!valid.matches(id)) continue
            val methods = (obj["supportedGenerationMethods"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: continue
            if("bidiGenerateContent" in methods) live.add(id)
            if("generateContent" in methods) rest.add(id)
        }
        return Catalog(rank(live,liveOrder),rank(rest.filterNot(specialized::containsMatchIn),searchOrder),
            rest.filter { "tts" in it }.distinct(),rest.filter { "image" in it }.distinct())
    }
    private data class Entry(val catalog:Catalog, val expires:Long)
    private val cache = LinkedHashMap<String,Entry>()
    private val working = LinkedHashMap<String,String>()
    internal fun groundedSuccess(key:String,id:String) {
        synchronized(working) {
            if(working.size>=8) working.remove(working.keys.first())
            working[fingerprint(key.trim())]=id
        }
    }
    fun groundedModels(key:String):List<String> {
        val known = synchronized(working) { working[fingerprint(key.trim())] }
        return available(key)?.search.orEmpty().sortedByDescending { it==known }.take(4)
    }
    private val locks = Array(16) { Any() }
    private fun fingerprint(key:String) = MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }
    internal fun cached(key:String, load:()->Catalog):Catalog {
        require(key.isNotBlank())
        val id = fingerprint(key)
        synchronized(locks[id.hashCode() and 15]) {
            synchronized(cache) { cache[id]?.takeIf { System.nanoTime()<it.expires }?.let { return it.catalog } }
            val found = load()
            synchronized(cache) {
                if(cache.size>=8) cache.remove(cache.keys.first())
                cache[id] = Entry(found,System.nanoTime()+3_600_000_000_000L)
            }
            return found
        }
    }
    private fun log(message:String) {
        McpState.appendLog(message)
        runCatching { android.util.Log.i("GeminiModel",message) }
    }
    fun httpError(status:Int,model:String):String {
        val hint = when(status) {
            401 -> "check the API key"
            403 -> "access denied"
            404 -> "model or endpoint unavailable"
            429 -> "quota or rate limit reached"
            else -> "request failed"
        }
        return "Gemini $model HTTP $status ($hint)".also(::log)
    }
    fun catalog(key:String):Catalog = cached(key.trim()) {
        val pages = mutableListOf<JsonObject>()
        var token = ""
        do {
            val next = if(token.isEmpty()) "" else "&pageToken="+URLEncoder.encode(token,"UTF-8")
            val conn = URL("https://generativelanguage.googleapis.com/v1beta/models?pageSize=1000$next").openConnection() as HttpURLConnection
            try {
                conn.instanceFollowRedirects=false
                conn.connectTimeout=3000
                conn.readTimeout=4500
                conn.setRequestProperty("x-goog-api-key",key.trim())
                val code=conn.responseCode
                if(code !in 200..299) throw java.io.IOException(httpError(code,"models"))
                val page=conn.inputStream.bufferedReader().use { Json.parseToJsonElement(it.readText()).jsonObject }
                pages.add(page)
                token=page["nextPageToken"]?.jsonPrimitive?.contentOrNull.orEmpty()
            } finally { conn.disconnect() }
        } while(token.isNotEmpty() && pages.size<10)
        parsePages(pages).also {
            log("GeminiModel Live="+(it.live.firstOrNull()?:"unavailable")+" Search="+(it.search.firstOrNull()?:"unavailable"))
        }
    }
    private fun available(key:String):Catalog? = try { catalog(key) } catch(e:Exception) {
        log("Gemini model discovery failed ("+e.javaClass.simpleName+")")
        null
    }
    fun liveModels(key:String) = catalog(key).live
    fun transcribeLiveModels(key:String) = available(key)?.live.orEmpty().filter { "transcribe" in it }
    fun extendedThinkingLiveModels(key:String) = available(key)?.live.orEmpty().filter { "extended-thinking" in it }
    fun searchModels(key:String) = available(key)?.search.orEmpty().take(4)
    fun search(key:String):String = searchModels(key).firstOrNull() ?: throw java.io.IOException("No Gemini generateContent model available")
    fun ttsModels(key:String) = available(key)?.tts.orEmpty()
    fun imageModels(key:String) = available(key)?.image.orEmpty()
}
