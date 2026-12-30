package ai.skydive.agent

import ai.skydive.agent.automation.ScreenVoice
import ai.skydive.agent.automation.DocumentVoice
import org.junit.Assert.*
import org.junit.Test

class DocumentsRegressionTest {
    private val files="com.coloros.filemanager"
    @Test fun folderOrders() {
        for(text in listOf("document ko click karo","document folder ko open karo","डॉक्यूमेंट को क्लिक करो।",
            "डॉक्यूमेंट फ़ोल्डर को ओपन करो","डॉक्यूमेंट पर क्लिक कर दो","डॉक्यूमेंट वाले फोल्डर को खोल दो",
            "डॉक्युमेंट्स पर क्लिक करो","जो डॉक्यूमेंट फोल्डर है उसको ओपन करो","Documents, click karo",
            "जो फाइल म्यूजिक वगैरह जो डॉक्यूमेंट फोल्डर है उसको ओपन करो","open the documents folder",
            "डॉक्यूमेंट्स वाला ऑप्शन खोलो","Jarvis document folder pe click karo")) {
            assertEquals(text, ScreenVoice.Document("documents",true), ScreenVoice.parse(text,files))
        }
    }
    @Test fun positiveAndNegativeTargets() {
        val cmd=ScreenVoice.Document("documents",true)
        for(label in listOf("Documents","Documents 215","Documents, 215 files","Documents\n215","Documents (215)","215 Documents","Documents, button"))
            assertTrue(label,DocumentVoice.rank(cmd,label)>0)
        for(label in listOf("Music","Photos","Documents.pdf","Private Documents","Delete documents","Documents, delete"))
            assertEquals(label,0,DocumentVoice.rank(cmd,label))
    }
    @Test fun noAccidentalFolder() {
        for(text in listOf("don't open documents","डॉक्यूमेंट मत खोलो","document nahi open karo","delete document folder","open invoices.pdf","what files do you see","Documents और Music खोलो"))
            assertNotEquals(text,ScreenVoice.Document("documents",true),ScreenVoice.parse(text,files))
    }
}
