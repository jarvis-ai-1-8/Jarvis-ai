package ai.skydive.agent

import ai.skydive.agent.capabilities.ContactsAndCommsHub
import ai.skydive.agent.capabilities.ImportantContacts
import org.junit.Assert.*
import org.junit.Test

class ImportantContactsTest {
    @Test fun normalizesFamilyAndNumbers() {
        assertEquals("mother", ContactsAndCommsHub.canonicalAliasKey("my Mom"))
        assertEquals("mother", ContactsAndCommsHub.canonicalAliasKey("मेरी माँ"))
        assertEquals("+12025550123",ImportantContacts.number("+1 (202) 555-0123"))
        assertEquals("2025550123",ImportantContacts.number("२०२५५५०१२३"))
        assertNull(ImportantContacts.number("123456"))
        assertNull(ImportantContacts.number("*1234567#"))
        assertNull(ImportantContacts.number("2025550123,23"))
    }
    @Test fun explicitCallsAndSavesOnly() {
        assertEquals("Mom", ImportantContacts.callAlias("Call my Mom"))
        assertEquals("Mom", ImportantContacts.callAlias("Mom ko phone kar do"))
        assertEquals("माँ", ImportantContacts.callAlias("माँ को कॉल करो"))
        assertNull(ImportantContacts.callAlias("do not call Mom"))
        assertEquals("Mom",ImportantContacts.parseSave("Remember my Mom is 2025550123")?.alias)
        assertEquals("2025550123",ImportantContacts.parseSave("माँ का नंबर २०२५५५०१२३ सेव करो")?.number)
        assertNull(ImportantContacts.parseSave("Mom 2025550123"))
        assertNull(ImportantContacts.parseSave("Save Mom as 12"))
    }
}

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [34])
class ImportantContactsMemoryTest {
    private val context: android.content.Context = androidx.test.core.app.ApplicationProvider.getApplicationContext()
    private val backend = ai.skydive.agent.agent.PhoneAgentBackend(context)
    private fun say(text:String, source:String="voice") = ImportantContacts.handle(context,backend,text,source)

    @Test fun consentIsLocalAndRequired() {
        ImportantContacts.clear()
        assertTrue(say("Save Mom as 2025550123")!!.contains("confirm contact"))
        assertNull(ImportantContacts.existing(context,"Mom"))
        say("confirm contact","chat")
        assertNull(ImportantContacts.existing(context,"Mom"))
        say("Save Mom as 2025550123")
        say("confirm contact")
        assertEquals("2025550123",ImportantContacts.existing(context,"माँ")?.phoneNumber)
        say("Save Mom as 2025550145")
        say("cancel")
        assertEquals("2025550123",ImportantContacts.existing(context,"Mother")?.phoneNumber)
        ContactsAndCommsHub.deleteAlias(context,"Mom")
    }
}
