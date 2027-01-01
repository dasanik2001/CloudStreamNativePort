package android

import android.content.DesktopContext
import android.util.Base64
import com.lagradost.cloudstream3.CloudStreamApp
import com.lagradost.cloudstream3.utils.DataStore.getSharedPrefs
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ShimTest {
    // Expected values follow android.util.Base64's documented flag behaviour.
    private val bytes = ByteArray(100) { it.toByte() }

    @Test
    fun base64DefaultWrapsAt76WithTrailingNewline() {
        val s = Base64.encodeToString(bytes, Base64.DEFAULT)
        val lines = s.split("\n")
        assertEquals(76, lines[0].length)
        assertEquals("", lines.last(), "DEFAULT output ends with a newline")
        assertEquals(java.util.Base64.getEncoder().encodeToString(bytes), s.replace("\n", ""))
    }

    @Test
    fun base64NoWrapNoPaddingUrlSafe() {
        val input = byteArrayOf(-5, -1, 0)
        assertEquals("-_8A", Base64.encodeToString(input, Base64.NO_WRAP or Base64.URL_SAFE))
        assertEquals("YQ", Base64.encodeToString("a".toByteArray(), Base64.NO_WRAP or Base64.NO_PADDING))
        assertEquals("YQ==", Base64.encodeToString("a".toByteArray(), Base64.NO_WRAP))
    }

    @Test
    fun base64DecodeIsLenient() {
        val wrapped = Base64.encodeToString(bytes, Base64.DEFAULT)
        assertContentEquals(bytes, Base64.decode(wrapped, Base64.DEFAULT))
        assertContentEquals("a".toByteArray(), Base64.decode("YQ", Base64.DEFAULT)) // missing padding
        assertContentEquals(byteArrayOf(-5, -1, 0), Base64.decode("-_8A", Base64.URL_SAFE))
    }

    @Test
    fun sharedPreferencesPersistAndCloudStreamAppUsesJson() {
        val dir = Files.createTempDirectory("prefs")
        System.setProperty("cloudstream.prefs.dir", dir.toString())
        // Note: the prefs root is read once per JVM; this test only checks behaviour, not location.
        val prefs = DesktopContext.getSharedPreferences("shim-test", 0)
        prefs.edit().putString("s", "v").putLong("l", 42L).putBoolean("b", true).apply()
        assertEquals("v", prefs.getString("s", null))
        assertEquals(42L, prefs.getLong("l", 0))
        assertEquals(true, prefs.getBoolean("b", false))
        prefs.edit().remove("s").apply()
        assertNull(prefs.getString("s", null))

        CloudStreamApp.setKey("folder", "key", mapOf("a" to 1))
        assertEquals("{\"a\":1}", DesktopContext.getSharedPrefs().getString("folder/key", null))
        assertEquals(listOf("folder/key"), CloudStreamApp.getKeys("folder"))
        CloudStreamApp.removeKey("folder", "key")
        assertNull(DesktopContext.getSharedPrefs().getString("folder/key", null))
    }
}
