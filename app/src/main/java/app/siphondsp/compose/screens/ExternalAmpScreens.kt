package app.siphondsp.compose.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.siphondsp.amp.AmpConnection
import app.siphondsp.amp.AmpEqBand
import app.siphondsp.amp.AmpLink
import app.siphondsp.amp.AmpOutput
import app.siphondsp.amp.AmpState
import app.siphondsp.amp.Dtx480e
import app.siphondsp.compose.controls.BmwSegmentedControl
import app.siphondsp.compose.controls.CarUi
import app.siphondsp.compose.controls.DspColors
import app.siphondsp.compose.controls.GlassChip
import app.siphondsp.compose.controls.ValueStepper
import app.siphondsp.compose.controls.bmwFocusRing
import app.siphondsp.compose.theme.BmwDspTheme
import java.util.Locale
import kotlin.math.roundToInt

/*
 * The DTX480E's pages (over Bluetooth LE, see amp/AmpLink.kt), each in the workspace that did its
 * job before the amp took it over: its EQ in PEQ, its delay / level / polarity in Alignment, its
 * crossovers in Crossover, its source and volume in Output. Same steppers, segment toggles and
 * colours as the phone DSP's pages. Every value is set with −/+ steppers.
 */

private val AmpAccent = DspColors.Output

/** The amp output the PEQ, Alignment and Crossover amp pages edit: one choice across workspaces. */
internal object AmpSelection {
    var output by mutableIntStateOf(0)
}
private val PanelFill = Color(0xFF161A22)
private val PanelEdge = Color(0xFF2A3140)
private val Dim = Color(0xFF9AA3AE)
private val Warn = Color(0xFFFFB020)

@Composable
private fun rememberAmpState(): AmpState {
    val context = LocalContext.current
    remember { AmpLink.init(context) }
    val state by AmpLink.state.collectAsStateWithLifecycle()
    return state
}

// ---------------------------------------------------------------- AMP: connect, source, volume

/** Output › AMP: finding and connecting the amp, then its source, main volume and mute. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AmpConnectPage(modifier: Modifier = Modifier) = BmwDspTheme {
    val context = LocalContext.current
    val state = rememberAmpState()
    var granted by remember { mutableIntStateOf(if (AmpLink.hasPermissions(context)) 1 else 0) }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        granted = if (result.values.all { it }) 1 else 0
    }
    AmpPageColumn(modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(statusLine(state), color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            when {
                state.connection == AmpConnection.CONNECTING || state.connection == AmpConnection.LOADING || state.ready ->
                    GlassChip("DISCONNECT", { AmpLink.disconnect() }, arrow = false)
                granted == 0 -> GlassChip("ALLOW BLUETOOTH", { permissions.launch(AmpLink.requiredPermissions()) }, arrow = false, accent = AmpAccent)
                state.connection == AmpConnection.SCANNING -> GlassChip("STOP", AmpLink::stopScan, arrow = false)
                state.connection == AmpConnection.IDLE -> {
                    state.lastDevice?.let { last -> GlassChip("CONNECT ${last.name}", { AmpLink.connect(last) }, arrow = false, accent = AmpAccent) }
                    GlassChip("SCAN", AmpLink::startScan, arrow = false)
                }
            }
        }
        state.message?.let { Text(it, color = Warn, fontSize = CarUi.MinText, modifier = Modifier.padding(top = 6.dp)) }
        if (granted == 1 && !AmpLink.bluetoothOn()) {
            Text("Bluetooth is off: turn it on to find the amp.", color = Warn, fontSize = CarUi.MinText, modifier = Modifier.padding(top = 6.dp))
        }

        if (state.connection == AmpConnection.SCANNING || (state.connection == AmpConnection.IDLE && state.devices.isNotEmpty())) {
            Caption("Pick the amp (the DTX480E's own app shows the same name). Close that app first: the amp takes one connection.")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                state.devices.forEach { d -> GlassChip(d.name, { AmpLink.connect(d) }, arrow = false) }
            }
        }

        if (state.firmware != null) Caption("Firmware: ${state.firmware}")
        if (state.ready && state.unrecognised) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 6.dp)) {
                Text(
                    "This amp doesn't report the DTX480E's firmware, so nothing is sent to it yet.",
                    color = Warn, fontSize = CarUi.MinText, modifier = Modifier.weight(1f),
                )
                GlassChip("CONTROL ANYWAY", AmpLink::allowUnknownDevice, arrow = false, accent = Warn)
            }
        }
        if (state.system?.locked == true) Caption("A password is set in the amp's own app.")

        val system = state.system
        if (state.ready && system != null) {
            Spacer(Modifier.height(14.dp))
            AmpPanel {
                Label("SOURCE")
                BmwSegmentedControl(
                    options = Dtx480e.SOURCES,
                    selectedIndex = system.source,
                    onSelect = { i -> AmpLink.setSystem { it.withSource(i) } },
                    modifier = Modifier.fillMaxWidth(),
                    segmentHeight = 44.dp,
                    segmentGap = 4.dp,
                )
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    ValueStepper(
                        label = "Amp volume",
                        value = system.mainVolume.toFloat(),
                        valueRange = 0f..Dtx480e.MAIN_VOLUME_MAX.toFloat(),
                        step = 1f,
                        unit = "",
                        accentColor = AmpAccent,
                        onPreview = { v -> AmpLink.setSystem { it.withMainVolume(v.roundToInt()) } },
                        onCommit = { v -> AmpLink.setSystem { it.withMainVolume(v.roundToInt()) } },
                    )
                    Text("VOLUME", color = Dim, fontSize = CarUi.MinText)
                    Spacer(Modifier.weight(1f))
                    BmwSegmentedControl(
                        options = listOf("PLAY", "MUTE"),
                        selectedIndex = if (system.muted) 1 else 0,
                        onSelect = { i -> AmpLink.setSystem { it.withMuted(i == 1) } },
                        optionAccents = listOf(DspColors.Delay, DspColors.Comp),
                        modifier = Modifier.width(220.dp),
                        segmentHeight = 44.dp,
                        segmentGap = 4.dp,
                    )
                }
            }
        }
    }
}

private fun statusLine(s: AmpState): String = when (s.connection) {
    AmpConnection.IDLE -> "Amp not connected"
    AmpConnection.SCANNING -> "Looking for the amp…"
    AmpConnection.CONNECTING -> "Connecting to ${s.device?.name ?: "the amp"}…"
    AmpConnection.LOADING -> "Reading the amp's settings…"
    AmpConnection.READY -> "Connected to ${s.device?.name ?: "the amp"}"
}

// ---------------------------------------------------------------- OUTPUT: level, delay, phase

/** Alignment › AMP: the selected output's on/off, polarity, level and delay; the strip shows all eight. */
@Composable
fun AmpOutputPage(modifier: Modifier = Modifier) = BmwDspTheme {
    val state = rememberAmpState()
    val selected = AmpSelection.output
    val onSelect: (Int) -> Unit = { AmpSelection.output = it }
    AmpOutputsOr(state, modifier) {
        OutputStrip(state, selected, onSelect, DspColors.Delay) { o ->
            "${o.gain} · ${fmt(o.delayMs, 2)} ms${if (o.inverted) " · 180°" else ""}${if (!o.on) " · MUTE" else ""}"
        }
        val out = state.outputs[selected] ?: return@AmpOutputsOr
        Spacer(Modifier.height(12.dp))
        AmpPanel {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Label("OUTPUT")
                    BmwSegmentedControl(
                        options = listOf("ON", "MUTE"),
                        selectedIndex = if (out.on) 0 else 1,
                        onSelect = { i -> AmpLink.setOutput(selected) { it.copy(on = i == 0) } },
                        optionAccents = listOf(DspColors.Delay, DspColors.Comp),
                        segmentHeight = 44.dp,
                        segmentGap = 4.dp,
                    )
                }
                Column(Modifier.weight(1f)) {
                    Label("POLARITY")
                    BmwSegmentedControl(
                        options = listOf("0°", "180°"),
                        selectedIndex = if (out.inverted) 1 else 0,
                        onSelect = { i -> AmpLink.setOutput(selected) { it.copy(inverted = i == 1) } },
                        optionAccents = listOf(DspColors.Delay, DspColors.Comp),
                        segmentHeight = 44.dp,
                        segmentGap = 4.dp,
                    )
                }
            }
            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Label("LEVEL (AMP SCALE 0–${Dtx480e.OUTPUT_GAIN_MAX})")
                    ValueStepper(
                        label = "Output level",
                        value = out.gain.toFloat(),
                        valueRange = 0f..Dtx480e.OUTPUT_GAIN_MAX.toFloat(),
                        step = 1f,
                        unit = "",
                        accentColor = DspColors.Delay,
                        onPreview = { v -> AmpLink.setOutput(selected) { it.copy(gain = v.roundToInt()) } },
                        onCommit = { v -> AmpLink.setOutput(selected) { it.copy(gain = v.roundToInt()) } },
                    )
                }
                Column(Modifier.weight(1f)) {
                    Label("DELAY  ·  ${distanceCm(out.delay)} cm")
                    ValueStepper(
                        label = "Output delay",
                        value = out.delayMs,
                        valueRange = 0f..Dtx480e.DELAY_MAX_SAMPLES * 1000f / Dtx480e.SAMPLE_RATE,
                        step = 0.02f,
                        unit = "ms",
                        accentColor = DspColors.Delay,
                        onPreview = { v -> AmpLink.setOutput(selected) { it.copy(delay = msToSamples(v)) } },
                        onCommit = { v -> AmpLink.setOutput(selected) { it.copy(delay = msToSamples(v)) } },
                    )
                }
            }
        }
    }
}

private fun msToSamples(ms: Float): Int = (ms * Dtx480e.SAMPLE_RATE / 1000f).roundToInt().coerceIn(0, Dtx480e.DELAY_MAX_SAMPLES)

/** Sound travels about 34.3 cm per ms. */
private fun distanceCm(samples: Int): Int = (samples * 34_300f / Dtx480e.SAMPLE_RATE).roundToInt()

// ---------------------------------------------------------------- XOVER: high pass and low pass

/** Crossover › AMP: the selected output's high-pass and low-pass filters. */
@Composable
fun AmpCrossoverPage(modifier: Modifier = Modifier) = BmwDspTheme {
    val state = rememberAmpState()
    val selected = AmpSelection.output
    val onSelect: (Int) -> Unit = { AmpSelection.output = it }
    AmpOutputsOr(state, modifier) {
        OutputStrip(state, selected, onSelect, DspColors.Xover) { o ->
            "${if (o.hpSlope == Dtx480e.XOVER_SLOPE_OFF) "—" else "${o.hpFreq}"} → ${if (o.lpSlope == Dtx480e.XOVER_SLOPE_OFF) "—" else "${o.lpFreq}"} Hz"
        }
        val out = state.outputs[selected] ?: return@AmpOutputsOr
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            FilterPanel(
                title = "HIGH PASS",
                freq = out.hpFreq,
                type = out.hpType,
                slope = out.hpSlope,
                accent = DspColors.Xover,
                modifier = Modifier.weight(1f),
                onChange = { f, t, s -> AmpLink.setOutput(selected) { it.copy(hpFreq = f, hpType = t, hpSlope = s) } },
            )
            FilterPanel(
                title = "LOW PASS",
                freq = out.lpFreq,
                type = out.lpType,
                slope = out.lpSlope,
                accent = DspColors.XoverLow,
                modifier = Modifier.weight(1f),
                onChange = { f, t, s -> AmpLink.setOutput(selected) { it.copy(lpFreq = f, lpType = t, lpSlope = s) } },
            )
        }
    }
}

@Composable
private fun FilterPanel(
    title: String,
    freq: Int,
    type: Int,
    slope: Int,
    accent: Color,
    onChange: (freq: Int, type: Int, slope: Int) -> Unit,
    modifier: Modifier,
) {
    val off = slope !in 0..7
    AmpPanel(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, color = accent, fontSize = CarUi.MinText, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            BmwSegmentedControl(
                options = listOf("ON", "OFF"),
                selectedIndex = if (off) 1 else 0,
                // Back on at 24 dB/oct, the amp app's default slope.
                onSelect = { i -> onChange(freq, type, if (i == 1) Dtx480e.XOVER_SLOPE_OFF else 3) },
                optionAccents = listOf(accent, Dim),
                modifier = Modifier.width(150.dp),
                segmentHeight = 40.dp,
                segmentGap = 4.dp,
            )
        }
        Spacer(Modifier.height(10.dp))
        ValueStepper(
            label = "$title frequency",
            value = freq.toFloat(),
            valueRange = 20f..20_000f,
            step = 1f,
            unit = "Hz",
            accentColor = accent,
            enabled = !off,
            onPreview = { v -> onChange(v.roundToInt(), type, slope) },
            onCommit = { v -> onChange(v.roundToInt(), type, slope) },
        )
        Spacer(Modifier.height(10.dp))
        BmwSegmentedControl(
            options = Dtx480e.FILTER_TYPES,
            selectedIndex = type.coerceIn(0, Dtx480e.FILTER_TYPES.size - 1),
            onSelect = { i -> if (!off) onChange(freq, i, slope) },
            optionAccents = List(Dtx480e.FILTER_TYPES.size) { accent },
            modifier = Modifier.fillMaxWidth(),
            segmentHeight = 40.dp,
            segmentGap = 4.dp,
        )
        Spacer(Modifier.height(10.dp))
        ValueStepper(
            label = "$title slope",
            value = if (off) 24f else (slope + 1) * 6f,
            valueRange = 6f..48f,
            step = 6f,
            unit = "dB/oct",
            accentColor = accent,
            enabled = !off,
            onPreview = { v -> onChange(freq, type, (v / 6f).roundToInt() - 1) },
            onCommit = { v -> onChange(freq, type, (v / 6f).roundToInt() - 1) },
        )
    }
}

// ---------------------------------------------------------------- EQ: 31 bands per output

/** PEQ's AMP view: the selected output's 31 parametric bands, one row each. */
@Composable
fun AmpEqPage(modifier: Modifier = Modifier) = BmwDspTheme {
    val state = rememberAmpState()
    val selected = AmpSelection.output
    val onSelect: (Int) -> Unit = { AmpSelection.output = it }
    AmpOutputsOr(state, modifier) {
        OutputStrip(state, selected, onSelect, DspColors.Peq) { o ->
            val active = o.bands.count { it.level != Dtx480e.EQ_LEVEL_FLAT }
            if (active == 0) "flat" else "$active bands"
        }
        val out = state.outputs[selected] ?: return@AmpOutputsOr
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("#", color = Dim, fontSize = CarUi.MinDenseText, modifier = Modifier.width(BandLabelWidth))
            Text("FREQUENCY", color = Dim, fontSize = CarUi.MinDenseText, modifier = Modifier.width(BandStepperWidth))
            Text("GAIN", color = Dim, fontSize = CarUi.MinDenseText, modifier = Modifier.width(BandStepperWidth))
            Text("WIDTH (OCT)", color = Dim, fontSize = CarUi.MinDenseText, modifier = Modifier.weight(1f))
            GlassChip(
                "FLAT",
                { AmpLink.setOutput(selected) { o -> o.copy(bands = o.bands.map { it.copy(level = Dtx480e.EQ_LEVEL_FLAT) }) } },
                arrow = false,
            )
        }
        LazyColumn(Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(Dtx480e.EQ_BANDS, key = { it }) { b ->
                EqBandRow(b, out.bands[b]) { AmpLink.setBand(selected, b, it) }
            }
        }
    }
}

private val BandLabelWidth = 44.dp
private val BandBoxWidth = 76.dp
private val BandStepperWidth = 172.dp

@Composable
private fun EqBandRow(index: Int, band: AmpEqBand, onChange: (AmpEqBand) -> Unit) {
    val flat = band.level == Dtx480e.EQ_LEVEL_FLAT
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("${index + 1}", color = if (flat) Dim else DspColors.Peq, fontSize = CarUi.MinText, fontWeight = FontWeight.Bold, modifier = Modifier.width(BandLabelWidth))
        ValueStepper(
            label = "Band ${index + 1} frequency",
            value = band.freqHz.toFloat(),
            valueRange = 20f..20_000f,
            step = 1f,
            unit = "Hz",
            accentColor = DspColors.Peq,
            boxWidth = BandBoxWidth,
            textSize = 17.sp,
            onPreview = { onChange(band.withFreq(it.roundToInt())) },
            onCommit = { onChange(band.withFreq(it.roundToInt())) },
            modifier = Modifier.width(BandStepperWidth),
        )
        ValueStepper(
            label = "Band ${index + 1} gain",
            value = band.gainDb,
            valueRange = -20f..20f,
            step = 0.1f,
            unit = "dB",
            accentColor = DspColors.BandMagenta,
            boxWidth = BandBoxWidth,
            textSize = 17.sp,
            onPreview = { onChange(band.withGainDb(it)) },
            onCommit = { onChange(band.withGainDb(it)) },
            modifier = Modifier.width(BandStepperWidth),
        )
        ValueStepper(
            label = "Band ${index + 1} width",
            value = band.octaves,
            valueRange = 0.09f..3.00f,
            step = 0.01f,
            unit = "oct",
            accentColor = DspColors.Peq,
            boxWidth = BandBoxWidth,
            textSize = 17.sp,
            onPreview = { onChange(band.withOctaves(it)) },
            onCommit = { onChange(band.withOctaves(it)) },
            modifier = Modifier.width(BandStepperWidth),
        )
        Text("Q ${fmt(band.q, 2)}", color = Dim, fontSize = CarUi.MinDenseText, maxLines = 1)
    }
}

// ---------------------------------------------------------------- shared pieces

/** The eight outputs side by side, each with its role and a summary; tap one to edit it. */
@Composable
private fun OutputStrip(
    state: AmpState,
    selected: Int,
    onSelect: (Int) -> Unit,
    accent: Color,
    summary: (AmpOutput) -> String,
) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (i in 0 until Dtx480e.OUTPUTS) {
            val out = state.outputs[i]
            val on = i == selected
            val source = remember { MutableInteractionSource() }
            val shape = RoundedCornerShape(10.dp)
            Column(
                Modifier
                    .weight(1f)
                    .heightIn(min = CarUi.MinTouch + 8.dp)
                    .clip(shape)
                    .background(if (on) accent.copy(alpha = 0.22f) else PanelFill)
                    .border(if (on) 2.dp else 1.dp, if (on) accent else PanelEdge, shape)
                    .clickable(interactionSource = source, indication = null, role = Role.Tab) { onSelect(i) }
                    .bmwFocusRing(source, cornerRadius = 10.dp)
                    .padding(horizontal = 6.dp, vertical = 5.dp),
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    "${i + 1} ${Dtx480e.roleLabel(state.system?.role(i) ?: 0)}",
                    color = if (on) Color.White else Color(0xFFD7DCE2),
                    fontSize = CarUi.MinDenseText,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    out?.let(summary) ?: "—",
                    color = if (on) accent else Dim,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** [content] once the amp's outputs are read, else a line pointing to the AMP page. */
@Composable
private fun AmpOutputsOr(state: AmpState, modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    AmpPageColumn(modifier) {
        if (state.outputs.any { it == null } || !state.ready) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    if (state.connection == AmpConnection.LOADING) "Reading the amp's settings…" else "Connect the amp first: Output › AMP.",
                    color = Dim,
                    fontSize = 18.sp,
                )
            }
        } else {
            if (state.unrecognised) Caption("Read only: allow this amp on Output › AMP to change it.")
            content()
        }
    }
}

@Composable
private fun AmpPageColumn(modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 10.dp), content = content)
}

@Composable
private fun AmpPanel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier.fillMaxWidth().clip(shape).background(PanelFill).border(1.dp, PanelEdge, shape).padding(14.dp),
        content = content,
    )
}

@Composable
private fun Label(text: String) {
    Text(text, color = Dim, fontSize = CarUi.MinDenseText, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(bottom = 6.dp))
}

@Composable
private fun Caption(text: String, top: Dp = 8.dp) {
    Text(text, color = Dim, fontSize = CarUi.MinDenseText, modifier = Modifier.padding(top = top))
}

private fun fmt(v: Float, decimals: Int) = String.format(Locale.ENGLISH, "%.${decimals}f", v)
