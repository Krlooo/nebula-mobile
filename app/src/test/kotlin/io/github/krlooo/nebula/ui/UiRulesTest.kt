package io.github.krlooo.nebula.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.activity.ComponentActivity
import io.github.krlooo.nebula.data.Reason
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "es-rES-w412dp-h915dp")
class UiRulesTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun aLiveBuildSaysWhyAndHasNoWayToConfirm() {
        compose.setContent { Shot(Sample.live, dark = false) }
        compose.onNodeWithText("Envíos reales desactivados").assertExists()
        compose.onNodeWithText("Volver a los archivos").assertExists()
        for (action in listOf("Confirmar y enviar", "Esperar a la Wi-Fi", "Usar datos solo esta vez")) {
            compose.onAllNodesWithText(action).assertCountEquals(0)
        }
    }

    @Test
    fun everyReasonHasItsWords() {
        for (reason in Reason.entries) {
            val text = compose.activity.getString(reason.text())
            assertTrue(reason.name, text.length > 20 && reason.name !in text)
        }
    }

    private fun ratio(a: Color, b: Color): Float {
        val (high, low) = listOf(a.luminance(), b.luminance()).sortedDescending()
        return (high + 0.05f) / (low + 0.05f)
    }

    @Test
    fun everyDrawnPairHasContrast() {
        for ((theme, p) in listOf("light" to Light, "dark" to Dark)) {
            val text = mapOf(
                "ink on ground" to (p.ink to p.ground),
                "secondary on ground" to (p.secondary to p.ground),
                "action on ground" to (p.action to p.ground),
                "label on action" to (p.onAction to p.action),
                "notice" to (p.noticeText to p.notice),
                "failure on ground" to (p.failure to p.ground),
                "banner" to (p.ground to p.ink),
            )
            // Controls and bars need 3:1 against what is next to them.
            val shapes = mapOf("progress on track" to (p.action to p.rule), "switch and field outline" to (p.secondary to p.ground))
            for ((pairs, minimum) in listOf(text to 4.5f, shapes to 3f)) {
                for ((name, pair) in pairs) {
                    val ratio = ratio(pair.first, pair.second)
                    println("$theme | $name | %.2f".format(java.util.Locale.ROOT, ratio))
                    assertTrue("$theme $name is $ratio", ratio >= minimum)
                }
            }
        }
    }
}
