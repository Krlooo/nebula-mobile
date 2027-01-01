package io.github.krlooo.nebula.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import io.github.krlooo.nebula.Draft
import io.github.krlooo.nebula.LibraryState
import io.github.krlooo.nebula.Mode
import io.github.krlooo.nebula.UiState
import io.github.krlooo.nebula.data.Job
import io.github.krlooo.nebula.data.JobState
import io.github.krlooo.nebula.data.Reason
import io.github.krlooo.nebula.policy.BlockReason
import io.github.krlooo.nebula.net.Provider
import io.github.krlooo.nebula.policy.Decision
import io.github.krlooo.nebula.policy.NetworkKind
import io.github.krlooo.nebula.policy.NetworkSnapshot
import io.github.krlooo.nebula.provider.FolderRef
import io.github.krlooo.nebula.provider.LibraryFile
import io.github.krlooo.nebula.provider.LibraryFolder
import io.github.krlooo.nebula.provider.LibraryPage
import io.github.krlooo.nebula.provider.SourceRef
import io.github.krlooo.nebula.transfer.Progress
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Generated data for drawing screens without an engine. */
internal object Sample {
    private const val SIZE = 8L shl 20
    private val file = LibraryFile(SourceRef.AllDebrid("x"), "Archivo generado con un nombre bastante largo para ver cómo parte 2.bin", SIZE)

    private fun job(id: String, state: JobState, reason: Reason? = null, sent: Long = 0) =
        Job(id, Provider.ALLDEBRID, "Archivo generado $id.bin", SIZE, state, reason, sent, sent, 1, held = false)

    private val wifi = NetworkSnapshot(NetworkKind.UNMETERED_WIFI, 1)
    private val base = UiState(
        mode = Mode.TEST, testModeAvailable = true, connected = Provider.entries.toSet(),
        network = wifi, decision = Decision.Allow(null),
    )

    val empty = base
    val home = base.copy(
        jobs = listOf(job("1", JobState.TRANSFERRING), job("2", JobState.QUEUED), job("3", JobState.RECEIVED)),
        active = Progress("1", 5L shl 20, 4L shl 20, SIZE, 5L shl 20),
    )
    val draft = Draft("d", Provider.ALLDEBRID, file)
    val review = base.copy(draft = draft)
    val metered = review.copy(
        network = NetworkSnapshot(NetworkKind.CELLULAR, 2),
        decision = Decision.NeedsConsent(NetworkKind.CELLULAR),
    )
    val live = review.copy(mode = Mode.LIVE, liveDisabled = true, testModeAvailable = false)
    val library = LibraryState(
        Provider.ALLDEBRID,
        page = LibraryPage(
            listOf(LibraryFolder(FolderRef("1"), "Carpeta generada", SIZE)),
            listOf(file, LibraryFile(SourceRef.AllDebrid("y"), "Archivo generado 1.bin", SIZE / 2)),
        ),
    )

    val askData = LibraryState(Provider.ALLDEBRID, askData = NetworkSnapshot(NetworkKind.CELLULAR, 2))
    val pausedMetered
        get() = task(JobState.PAUSED, Reason.NETWORK_CHANGED, 3L shl 20).let { (state, job) ->
            state.copy(network = metered.network, decision = metered.decision) to job
        }

    fun task(state: JobState, reason: Reason? = null, sent: Long = 0): Pair<UiState, Job> {
        val job = job("1", state, reason, sent)
        val moving = state == JobState.TRANSFERRING
        return base.copy(jobs = listOf(job), active = Progress("1", 5L shl 20, 4L shl 20, SIZE, 5L shl 20).takeIf { moving }) to job
    }
}

private val background = Background(on = false, refused = null, set = {}, expectSystemScreen = {})
private val reviewActions = ReviewActions({}, {}, {}, {}, {}, {})
internal val taskActions = TaskActions({}, {}, {}, {}, {}, {}, { null }, {}, {})

@Composable
internal fun Shot(state: UiState, dark: Boolean, screen: @Composable () -> Unit = { Review(state) }) {
    NebulaTheme(dark) { Frame(state.mode == Mode.TEST, screen) }
}

@Composable
private fun Review(state: UiState) = ReviewScreen(state, state.draft!!, {}, reviewActions, background)

@Composable
private fun Task(sample: Pair<UiState, Job>, back: (() -> Unit)? = {}) =
    TaskPane(sample.first, sample.second, taskActions, false, back = back)

@Composable
private fun Home(state: UiState, modifier: Modifier = Modifier, selected: String? = null) =
    HomePane(state, modifier, selected, selected == null, {}, {}, {}, {})

@Composable
private fun Files(library: LibraryState) = FilesScreen(library, {}, {}, {}, {}, {}, {}, {})

private class Picture(val name: String, val state: UiState, val screen: @Composable () -> Unit)

private fun review(name: String, state: UiState) = Picture(name, state) { Review(state) }

private fun task(name: String, sample: Pair<UiState, Job>) = Picture(name, sample.first) { Task(sample) }

/**
 * Draws the screens to app/build/outputs/screens for a person to look at. It asserts only that they draw.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScreensTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private fun draw(prefix: String, themes: List<Boolean>, pictures: List<Picture>) {
        var shown by mutableStateOf(pictures.first() to false)
        compose.setContent {
            val (picture, dark) = shown
            key(picture, dark) { Shot(picture.state, dark, picture.screen) }
        }
        // Unit tests run in the module directory.
        val out = File("build/outputs/screens").apply { mkdirs() }
        for (picture in pictures) {
            for (dark in themes) {
                shown = picture to dark
                compose.waitForIdle()
                val file = File(out, "$prefix-${picture.name}-${if (dark) "dark" else "light"}.png")
                compose.runOnUiThread {
                    val view = compose.activity.window.decorView
                    val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                    view.draw(Canvas(bitmap))
                    file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                }
                assertTrue(file.length() > 0)
            }
        }
    }

    @Test
    @Config(qualifiers = "es-rES-w412dp-h915dp-xhdpi")
    fun phone() = draw(
        "phone",
        listOf(false, true),
        listOf(
            Picture("home-empty", Sample.empty) { Home(Sample.empty) },
            Picture("home", Sample.home) { Home(Sample.home) },
            Picture("source", Sample.empty) { SourceScreen(setOf(Provider.ALLDEBRID), {}, {}, {}) },
            Picture("key", Sample.live) { KeyScreen(Provider.ALLDEBRID, false, {}, {}) },
            Picture("files", Sample.empty) { FilesScreen(Sample.library, {}, {}, {}, {}, {}, {}, {}) },
            Picture("files-cellular", Sample.empty) { Files(Sample.askData) },
            review("review", Sample.review),
            review("review-cellular", Sample.metered),
            review("review-battery", Sample.review.copy(decision = Decision.Block(BlockReason.BATTERY_LOW))),
            review("review-live", Sample.live),
            task("task-sending", Sample.task(JobState.TRANSFERRING)),
            task("task-uncertain", Sample.task(JobState.UNCERTAIN, Reason.RECEIPT_MISSING)),
            task("task-failed", Sample.task(JobState.FAILED, Reason.TRUNCATED, 3L shl 20)),
            task("task-received", Sample.task(JobState.RECEIVED)),
            task("task-paused-cellular", Sample.pausedMetered),
            Picture("settings", Sample.empty) {
                SettingsScreen(Sample.empty, {}, {}, background, {}, {})
            },
        ),
    )

    @Test
    @Config(qualifiers = "es-rES-w360dp-h640dp-xhdpi", fontScale = 2f)
    fun smallPhoneLargeText() = draw(
        "large",
        listOf(false),
        listOf(
            review("review", Sample.review),
            review("review-cellular", Sample.metered),
            review("review-battery", Sample.review.copy(decision = Decision.Block(BlockReason.BATTERY_LOW))),
            Picture("files-cellular", Sample.empty) { Files(Sample.askData) },
            task("task-sending", Sample.task(JobState.TRANSFERRING)),
            task("task-uncertain", Sample.task(JobState.UNCERTAIN, Reason.RECEIPT_MISSING)),
            task("task-paused-cellular", Sample.pausedMetered),
        ),
    )

    @Test
    @Config(qualifiers = "es-rES-w1280dp-h800dp-land-mdpi")
    fun tablet() = draw(
        "tablet",
        listOf(false),
        listOf(
            Picture("two-panes", Sample.home) {
                Row {
                    Home(Sample.home, Modifier.width(360.dp), "1")
                    VerticalDivider()
                    Task(Sample.task(JobState.TRANSFERRING), back = null)
                }
            },
            review("review", Sample.metered),
        ),
    )
}
