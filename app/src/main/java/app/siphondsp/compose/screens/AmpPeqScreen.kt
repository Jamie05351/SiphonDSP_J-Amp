package app.siphondsp.compose.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import app.siphondsp.R
import app.siphondsp.amp.AmpConnection
import app.siphondsp.amp.AmpEqBand
import app.siphondsp.amp.AmpLink
import app.siphondsp.amp.Dtx480e
import app.siphondsp.compose.controls.GlassButton
import app.siphondsp.compose.controls.GlassButtonKind
import app.siphondsp.compose.controls.GlassDialog
import app.siphondsp.compose.controls.GlassDialogText
import app.siphondsp.compose.controls.GlassDivider
import app.siphondsp.compose.controls.GlassItem
import app.siphondsp.compose.controls.GlassMenu
import app.siphondsp.compose.controls.GlassNote
import app.siphondsp.compose.controls.StepMath
import app.siphondsp.compose.controls.bmwFocusRing
import app.siphondsp.compose.theme.BmwDspTheme
import app.siphondsp.fragment.PeqDialogs
import app.siphondsp.model.BmwPeqState
import app.siphondsp.model.NativeBmwDspValues
import app.siphondsp.model.ParametricEqBand
import app.siphondsp.model.ParametricEqBandList
import app.siphondsp.view.isHeadUnitDisplay
import java.util.Locale
import java.util.UUID
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.roundToInt

/*
 * PEQ › AMP: the DTX480E's EQ for one output, laid out as the Pre EQ page is: the response graph
 * with a node per band, the selected band's quick-edit panel beside it, and a chip per band along
 * the bottom. The amp's EQ is 31 fixed peaking bands per output, so what the Pre EQ has for a
 * filter bank it builds (add, delete, duplicate, reorder, type, channel, bypass, preamp) isn't here.
 * The output is picked on the toolbar (AmpEqOutputPicker).
 */

/** The amp's EQ for the selected output: graph, quick-edit panel and band chips. */
@Composable
fun AmpEqPage(modifier: Modifier = Modifier) = BmwDspTheme {
    val state = rememberAmpState()
    val context = LocalContext.current
    val output = AmpSelection.output
    val out = state.outputs.getOrNull(output)
    if (out == null || !state.ready) {
        Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                if (state.connection == AmpConnection.LOADING) "Reading the amp's settings…" else "Connect the amp first: Output › AMP.",
                color = PeqMutedText,
                fontSize = 18.sp,
            )
        }
        return@BmwDspTheme
    }
    val bands = out.bands
    // A saved band is not an instruction to open the panel on entry, as on the Pre EQ.
    var editing by rememberSaveable { mutableStateOf<Int?>(null) }
    val gutter = if (context.isHeadUnitDisplay()) PeqEdgeGutter else 8.dp
    val peq = remember(bands) { ampPeqState(bands) }
    val edit: (Int, AmpEqBand) -> Unit = { b, band -> AmpLink.setBand(output, b, band) }

    Column(modifier.fillMaxSize().padding(bottom = PeqBottomClearance), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (state.unrecognised) {
            Text("Read only: allow this amp on Output › AMP to change it.", color = PeqMutedText, fontSize = 13.sp)
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val wide = maxWidth >= 720.dp || (maxHeight < 360.dp && maxWidth >= 520.dp)
            val editorHeight = (maxHeight * 0.45f).coerceAtMost(260.dp)
            val graph: @Composable (Modifier) -> Unit = { m ->
                PeqGraph(
                    systemValues = AmpGraphValues,
                    peqState = peq,
                    selectedBandId = editing?.let(::ampBandUuid),
                    modifier = m.testTag("amp-eq-graph")
                        .clip(RoundedCornerShape(14.dp))
                        .border(1.5.dp, PeqControlBlue, RoundedCornerShape(14.dp))
                        .padding(top = 6.dp, start = 3.dp, end = 3.dp, bottom = 3.dp),
                    // One output: one curve. The phone's spectrum is the amp's input, not its
                    // output, so it isn't drawn under the amp's EQ.
                    channelDisplay = PeqChannelDisplay.LEFT,
                    showSpectrum = false,
                    showNodeCallout = false,
                    compactPlotPadding = true,
                    sampleRate = Dtx480e.SAMPLE_RATE.toDouble(),
                    onNodeTapped = { band -> ampBandIndex(band.uuid)?.let { editing = it } },
                    onSelectionCleared = { editing = null },
                    legendTitle = "AMP EQ",
                    showSumKey = false,
                )
            }
            val panel: @Composable (Int, Modifier) -> Unit = { index, m ->
                AmpBandInspector(bands, index, { editing = null }, { editing = it }, edit, m)
            }
            val open = editing?.takeIf { it in bands.indices }
            if (wide) {
                Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    graph(Modifier.weight(1f).fillMaxHeight())
                    if (open != null) panel(open, Modifier.width(PeqInspectorWidth + gutter).fillMaxHeight().padding(end = gutter))
                }
            } else {
                Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    graph(Modifier.weight(1f).fillMaxWidth())
                    if (open != null) panel(open, Modifier.heightIn(max = editorHeight).fillMaxWidth())
                }
            }
        }
        // The band bar, as the Pre EQ's filter bar: one chip per band, the shaped ones counted.
        val scroll = rememberScrollState()
        Row(
            Modifier.fillMaxWidth().height(64.dp).padding(end = gutter).testTag("amp-eq-band-bar"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Column {
                Text("BANDS", color = PeqMutedText, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                Text("${bands.count { !it.isFlat }}/${bands.size}", color = PeqControlText,
                    fontSize = 14.sp, fontFamily = FontFamily.Monospace)
            }
            Row(Modifier.weight(1f).fillMaxHeight().horizontalScroll(scroll), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                bands.forEachIndexed { index, band ->
                    AmpBandChip(index + 1, band, selected = index == editing, onClick = { editing = index })
                }
            }
        }
        // Bring the chip of a band picked on the graph or with ‹ › into view.
        LaunchedEffect(editing) {
            val index = editing ?: return@LaunchedEffect
            scroll.animateScrollTo((index * ChipPitchPx(context)).coerceAtMost(scroll.maxValue))
        }
    }
}

/** The quick-edit panel for band [index]: frequency, gain and width, width presets, and flat. */
@Composable
private fun AmpBandInspector(
    bands: List<AmpEqBand>,
    index: Int,
    onClose: () -> Unit,
    onSelect: (Int) -> Unit,
    onChange: (Int, AmpEqBand) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val dialogs = remember(context) { PeqDialogs(context) }
    val band = bands[index]
    val number = index + 1
    val colour = Color(peqFilterColor(index))
    fun set(next: AmpEqBand) = onChange(index, next)
    Column(
        modifier.fillMaxSize().testTag("amp-eq-band-editor")
            .clip(RoundedCornerShape(12.dp))
            .background(InspectorPanelFill)
            .border(1.dp, InspectorPanelEdge, RoundedCornerShape(12.dp))
            .padding(6.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Column {
            Row(Modifier.fillMaxWidth().height(44.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Column(Modifier.weight(1f)) {
                    Text("BAND $number", color = colour, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                    Text("AMP EQ · $number of ${bands.size}" + if (band.isFlat) " · FLAT" else "",
                        color = PeqMutedText, fontSize = 10.sp, maxLines = 1)
                }
                HeaderButton("‹", "Previous band", index > 0) { onSelect(index - 1) }
                HeaderButton("›", "Next band", index < bands.lastIndex) { onSelect(index + 1) }
                HeaderButton("✕", "Close band", true, onClose)
            }
            Spacer(Modifier.height(4.dp))
            Box(Modifier.fillMaxWidth().height(1.5.dp).background(colour.copy(alpha = .45f)))
        }
        InspectorParameter("Freq") {
            PeqNumericControl(
                "Frequency", formatFrequency(band.freqHz.toDouble()),
                onValueClick = {
                    dialogs.showValueInput("Frequency", band.freqHz.toDouble(), 20.0, 20_000.0, "Hz") { v ->
                        set(band.withFreq(v.roundToInt()))
                    }
                },
                onStep = { direction, times ->
                    var hz = band.freqHz.toDouble()
                    repeat(times) { hz = StepMath.nextFrequency(hz, direction) }
                    set(band.withFreq(hz.roundToInt()))
                },
                onCommit = {},
                modifier = Modifier.fillMaxWidth(), stepWidth = 40.dp, valueFontSize = 16.sp, height = InspectorRowHeight,
                rangeFraction = (log10(band.freqHz / 20.0) / 3.0).toFloat(), rangeColor = colour, pill = true,
                stepFill = InspectorButtonFill,
            )
        }
        InspectorParameter("Gain") {
            PeqNumericControl(
                "Gain", "${signed(band.gainDb.toDouble())} dB",
                onValueClick = {
                    dialogs.showValueInput("Gain", band.gainDb.toDouble(), -AMP_GAIN_DB, AMP_GAIN_DB, "dB") { v ->
                        set(band.withGainDb(v.toFloat()))
                    }
                },
                onStep = { direction, times ->
                    set(band.withGainDb(StepMath.next(band.gainDb, -AMP_GAIN_DB.toFloat()..AMP_GAIN_DB.toFloat(), GAIN_STEP_DB, direction, musical = false, times = times)))
                },
                onCommit = {},
                modifier = Modifier.fillMaxWidth(), stepWidth = 40.dp, valueFontSize = 16.sp, height = InspectorRowHeight,
                rangeFraction = ((band.gainDb + AMP_GAIN_DB) / (2 * AMP_GAIN_DB)).toFloat(), rangeCentred = true,
                rangeColor = colour, pill = true, stepFill = InspectorButtonFill,
            )
        }
        InspectorParameter("Oct") {
            PeqNumericControl(
                "Width", formatPeqValue(band.octaves.toDouble()),
                onValueClick = {
                    dialogs.showValueInput("Width", band.octaves.toDouble(), MIN_OCT.toDouble(), MAX_OCT.toDouble(), "oct") { v ->
                        set(band.withOctaves(v.toFloat()))
                    }
                },
                onStep = { direction, times ->
                    set(band.withOctaves(StepMath.next(band.octaves, MIN_OCT..MAX_OCT, OCT_STEP, direction, musical = false, times = times)))
                },
                onCommit = {},
                modifier = Modifier.fillMaxWidth(), stepWidth = 40.dp, valueFontSize = 16.sp, height = InspectorRowHeight,
                rangeFraction = (ln(band.octaves / MIN_OCT) / ln(MAX_OCT / MIN_OCT)),
                rangeColor = colour, trailing = "Q ${formatPeqValue(band.q.toDouble())}", pill = true,
                stepFill = InspectorButtonFill,
            )
        }
        // One-tap widths, as the Pre EQ's Q presets: a third, half, one, one and a half, two octaves.
        Row(Modifier.fillMaxWidth().padding(start = InspectorLabelWidth).height(32.dp),
            horizontalArrangement = Arrangement.spacedBy(TargetGap)) {
            OctavePresets.forEach { (label, oct) ->
                val selected = kotlin.math.abs(band.octaves - oct) < 0.006f
                SmallButton(label, { set(band.withOctaves(oct)) }, Modifier.weight(1f).fillMaxHeight(), selected)
            }
        }
        Row(Modifier.fillMaxWidth().height(InspectorRowHeight), horizontalArrangement = Arrangement.spacedBy(TargetGap)) {
            SmallButton("Flat (0 dB)", { set(band.withGainDb(0f)) }, Modifier.weight(1f).fillMaxHeight())
        }
    }
}

/** A 64dp band chip in the Pre EQ filter chip's look: number, frequency, gain and width. */
@Composable
private fun AmpBandChip(number: Int, band: AmpEqBand, selected: Boolean, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val colour = Color(peqFilterColor(number - 1))
    val shape = RoundedCornerShape(12.dp)
    Row(
        Modifier.width(ChipWidth).fillMaxHeight()
            .alpha(if (band.isFlat && !selected) .55f else 1f)
            .clip(shape)
            .background(Color(0xFF111216))
            .border(if (selected) 2.dp else 1.dp, if (selected) colour else Color(0xFF353840), shape)
            .clickable(interactionSource = source, indication = null, role = Role.Button, onClick = onClick)
            .bmwFocusRing(source)
            .semantics {
                this.selected = selected
                contentDescription = "Band $number" + if (band.isFlat) " flat" else ""
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.padding(start = 4.dp).width(3.dp).fillMaxHeight(.62f).clip(RoundedCornerShape(2.dp)).background(colour))
        Column(Modifier.weight(1f).padding(horizontal = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Text("%02d".format(Locale.ROOT, number), color = PeqControlText, fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace)
                Spacer(Modifier.weight(1f))
                Text("${formatPeqValue(band.octaves.toDouble())}oct", color = PeqMutedText, fontSize = 12.sp, maxLines = 1)
            }
            val hz = if (band.freqHz >= 1000) "${formatPeqValue(band.freqHz / 1000.0)}k" else "${band.freqHz}"
            Text("$hz ${signed(band.gainDb.toDouble())}", color = PeqMutedText, fontSize = 13.sp,
                fontFamily = FontFamily.Monospace, maxLines = 1)
        }
    }
}

// ---------------------------------------------------------------- toolbar

/**
 * The AMP toolbar's output picker, at the Pre EQ label's place: ‹ AMP · 1 FL TW ›, and a ⋯ menu to
 * link it with its L/R partner, copy its EQ to another output or set it flat. ⇄ marks a linked output.
 */
@Composable
internal fun AmpEqOutputPicker(modifier: Modifier = Modifier, showMenu: Boolean = true) {
    val state = rememberAmpState()
    val output = AmpSelection.output
    val name = ampOutputName(state, output)
    val partner = state.partner(output)
    val linked = state.linkedPartner(output) != null
    var more by remember { mutableStateOf(false) }
    var copyMenu by remember { mutableStateOf(false) }
    var confirmFlat by remember { mutableStateOf(false) }
    val usable = state.ready && state.outputs.getOrNull(output) != null
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        if (showMenu) Box(Modifier.width(44.dp).fillMaxHeight()) {
            PeqIconButton("⋯", "More: copy or flatten this output's EQ", { more = true }, Modifier.fillMaxSize(),
                enabled = usable && state.canWrite)
            GlassMenu(expanded = more, onDismissRequest = { more = false }) {
                if (partner != null) {
                    GlassItem(if (linked) "Unlink from ${ampOutputName(state, partner)}" else "Link with ${ampOutputName(state, partner)}") {
                        more = false; AmpLink.setLinked(output, !linked)
                    }
                    GlassDivider()
                }
                GlassItem("Copy this EQ to ›") { more = false; copyMenu = true }
                GlassDivider()
                GlassItem("Flat this output…", icon = R.drawable.ic_twotone_delete_24dp, danger = true) {
                    more = false; confirmFlat = true
                }
            }
            GlassMenu(expanded = copyMenu, onDismissRequest = { copyMenu = false }) {
                GlassNote("Copy ${name}'s 31 bands to:")
                for (target in 0 until Dtx480e.OUTPUTS) {
                    if (target == output) continue
                    GlassItem(ampOutputName(state, target)) {
                        copyMenu = false
                        val source = AmpLink.state.value.outputs.getOrNull(output) ?: return@GlassItem
                        AmpLink.setOutput(target, mirror = false) { it.copy(bands = source.bands) }
                    }
                }
            }
        }
        PickerArrow("‹", "Previous output", usable && output > 0) { AmpSelection.output = output - 1 }
        val shape = RoundedCornerShape(3.dp)
        Row(
            Modifier.weight(1f).fillMaxHeight().clip(shape).background(PeqControlBlue.copy(alpha = .55f))
                .border(2.5.dp, PeqControlBlue, shape).padding(horizontal = 8.dp)
                .semantics { contentDescription = "Amp output $name" },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        ) {
            Text("AMP", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.12.em, maxLines = 1)
            Text(if (!usable) "—" else if (linked) "$name ⇄" else name, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        PickerArrow("›", "Next output", usable && output < Dtx480e.OUTPUTS - 1) { AmpSelection.output = output + 1 }
    }
    if (confirmFlat) {
        val pair = state.linkedPartner(output)
        GlassDialog(
            title = if (pair != null) "Flat $name and ${ampOutputName(state, pair)}?" else "Flat output $name?",
            icon = R.drawable.ic_twotone_delete_24dp,
            danger = true,
            onDismissRequest = { confirmFlat = false },
            buttons = listOf(
                GlassButton("Cancel", GlassButtonKind.Cancel) { confirmFlat = false },
                GlassButton("Flat", GlassButtonKind.Danger) {
                    confirmFlat = false
                    for (o in listOfNotNull(output, pair)) {
                        AmpLink.setOutput(o, mirror = false) { out -> out.copy(bands = out.bands.map { it.withGainDb(0f) }) }
                    }
                },
            ),
        ) {
            GlassDialogText(
                if (pair != null) "Set all 31 bands of both linked outputs on the amp to 0 dB? Their frequencies and widths stay."
                else "Set all 31 of this output's bands on the amp to 0 dB? Their frequencies and widths stay.",
            )
        }
    }
}

@Composable
private fun PickerArrow(glyph: String, description: String, enabled: Boolean, onClick: () -> Unit) {
    PeqIconButton(glyph, description, onClick, Modifier.width(40.dp), enabled = enabled)
}

// ---------------------------------------------------------------- the graph's input

/** Each band's identity on the graph: fixed per band number, so a selection survives edits. */
private fun ampBandUuid(index: Int): UUID = UUID(AMP_BAND_UUID_HIGH, index.toLong())

private fun ampBandIndex(uuid: UUID): Int? =
    if (uuid.mostSignificantBits == AMP_BAND_UUID_HIGH) uuid.leastSignificantBits.toInt() else null

/** The output's 31 bands as the graph's filter bank: all peaking, on one channel. */
internal fun ampPeqState(bands: List<AmpEqBand>): BmwPeqState = BmwPeqState(
    enabled = true,
    preampDb = 0f,
    fullRangeBands = ParametricEqBandList().apply {
        bands.forEachIndexed { i, b ->
            add(ParametricEqBand(b.freqHz.toDouble(), b.gainDb.toDouble(), b.q.toDouble(), uuid = ampBandUuid(i)))
        }
    },
)

/**
 * The phone DSP's config with every stage but the EQ neutral, so the graph draws the amp's bands
 * alone: no tilt, Deep bass, headroom, output gains, convolver or channel mute.
 */
internal val AmpGraphValues: FloatArray = NativeBmwDspValues.DEFAULTS.copyOf().also { v ->
    v[NativeBmwDspValues.INDEX_ENABLED] = 1f
    v[NativeBmwDspValues.INDEX_MEASUREMENT_NEUTRAL] = 0f
    v[NativeBmwDspValues.INDEX_CHANNEL_MUTE] = 0f
    v[NativeBmwDspValues.INDEX_HEADROOM] = 0f
    v[NativeBmwDspValues.INDEX_HEADROOM_AUTO] = 0f
    v[NativeBmwDspValues.INDEX_TILT_ENABLED] = 0f
    v[NativeBmwDspValues.INDEX_DEEP_BASS_ENABLED] = 0f
    v[NativeBmwDspValues.INDEX_POST_GAIN_L] = 0f
    v[NativeBmwDspValues.INDEX_POST_GAIN_R] = 0f
    v[NativeBmwDspValues.INDEX_CONVOLVER_ENABLED] = 0f
}

private val AmpEqBand.isFlat: Boolean get() = level == Dtx480e.EQ_LEVEL_FLAT

private const val AMP_BAND_UUID_HIGH = 0x0D7A480E_00000000L
private const val AMP_GAIN_DB = 20.0
private const val GAIN_STEP_DB = 0.5f
private const val OCT_STEP = 0.05f
private const val MIN_OCT = 0.09f
private const val MAX_OCT = 3.0f
private val OctavePresets = listOf("⅓" to 0.33f, "½" to 0.5f, "1" to 1.0f, "1½" to 1.5f, "2" to 2.0f)
private val ChipWidth = 104.dp

/** One chip plus its gap, in pixels: where band n's chip starts in the bar. */
private fun ChipPitchPx(context: android.content.Context): Int =
    ((ChipWidth.value + 6f) * context.resources.displayMetrics.density).roundToInt()
