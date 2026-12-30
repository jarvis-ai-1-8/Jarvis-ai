package ai.skydive.agent

import ai.skydive.agent.capabilities.InstantIntentRouter
import ai.skydive.agent.mcp.McpBackend
import ai.skydive.agent.mcp.McpResourceDefinition
import ai.skydive.agent.mcp.McpServer
import ai.skydive.agent.mcp.McpToolCallResult
import ai.skydive.agent.mcp.McpToolDefinition
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URL
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BackendHotPathTest {
    @Test
    fun cachedSchemaPreservesUnicodeTypedIdsAndBatchEnvelopes() {
        val calls = AtomicInteger()
        val description = "स्थानीय \"tool\" • 日本語"
        val backend = object : McpBackend {
            override fun listTools(): List<McpToolDefinition> {
                calls.incrementAndGet()
                return listOf(McpToolDefinition("test", description, JsonObject(emptyMap())))
            }
            override fun listResources() = emptyList<McpResourceDefinition>()
            override fun readResource(uri: String): String = error("unexpected")
            override fun call(name: String, arguments: JsonObject): McpToolCallResult = error("unexpected")
        }
        val port = ServerSocket(0).use { it.localPort }
        val server = McpServer(port, "test-only", backend)
        fun rpc(request: String): JsonElement {
            val connection = URL("http://127.0.0.1:$port/mcp").openConnection() as HttpURLConnection
            return try {
                connection.connectTimeout = 3000
                connection.readTimeout = 3000
                connection.requestMethod = "POST"
                connection.doOutput = true
                connection.setRequestProperty("Authorization", "Bearer test-only")
                connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.use { it.write(request.toByteArray()) }
                assertEquals(200, connection.responseCode)
                val bytes = connection.inputStream.use { it.readBytes() }
                assertEquals(connection.contentLength, bytes.size)
                Json.parseToJsonElement(bytes.decodeToString())
            } finally {
                connection.disconnect()
            }
        }
        fun list(id: JsonPrimitive) = """{"jsonrpc":"2.0","id":$id,"method":"tools/list"}"""
        server.start()
        try {
            val ids = listOf(JsonPrimitive(7), JsonPrimitive("7"), JsonPrimitive("नमस्ते\"\n"))
            val singles = ids.map { id ->
                rpc(list(id)).jsonObject.also {
                    assertEquals(id, it["id"])
                    val tool = it.getValue("result").jsonObject.getValue("tools").jsonArray.single().jsonObject
                    assertEquals(JsonPrimitive(description), tool["description"])
                }
            }
            val batch = rpc(ids.joinToString(prefix = "[", postfix = "]") { list(it) }).jsonArray
            assertEquals(singles, batch.toList())
            assertEquals(1, calls.get())
        } finally {
            server.stop()
        }
    }

    @Test
    fun reusedPatternsRespectWordBoundariesAndSpecificAppNames() {
        repeat(3) {
            assertEquals("com.whatsapp.w4b", InstantIntentRouter.parseAction("Open WhatsApp Business!")?.target)
            assertEquals("com.instagram.lite", InstantIntentRouter.parseAction("open Insta Lite")?.target)
            assertEquals("Rust", InstantIntentRouter.parseAction("play Rust on YouTube!")?.target)
            assertNull(InstantIntentRouter.parseAction("open chromebook"))
            assertNull(InstantIntentRouter.parseAction("do not open instagram lite"))
        }
    }
}
