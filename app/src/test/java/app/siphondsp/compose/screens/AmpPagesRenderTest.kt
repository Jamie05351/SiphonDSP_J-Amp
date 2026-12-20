package app.siphondsp.compose.screens

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.view.drawToBitmap
import app.siphondsp.amp.AmpConnection
import app.siphondsp.amp.AmpDevice
import app.siphondsp.amp.AmpEqBand
import app.siphondsp.amp.AmpLink
import app.siphondsp.amp.AmpPairs
import androidx.compose.ui.test.performScrollTo
import org.junit.Assert.assertEquals
import app.siphondsp.amp.AmpOutput
import app.siphondsp.amp.AmpState
import app.siphondsp.amp.AmpSystem
import app.siphondsp.amp.Dtx480e
import app.siphondsp.compose.nav.AppNavigator
import app.siphondsp.compose.nav.LocalAppNavigator
import app.siphondsp.compose.nav.AlignmentWorkspace
import app.siphondsp.compose.nav.CrossoverWorkspace
import app.siphondsp.compose.nav.OutputWorkspace
import app.siphondsp.compose.theme.BmwDspTheme
import app.siphondsp.view.DspDestination
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** The DTX480E's pages with an amp's worth of settings showing: head unit and phone landscape. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w1280dp-h480dp-land-mdpi")
class AmpPagesRenderTest {
    @get:Rule val compose = createEmptyComposeRule()
    private var controller: ActivityController<ComponentActivity>? = null
    private val navigator = object : AppNavigator {
        override fun open(route: String) = Unit
        override fun openWorkspace(destination: DspDestination, page: Int) = Unit
        override fun back() = Unit
        override fun home() = Unit
    }

    private fun output(i: Int) = AmpOutput(
        bands = List(Dtx480e.EQ_BANDS) { b ->
            AmpEqBand(listOf(20, 25, 31, 40, 50, 63, 80, 100, 125, 160, 200, 250, 315, 400, 500, 630, 800, 1000, 1250, 1600, 2000, 2500, 3150, 4000, 5000, 6300, 8000, 10000, 12500, 16000, 20000)[b],
                if (b % 5 == i % 5) 570 else 600, 95, 0, 0)
        },
        on = i != 7, inverted = i == 3, gain = 40 + i, delay = i * 37, phase = (i * 45) % 360,
        hpFreq = if (i < 2) 3500 else 80, hpType = 0, hpSlope = 3,
        lpFreq = if (i >= 6) 80 else 20000, lpType = 0, lpSlope = if (i >= 6) 3 else 8,
        mix = List(Dtx480e.MIXER_INPUTS) { if (it == i % 2) 100 else 0 },
    )

    @Before
    fun connected() {
        AmpSelection.output = 0
        // First, so its read of the saved links can't replace the links shown below.
        AmpLink.init(androidx.test.core.app.ApplicationProvider.getApplicationContext())
        AmpLink.showForTest(
            AmpState(
                connection = AmpConnection.READY,
                device = AmpDevice("DTX480E", "00:11:22:33:44:55"),
                firmware = "DSP-680-31EQ-V1.0",
                outputs = List(Dtx480e.OUTPUTS) { output(it) },
                system = AmpSystem(
                    main = byteArrayOf(5, 0, 50, 0, 0, 1, 0, 0),
                    sourceLevels = byteArrayOf(80, 80, 80, 80, 80, 80, 0, 0),
                    speakers = ByteArray(32).also { s -> listOf(1, 7, 2, 8, 3, 9, 22, 23).forEachIndexed { i, r -> s[i] = r.toByte() } },
                ),
                links = setOf(AmpPairs.key(0, 1)),
            ),
        )
    }

    @After
    fun disconnected() {
        close()
        AmpLink.showForTest(AmpState())
    }

    private fun close() {
        controller?.pause()?.stop()?.destroy()
        controller = null
    }

    private fun open(content: @Composable () -> Unit) {
        val c = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        controller = c
        c.get().setContent { BmwDspTheme { CompositionLocalProvider(LocalAppNavigator provides navigator) { content() } } }
        compose.waitForIdle()
    }

    private fun tab(name: String, headUnit: Boolean) {
        if (headUnit) compose.onNodeWithText(name).performClick() else compose.onNodeWithText("›").performClick()
        compose.waitForIdle()
    }

    private fun walk(prefix: String, headUnit: Boolean) {
        open { OutputWorkspace() }
        repeat(3) { tab("AMP", headUnit) }
        compose.onNodeWithText("Connected to DTX480E").assertExists()
        compose.onAllNodesWithText("USB")[0].assertExists()
        saveRender("$prefix-connect")
        compose.onNodeWithContentDescription("Output 1 role").performScrollTo()
        compose.onNodeWithText("INPUT LEVELS").assertExists()
        compose.waitForIdle()
        saveRender("$prefix-setup")
        // Output 3 (FL MID) → C TW, with the role's crossover.
        compose.onNodeWithContentDescription("Output 3 role").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Output 3 plays:").assertExists()
        compose.onNodeWithText("C TW").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Role + defaults").performClick()
        compose.waitForIdle()
        assertEquals(19, AmpLink.state.value.system?.role(2))
        assertEquals(4000, AmpLink.state.value.outputs[2]?.hpFreq)
        tab("AMP MIX", headUnit)
        compose.onNodeWithText("USB L").assertExists()
        compose.onNodeWithText("HI 1 → 1 FL TW").assertExists()
        saveRender("$prefix-mix")
        close()

        open { AlignmentWorkspace(1) }
        compose.onAllNodesWithText("POLARITY")[0].assertExists()
        compose.onNodeWithText("1 FL TW ⇄").assertExists()
        compose.onNodeWithText("LINK ⇄ 2 FR TW").assertExists()
        compose.onNodeWithText("PHASE TRIM").assertExists()
        saveRender("$prefix-output")
        // Linked: a level step on 1 FL TW follows to 2 FR TW; delay doesn't.
        AmpLink.setOutput(0) { it.copy(gain = it.gain + 3, delay = 100) }
        assertEquals(44, AmpLink.state.value.outputs[1]?.gain)
        assertEquals(37, AmpLink.state.value.outputs[1]?.delay)
        close()

        open { CrossoverWorkspace() }
        tab("AMP", headUnit)
        compose.onNodeWithText("HIGH PASS").assertExists()
        compose.onNodeWithText("LOW PASS").assertExists()
        saveRender("$prefix-xover")
        close()

        val c = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        controller = c
        val holder = app.siphondsp.compose.state.PeqStateHolder(c.get())
        c.get().setContent {
            BmwDspTheme { CompositionLocalProvider(LocalAppNavigator provides navigator) { PeqWorkspaceLayout(holder, showSpectrum = false) } }
        }
        compose.waitForIdle()
        compose.onNodeWithText("AMP").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("amp-eq-graph").assertExists()
        compose.onNodeWithTag("amp-eq-band-bar").assertExists()
        saveRender("$prefix-eq")
        compose.onNodeWithText("1 FL TW ⇄").assertExists()
        // A band chip opens its quick-edit panel; the toolbar's › moves to the next output.
        compose.onNodeWithContentDescription("Band 1").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("amp-eq-band-editor").assertExists()
        compose.onNodeWithText("BAND 1").assertExists()
        saveRender("$prefix-eq-band")
        compose.onNodeWithContentDescription("Next output").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("2 FR TW ⇄").assertExists()
    }

    @Test
    fun headUnitShowsEveryAmpPage() = walk("amp", headUnit = true)

    @Test
    @Config(qualifiers = "w800dp-h400dp-land-mdpi")
    fun phoneLandscapeShowsEveryAmpPage() = walk("phone-amp", headUnit = false)

    private fun saveRender(name: String) {
        val bitmap = controller!!.get().window.decorView.drawToBitmap()
        val directory = File("build/reports/tests/amp-renders").apply { mkdirs() }
        File(directory, "$name.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }
}
