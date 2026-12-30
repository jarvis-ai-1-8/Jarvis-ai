package ai.skydive.agent.brain

import android.graphics.BitmapFactory
import android.graphics.Bitmap
import android.util.Base64
import kotlinx.coroutines.*
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import javax.net.ssl.HttpsURLConnection
import kotlinx.serialization.json.*

/** Only grounded source documents are inspected. No cookies, API keys, scripts or remote SVGs in the HUD. */
internal object SourceIllustration {
    private val tags = Regex("""(?is)<meta\b[^>]{1,8192}>""")
    private val attributes = Regex("""(?i)\b(property|name|content)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+))""")
    private val worker = CoroutineScope(SupervisorJob()+Dispatchers.IO.limitedParallelism(3))
    private val privateName = Regex("""(?i)(localhost|.*\.(?:local|localhost|internal|lan)|[0-9.]+)""")

    internal fun publicUrl(raw:String):String? = runCatching {
        val u=URI(raw)
        val host=u.host?.trimEnd('.') ?: return null
        raw.takeIf { it.length<=4096 && u.scheme=="https" && u.rawUserInfo==null &&
            u.port in setOf(-1,443) && '.' in host && ':' !in host && !privateName.matches(host) }
    }.getOrNull()

    internal fun metadata(html:String, page:String):String? {
        var secondary:String?=null
        for (tag in tags.findAll(html.take(224*1024))) {
            val attrs=attributes.findAll(tag.value).associate {
                it.groupValues[1].lowercase() to it.groupValues.drop(2).firstOrNull(String::isNotEmpty).orEmpty().trim()
            }
            val kind=(attrs["property"] ?: attrs["name"])?.lowercase()
            if (kind !in setOf("og:image","og:image:secure_url","og:image:url","twitter:image","twitter:image:src")) continue
            val raw=attrs["content"]?.replace("&amp;","&",true)?.replace("&#38;","&")?.takeIf { it.isNotBlank() } ?: continue
            val absolute=runCatching { URI(page).resolve(raw).toASCIIString() }.getOrNull()?.let(::publicUrl) ?: continue
            if (kind?.startsWith("og:")==true) return absolute
            if (secondary==null) secondary=absolute
        }
        return secondary
    }

    private fun left(end:Long) = ((end-System.nanoTime())/1_000_000).coerceIn(0,2500).toInt()
    private fun get(start:String,end:Long,type:String,limit:Int):Pair<String,ByteArray>? {
        var next=start
        repeat(5) {
            val address=publicUrl(next) ?: return null
            val url=URL(address)
            if (left(end)<40 || InetAddress.getAllByName(url.host).any {
                val first=it.address[0].toInt() and 255
                it.isAnyLocalAddress || it.isLoopbackAddress || it.isLinkLocalAddress || it.isSiteLocalAddress ||
                    it.isMulticastAddress || (it.address.size==16 && first in 252..253) ||
                    (it.address.size==4 && (first==0 || first>=224 || (first==100 && (it.address[1].toInt() and 255) in 64..127)))
            }) return null
            val c=url.openConnection() as HttpsURLConnection
            try {
                c.instanceFollowRedirects=false
                c.connectTimeout=left(end).coerceIn(1,1100)
                c.readTimeout=left(end).coerceIn(1,1550)
                c.setRequestProperty("User-Agent","DeepDive/Android (ai.skydive.agent)")
                c.setRequestProperty("Accept",if(type=="image/") "image/jpeg,image/png,image/webp" else type)
                val code=c.responseCode
                if (code in listOf(301,302,303,307,308)) {
                    next=URI(address).resolve(c.getHeaderField("Location") ?: return null).toASCIIString()
                    return@repeat
                }
                if (code !in 200..299 || !c.contentType.orEmpty().startsWith(type,true)) return null
                val output=ByteArrayOutputStream()
                val buffer=ByteArray(8192)
                c.inputStream.use { input ->
                    while (output.size()<limit && left(end)>0) {
                        val n=input.read(buffer,0,minOf(buffer.size,limit-output.size()))
                        if(n<0) break
                        output.write(buffer,0,n)
                    }
                }
                if(left(end)<=0 || (output.size()==limit && type!="text/html")) return null
                return address to output.toByteArray()
            } finally { c.disconnect() }
        }
        return null
    }
    private fun bitmap(address:String,end:Long):String? {
        val bytes=get(address,end,"image/",4*1024*1024)?.second ?: return null
        val opt=BitmapFactory.Options().apply { inJustDecodeBounds=true }
        BitmapFactory.decodeByteArray(bytes,0,bytes.size,opt)
        if(opt.outWidth !in 200..12000 || opt.outHeight !in 100..12000) return null
        opt.inSampleSize=1
        while(maxOf(opt.outWidth,opt.outHeight)/opt.inSampleSize>1280) opt.inSampleSize*=2
        opt.inJustDecodeBounds=false
        val bmp=BitmapFactory.decodeByteArray(bytes,0,bytes.size,opt) ?: return null
        val out=ByteArrayOutputStream()
        try { if(!bmp.compress(Bitmap.CompressFormat.JPEG,85,out)) return null } finally { bmp.recycle() }
        return if(out.size() in 200..650000) "data:image/jpeg;base64,"+Base64.encodeToString(out.toByteArray(),Base64.NO_WRAP) else null
    }

    suspend fun fetchOgImageFromUrls(urls:List<String>):String? {
        val end=System.nanoTime()+2_500_000_000L
        val jobs=urls.mapNotNull(::publicUrl).distinct().take(3).map { url ->
            worker.async {
                runCatching {
                    val (final,html)=get(url,end,"text/html",224*1024) ?: return@runCatching null
                    val hero=metadata(html.toString(Charsets.UTF_8),final) ?: return@runCatching null
                    bitmap(hero,end)
                }.getOrNull()
            }
        }
        return try {
            withTimeoutOrNull(2500) {
                // Preserve the source ranking but do not lose a completed result to a slow first website.
                while(jobs.any { !it.isCompleted } && left(end)>70) {
                    jobs.firstOrNull()?.takeIf { it.isCompleted }?.await()?.let { return@withTimeoutOrNull it }
                    delay(35)
                }
                jobs.filter { it.isCompleted }.firstNotNullOfOrNull { it.await() }
            }
        } finally { jobs.forEach { it.cancel() } }
    }

    suspend fun commons(subject:String):Pair<String,String>? {
        val end=System.nanoTime()+2_500_000_000L
        val query=URLEncoder.encode("filetype:bitmap "+subject.take(120),"UTF-8")
        val url="https://commons.wikimedia.org/w/api.php?action=query&format=json&formatversion=2&generator=search&gsrnamespace=6&gsrlimit=4&gsrsearch=$query&prop=imageinfo&iiprop=url&iiurlwidth=1000"
        val job=worker.async { runCatching {
            val doc=get(url,end,"application/json",160000)?.second ?: return@runCatching null
            val pages=Json.parseToJsonElement(doc.toString(Charsets.UTF_8)).jsonObject["query"]?.jsonObject?.get("pages")?.jsonArray ?: return@runCatching null
            for (page in pages) {
                val p=page.jsonObject
                val title=p["title"]?.jsonPrimitive?.content?.removePrefix("File:") ?: continue
                if (!RichExplanationHub.isTitleRelevantToTopic(subject,title)) continue
                val item=p["imageinfo"]?.jsonArray?.firstOrNull()?.jsonObject ?: continue
                val source=item["descriptionurl"]?.jsonPrimitive?.content?.takeIf { it.startsWith("https://commons.wikimedia.org/") } ?: continue
                val thumb=item["thumburl"]?.jsonPrimitive?.content?.takeIf { it.startsWith("https://upload.wikimedia.org/") } ?: continue
                bitmap(thumb,end)?.let { return@runCatching it to source }
            }
            null
        }.getOrNull() }
        return try { withTimeoutOrNull(2500) { job.await() } } finally { job.cancel() }
    }
}
