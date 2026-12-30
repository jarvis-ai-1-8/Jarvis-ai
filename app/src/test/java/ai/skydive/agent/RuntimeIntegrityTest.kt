package ai.skydive.agent

import ai.skydive.agent.brain.LocalModelManager
import ai.skydive.agent.brain.RuntimeIntegrity
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RuntimeIntegrityTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun pinsAreVersionedAndAbiSpecific() {
        assertEquals("0.19.0", LocalModelManager.RUNTIME_VERSION)
        val arm = requireNotNull(RuntimeIntegrity.pin("arm64-v8a"))
        val x86 = requireNotNull(RuntimeIntegrity.pin("x86_64"))
        assertEquals(22_692_856L, arm.size)
        assertEquals(26_847_200L, x86.size)
        assertNotEquals(arm.sha256, x86.sha256)
        assertNull(RuntimeIntegrity.pin("armeabi-v7a"))
        val file = temporary.newFile()
        RandomAccessFile(file, "rw").use { it.setLength(arm.size) }
        assertFalse(RuntimeIntegrity.verify(file, "arm64-v8a"))
        assertFalse(RuntimeIntegrity.verify(file, "x86_64"))
        assertFalse(RuntimeIntegrity.verify(file, "unknown"))
    }

    @Test
    fun matchesOnlyExpectedBytesAndRejectsLinks() {
        val pin = RuntimeIntegrity.Pin(3, "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")
        val file = temporary.newFile().apply { writeText("abc") }
        assertTrue(RuntimeIntegrity.matches(file, pin))
        val link = File(temporary.root, "link")
        Files.createSymbolicLink(link.toPath(), file.toPath())
        assertFalse(RuntimeIntegrity.matches(link, pin))
        file.writeText("abd")
        assertFalse(RuntimeIntegrity.matches(file, pin))
        file.writeText("ab")
        assertFalse(RuntimeIntegrity.matches(file, pin))
        file.delete()
        assertFalse(RuntimeIntegrity.matches(file, pin))
    }
}
