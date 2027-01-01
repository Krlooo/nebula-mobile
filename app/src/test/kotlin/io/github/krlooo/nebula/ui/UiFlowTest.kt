package io.github.krlooo.nebula.ui

import android.net.NetworkCapabilities
import android.os.Bundle
import android.os.Looper
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.test.platform.app.InstrumentationRegistry
import io.github.krlooo.nebula.AppGraph
import io.github.krlooo.nebula.Device
import io.github.krlooo.nebula.FixtureTestMode
import io.github.krlooo.nebula.MainActivity
import io.github.krlooo.nebula.NebulaApp
import io.github.krlooo.nebula.fixtures.Fault
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import javax.crypto.KeyGenerator

/** The screens through the real activity, by the text a user reads. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "es-rES-w412dp-h915dp")
class UiFlowTest {
    private val app = RuntimeEnvironment.getApplication() as NebulaApp
    private lateinit var graph: AppGraph

    @get:Rule(order = 0)
    val phone = object : ExternalResource() {
        override fun before() {
            val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            graph = AppGraph(app) { key }.also { app.graph = it }
            Device.network(Device.wifi())
        }
    }

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<MainActivity>()

    private fun count(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().size

    private fun await(text: String) = compose.waitUntil("shows $text", 30_000) {
        shadowOf(Looper.getMainLooper()).idle()
        count(text) > 0
    }

    /** The click a screen reader would do: it works wherever the node is scrolled. */
    private fun SemanticsNodeInteraction.tap() = performSemanticsAction(SemanticsActions.OnClick)

    private fun tap(text: String) {
        await(text)
        compose.onNodeWithText(text).tap()
    }

    private fun fixture() = (graph.current.value!!.testMode as FixtureTestMode).providers

    private fun chooseFile() {
        tap("Modo de prueba")
        await(BANNER)
        tap("Elegir archivo")
        tap("AllDebrid")
        if (Device.connectivity.getNetworkCapabilities(Device.connectivity.activeNetwork)!!
                .hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
        ) {
            await("Ver la lista usa datos móviles")
            assertEquals(0, count("Archivo generado 1.bin"))
            tap("Usar datos para ver la lista")
        }
        tap("Archivo generado 1.bin")
        await("Revisa el envío")
    }

    @Test
    fun fromChoosingASourceToTheReceipt() {
        chooseFile()
        tap("Confirmar y enviar")
        await("1fichier tiene el archivo")
        compose.onNodeWithText(BANNER).assertIsDisplayed()
        compose.onNodeWithText("no solicitada").assertExists()
        assertEquals(1, fixture().completedUploads.size)
        tap("Ver enlace del recibo")
        await("https://1fichier.com/?fixture")
        tap("Copiar enlace")
    }

    @Test
    fun aDoubleTapOnConfirmMakesOneJob() {
        chooseFile()
        val button = compose.onNodeWithText("Confirmar y enviar").fetchSemanticsNode()
        val click = button.config[SemanticsActions.OnClick].action!!
        compose.runOnUiThread {
            click()
            click()
        }
        await("1fichier tiene el archivo")
        assertEquals(1, graph.current.value!!.engine.jobs.value.size)
        assertEquals(1, fixture().completedUploads.size)
    }

    @Test
    fun aMeteredNetworkOffersWaitingFirstAndOneTimeConsent() {
        Device.network(Device.cellular())
        compose.activityRule.scenario.recreate()
        chooseFile()
        await("Estás usando datos móviles")
        compose.onNodeWithText("Esperar a la Wi-Fi").assertIsDisplayed()
        compose.onNodeWithText(ONCE).assertIsDisplayed()
        compose.onAllNodesWithText("Confirmar y enviar").assertCountEquals(0)
        tap(ONCE)
        await("1fichier tiene el archivo")
    }

    @Test
    fun aMissingReceiptAsksToCheckIt() {
        chooseFile()
        fixture().fault = Fault.MISSING_RECEIPT
        tap("Confirmar y enviar")
        await("Falta el recibo de 1fichier")
        compose.onNodeWithText("Comprobar recibo").assertIsDisplayed()
        compose.onNodeWithText("No está en 1fichier").assertExists()
        assertEquals(0, count("Empezar de nuevo"))
        tap("No está en 1fichier")
        await("Volver a la cola")
        tap("Cancelar")
        fixture().fault = null
        tap("Comprobar recibo")
        await("1fichier tiene el archivo")
        assertEquals(1, fixture().completedUploads.size)
    }

    @Test
    fun aSearchDoesNotCarryOverToAnotherProvider() {
        tap("Modo de prueba")
        await(BANNER)
        tap("Elegir archivo")
        tap("AllDebrid")
        await("Archivo generado 1.bin")
        compose.onNode(hasSetTextAction()).performTextInput("zzz")
        await("Ningún nombre coincide con tu búsqueda.")
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        tap("TorBox")
        await("Torrent generado")
    }

    @Test
    fun rotationKeepsTheReview() {
        chooseFile()
        compose.activityRule.scenario.recreate()
        await("Revisa el envío")
        compose.onNodeWithText("Archivo generado 1.bin").assertExists()
        compose.onNodeWithText("Confirmar y enviar").assertIsDisplayed()
    }

    @Test
    fun aTypedKeyIsNotInTheSavedState() {
        tap("Elegir archivo")
        tap("AllDebrid")
        await("Conectar AllDebrid")
        compose.onNode(hasSetTextAction()).performTextInput("clave-muy-secreta")
        val saved = Bundle()
        compose.runOnUiThread { InstrumentationRegistry.getInstrumentation().callActivityOnSaveInstanceState(compose.activity, saved) }
        assertTrue(dump(saved).contains("key:ALLDEBRID"))
        assertFalse(dump(saved).contains("clave-muy-secreta"))
        compose.activityRule.scenario.recreate()
        await("Conectar AllDebrid")
        assertEquals(0, compose.onAllNodes(hasText("•", substring = true)).fetchSemanticsNodes().size)
    }

    @Suppress("DEPRECATION")
    private fun dump(value: Any?): String = when (value) {
        is Bundle -> value.keySet().joinToString { "$it=" + dump(value.get(it)) }
        is Map<*, *> -> value.entries.joinToString { dump(it.key) + "=" + dump(it.value) }
        is Iterable<*> -> value.joinToString { dump(it) }
        is Array<*> -> value.joinToString { dump(it) }
        else -> value.toString()
    }

    private companion object {
        const val ONCE = "Usar datos solo esta vez (8,4 MB)"
        const val BANNER = "MODO DE PRUEBA · datos generados, nada sale del teléfono"
    }
}
