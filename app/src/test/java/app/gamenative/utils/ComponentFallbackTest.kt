package app.gamenative.utils

import com.winlator.core.DefaultVersion
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class ComponentFallbackTest {
    private val default = "proton-11.0-3-arm64ec-11"
    private val listed = listOf("proton-10.0-4-arm64ec-1", "proton-11.0-3-arm64ec-2", "proton-11.0-3-x86_64-4", default, "proton-11.0-3-arm64ec-12")

    private fun proton(wanted: String, installed: List<String> = emptyList(), online: List<String> = listed) =
        ComponentFallback.proton(wanted, installed, online, default)

    @Test
    fun `defaults for new games are in the online list`() {
        val items = JSONObject(File("../manifest.json").readText()).getJSONObject("items")
        fun ids(type: String) = items.getJSONArray(type).let { a ->
            (0 until a.length()).flatMap { listOf(a.getJSONObject(it).getString("id"), a.getJSONObject(it).getString("name")) }
        }
        assertTrue(ContainerUtils.PROTON_DEFAULT in ids("proton"))
        assertTrue(DefaultVersion.FEXCORE in ids("fexcore"))
        assertTrue(ContainerUtils.DXVK_DEFAULT in ids("dxvk"))
        assertTrue(ids("driver").containsAll(ContainerUtils.wrapperDriverDefaults))
    }

    @Test
    fun `a dropped build gives way to the default`() {
        assertEquals(default, proton("proton-11.0-3-arm64ec-4", listOf("proton-11.0-3-arm64ec-2", default)))
        assertEquals(default, proton("proton-11.0-3-arm64ec-4"))
    }

    @Test
    fun `installed or listed builds stay as they are`() {
        assertEquals("proton-11.0-3-arm64ec-4", proton("proton-11.0-3-arm64ec-4", listOf("proton-11.0-3-arm64ec-4")))
        assertEquals("proton-11.0-3-arm64ec-2", proton("proton-11.0-3-arm64ec-2"))
        assertEquals("proton-9.0-arm64ec", proton("proton-9.0-arm64ec", listOf("proton-9.0-arm64ec")))
    }

    @Test
    fun `an unloaded list changes nothing`() {
        assertEquals("proton-11.0-3-arm64ec-4", proton("proton-11.0-3-arm64ec-4", listOf(default), emptyList()))
    }

    @Test
    fun `the processor type is kept`() {
        assertEquals("proton-11.0-3-x86_64-4", proton("proton-11.0-3-x86_64-3", listOf(default)))
        assertEquals("proton-11.0-3-x86_64-3", proton("proton-11.0-3-x86_64-3", listOf(default), listOf(default)))
    }

    @Test
    fun `without the default the newest fitting build is taken`() {
        val online = listOf("proton-11.0-3-arm64ec-9", "proton-11.0-3-arm64ec-12", "proton-11.0-4-arm64ec-1")
        assertEquals("proton-11.0-3-arm64ec-12", proton("proton-11.0-3-arm64ec-4", online = online))
        assertEquals("proton-11.0-3-arm64ec-6", proton("proton-11.0-3-arm64ec-4", listOf("proton-11.0-3-arm64ec-6"), online))
        assertEquals("proton-11.0-10-arm64ec-1", proton("proton-9.9-arm64ec-1", online = listOf("proton-11.0-10-arm64ec-1", "proton-11.0-4-arm64ec-9")))
    }

    @Test
    fun `other kinds of Wine are left alone`() {
        assertEquals("wine-9.2-x86_64", proton("wine-9.2-x86_64"))
        assertEquals("", proton(""))
    }

    @Test
    fun `FEXCore follows the same rules and private builds count as installed`() {
        val online = listOf("2609-0", "2611-gn-13", "2611-gn-14", "2611-gn-15")
        fun fex(wanted: String, installed: List<String> = emptyList()) = ComponentFallback.fexcore(wanted, installed, online, "2611-gn-14")
        assertEquals("2611-gn-14", fex("2611-gn-8"))
        assertEquals("2611-gn-1401", fex("2611-gn-1401", listOf("2611-gn-1401", "2611-gn-14")))
        assertEquals("2605", fex("2605", listOf("2605")))
    }
}
