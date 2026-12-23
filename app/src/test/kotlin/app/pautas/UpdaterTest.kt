package app.pautas

import org.junit.Assert.*
import org.junit.Test

class UpdaterTest {
    private fun json(tag: String, name: String = "Pautas.apk", digest: String = "\"sha256:ab12\"") =
        """{"tag_name":"$tag","body":"Novidades\r\n","assets":[{"name":"leia.txt"},{"name":"$name","size":40,"digest":$digest,"browser_download_url":"https://x/y.apk"}]}"""

    @Test fun `compara versoes por numero`() {
        assertTrue(Updater.newer("0.10.0", "0.9.9")); assertTrue(Updater.newer("1.0", "0.9.9")); assertTrue(Updater.newer("0.2.0.1", "0.2.0"))
        assertFalse(Updater.newer("0.2.0", "0.2.0")); assertFalse(Updater.newer("0.1.9", "0.2.0")); assertFalse(Updater.newer("teste", "0.2.0"))
    }

    @Test fun `le a resposta do GitHub`() {
        val r = Updater.parse(json("v0.3.0"), "0.2.0")!!
        assertEquals(listOf("0.3.0", "Novidades", "https://x/y.apk", "40", "ab12"), listOf(r.version, r.notes, r.url, "${r.size}", r.sha256))
        assertNull(Updater.parse(json("v0.2.0"), "0.2.0")); assertNull(Updater.parse(json("v0.3.0", name = "x.zip"), "0.2.0")); assertNull(Updater.parse(json("v0.3.0", digest = "null"), "0.2.0"))
    }
}
