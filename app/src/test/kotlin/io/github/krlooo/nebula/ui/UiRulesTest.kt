package io.github.krlooo.nebula.ui

import io.github.krlooo.nebula.policy.RateChoice
import io.github.krlooo.nebula.data.Job
import io.github.krlooo.nebula.Mode
import io.github.krlooo.nebula.Notice
import io.github.krlooo.nebula.transfer.StartResult
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.activity.ComponentActivity
import io.github.krlooo.nebula.UiState
import io.github.krlooo.nebula.data.JobState
import io.github.krlooo.nebula.data.Reason
import io.github.krlooo.nebula.policy.BlockReason
import io.github.krlooo.nebula.policy.Decision
import io.github.krlooo.nebula.policy.NetworkKind
import io.github.krlooo.nebula.policy.NetworkSnapshot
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
        compose.setContent { Shot(Sample.metered.copy(mode = Mode.LIVE, liveDisabled = true, testModeAvailable = false), dark = false) }
        compose.onNodeWithText("Envíos reales desactivados").assertExists()
        compose.onNodeWithText("Volver a los archivos").assertExists()
        for (action in listOf("Confirmar y enviar", "Esperar a la Wi-Fi", "Usar datos solo esta vez")) {
            compose.onAllNodesWithText(action, substring = true).assertCountEquals(0)
        }
    }

    private fun shows(state: UiState, vararg texts: String) {
        compose.setContent { Shot(state, dark = false) }
        for (text in texts) compose.onNodeWithText(text, substring = true).assertExists()
        compose.onAllNodesWithText("Confirmar y enviar").assertCountEquals(0)
    }

    private fun sized(size: Long?) = Sample.review.copy(draft = Sample.draft.copy(file = Sample.draft.file.copy(size = size)))

    @Test
    fun lowBatteryOnlyQueues() = shows(
        Sample.review.copy(decision = Decision.Block(BlockReason.BATTERY_LOW)),
        "Ahora no puede empezar", "Queda poca batería", "Añadir a la cola",
    )

    @Test
    fun anUnknownSizeCannotBeSent() = shows(sized(null), "necesita saber el tamaño exacto", "Elegir otro archivo")

    @Test
    fun aTooLargeFileCannotBeSent() = shows(sized(300_000_000_001), "Archivo demasiado grande", "Elegir otro archivo")

    @Test
    fun roamingNamesItselfAndTheAmountIsOnTheButton() = shows(
        Sample.review.copy(network = NetworkSnapshot(NetworkKind.ROAMING, 2), decision = Decision.NeedsConsent(NetworkKind.ROAMING)),
        "Estás en itinerancia", "Esperar a la Wi-Fi", "Usar datos solo esta vez (17 MB)",
    )

    @Test
    fun resumingOnAMeteredNetworkSaysTheAmountOnTheButton() {
        val (state, job) = Sample.task(JobState.PAUSED, Reason.USER_STOP)
        val metered = state.copy(decision = Decision.NeedsConsent(NetworkKind.METERED_WIFI))
        compose.setContent { Shot(metered, dark = false) { TaskPane(metered, job, taskActions, false) } }
        compose.onNodeWithText("Usar esta Wi-Fi solo esta vez (17 MB)", substring = false, useUnmergedTree = false).assertExists()
    }

    @Test
    fun aStopThatHasNotEndedSaysSoAndOffersNothing() {
        val (state, job) = Sample.task(JobState.TRANSFERRING)
        val stopping = state.copy(active = state.active!!.copy(stopping = true))
        compose.setContent { Shot(stopping, dark = false) { TaskPane(stopping, job, taskActions, false) } }
        compose.onNodeWithText("Deteniendo").assertExists()
        compose.onAllNodesWithText("Detener").assertCountEquals(0)
    }

    @Test
    fun everyReasonHasItsWords() {
        for (reason in Reason.entries) {
            val text = compose.activity.getString(reason.text())
            assertTrue(reason.name, text.length > 20 && reason.name !in text)
        }
    }

    @Test
    fun anUncertainJobNeverInvitesToSendAgain() {
        val (state, job) = Sample.task(JobState.UNCERTAIN)
        var reason by mutableStateOf(Reason.entries.first())
        pane {
            val notice = Notice(job.id, StartResult.Blocked(reason))
            state.copy(notice = notice) to job.copy(reason = reason)
        }
        for (next in Reason.entries) {
            reason = next
            for (invite in listOf("Empiéz", "empieza", "elige", "vuelve a intentar", "Vuelve a intentar", "vuelve a confirmar")) {
                compose.onAllNodesWithText(invite, substring = true).assertCountEquals(0)
            }
        }
    }

    @Test
    fun lowBatteryAndHeatSayThatTheQueuedJobStartsByItself() {
        var shown by mutableStateOf(Sample.review.copy(decision = Decision.Block(BlockReason.BATTERY_LOW)))
        compose.setContent { Shot(shown, dark = false) }
        for ((block, what) in listOf(BlockReason.BATTERY_LOW to "la batería", BlockReason.THERMAL to "la temperatura")) {
            shown = Sample.review.copy(decision = Decision.Block(block))
            val text = "empezará solo cuando se recupere $what, con la app abierta y cualquier Wi-Fi sin límite de datos, aunque no sea la de ahora"
            compose.onNodeWithText(text, substring = true).assertExists()
            compose.onAllNodesWithText("empieza otra vez", substring = true).assertCountEquals(0)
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

    private fun pane(state: () -> Pair<UiState, Job>) = compose.setContent {
        val (ui, job) = state()
        Shot(ui, dark = false) { TaskPane(ui, job, taskActions, false) }
    }

    private fun click(text: String) = compose.onNodeWithText(text).performSemanticsAction(SemanticsActions.OnClick)

    @Test
    fun theLimitShownIsTheOneOfTheRun() {
        val (state, job) = Sample.task(JobState.TRANSFERRING)
        pane { state.copy(rate = RateChoice.MIB_5, active = state.active!!.copy(rateLimit = 2L shl 20)) to job }
        compose.onNodeWithText("2 MiB/s", substring = true).assertExists()
    }

    private fun aQuestionEndsWithItsState(from: JobState, button: String, question: String) {
        var shown by mutableStateOf(Sample.task(from))
        pane { shown }
        click(button)
        compose.onNodeWithText(question).assertExists()
        shown = Sample.task(JobState.AWAITING_RECEIPT)
        compose.onAllNodesWithText(question).assertCountEquals(0)
        shown = Sample.task(from)
        compose.onAllNodesWithText(question).assertCountEquals(0)
    }

    @Test
    fun theCancelQuestionEndsWithTheSending() =
        aQuestionEndsWithItsState(JobState.TRANSFERRING, "Cancelar envío", "¿Cancelar este envío?")

    @Test
    fun theMissingQuestionEndsWithTheUncertainty() =
        aQuestionEndsWithItsState(JobState.UNCERTAIN, "No está en 1fichier", "¿Seguro que no está?")

    @Test
    fun aReceiptCheckSaysItCostsDataOnlyOnAMeteredNetwork() {
        val (state, job) = Sample.task(JobState.UNCERTAIN, Reason.RECEIPT_MISSING)
        var shown by mutableStateOf(state)
        pane { shown to job }
        fun notices(text: String, count: Int) = compose.onAllNodesWithText(text).assertCountEquals(count)
        notices("Usa muy pocos datos móviles", 0)
        for (kind in listOf(NetworkKind.CELLULAR, NetworkKind.ROAMING)) {
            shown = state.copy(network = NetworkSnapshot(kind, 2))
            notices("Usa muy pocos datos móviles", 1)
        }
        shown = state.copy(network = NetworkSnapshot(NetworkKind.METERED_WIFI, 3))
        notices("Usa muy pocos datos de esta Wi-Fi", 1)
    }
}
