package ai.skydive.agent

import ai.skydive.agent.core.AgentPrefs
import ai.skydive.agent.core.SecurePreferences
import android.content.Context
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import javax.crypto.KeyGenerator
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SecurePreferencesTest {
    private lateinit var context: Context
    private lateinit var prefs: SharedPreferences
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val notices = mutableListOf<String>()
    private val secure = SecurePreferences({ key }) { _, text -> notices.add(text) }
    private val locked = SecurePreferences({ error("Keystore unavailable") }) { _, text -> notices.add(text) }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        prefs = context.getSharedPreferences(AgentPrefs.PREFS_NAME, Context.MODE_PRIVATE)
        clear()
    }

    @After
    fun clear() {
        prefs.edit().clear().commit()
    }

    @Test
    fun migratesLegacyCredentialsAndPreservesFormatAcrossInstances() {
        prefs.edit().putString("secret", "legacy-value").apply()
        assertEquals("legacy-value", secure.read(context, "secret"))
        val stored = prefs.getString("secret", "")!!
        assertTrue(stored.startsWith("enc1:"))
        assertFalse(stored.contains("legacy-value"))
        assertEquals("legacy-value", SecurePreferences({ key }).read(context, "secret"))
        secure.write(context, "secret", "legacy-value")
        assertFalse(stored == prefs.getString("secret", ""))
        assertTrue(notices.isEmpty())
    }

    @Test
    fun unavailableKeystoreNeverPersistsPlaintextOrOverwritesACiphertext() {
        locked.write(context, "api", "session-value")
        assertEquals("session-value", locked.read(context, "api"))
        assertFalse(prefs.contains("api"))
        assertEquals("", secure.read(context, "api"))
        secure.write(context, "token", "paired")
        val encrypted = prefs.getString("token", null)
        assertEquals("", locked.read(context, "token"))
        locked.write(context, "token", "replacement")
        assertEquals(encrypted, prefs.getString("token", null))
        assertEquals("replacement", locked.read(context, "token"))
        assertEquals("paired", secure.read(context, "token"))
        assertTrue(notices.isNotEmpty())
        assertTrue(notices.none { it.contains("session-value") || it.contains("replacement") })
    }

    @Test
    fun explicitRotationRevokesStoredTokenAndClearErasesTemporaryCredential() {
        secure.write(context, "token", "old")
        locked.write(context, "token", "rotated", revokeOld = true)
        assertFalse(prefs.contains("token"))
        assertEquals("rotated", locked.read(context, "token"))
        locked.write(context, "token", "")
        assertEquals("", locked.read(context, "token"))
    }

    @Test
    fun malformedCiphertextIsNotAcceptedOrReplaced() {
        prefs.edit().putString("api", "enc1:AAAA").apply()
        assertEquals("", secure.read(context, "api"))
        assertEquals("enc1:AAAA", prefs.getString("api", null))
        assertTrue(notices.isNotEmpty())
    }
}
