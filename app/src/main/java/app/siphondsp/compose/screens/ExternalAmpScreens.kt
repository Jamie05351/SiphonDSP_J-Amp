package app.siphondsp.compose.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.siphondsp.R
import app.siphondsp.amp.AmpConnection
import app.siphondsp.amp.AmpLink
import app.siphondsp.amp.AmpOutput
import app.siphondsp.amp.AmpRoles
import app.siphondsp.amp.AmpState
import app.siphondsp.amp.AmpSystem
import app.siphondsp.amp.Dtx480e
import app.siphondsp.compose.controls.BmwSegmentedControl
import app.siphondsp.compose.controls.CarUi
import app.siphondsp.compose.controls.DspColors
import app.siphondsp.compose.controls.GlassButton
import app.siphondsp.compose.controls.GlassButtonKind
import app.siphondsp.compose.controls.GlassChip
import app.siphondsp.compose.controls.GlassDialog
import app.siphondsp.compose.controls.GlassDialogText
import app.siphondsp.compose.controls.GlassItem
import app.siphondsp.compose.controls.GlassMenu
import app.siphondsp.compose.controls.GlassNote
import app.siphondsp.compose.controls.ValueStepper
import app.siphondsp.compose.controls.bmwFocusRing
import app.siphondsp.compose.theme.BmwDspTheme
import app.siphondsp.usbaudio.UsbAudioProbe
import app.siphondsp.view.isHeadUnitDisplay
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
internal fun rememberAmpState(): AmpState {
    val context = LocalContext.current
    remember { AmpLink.init(context) }
    val state by AmpLink.state.collectAsStateWithLifecycle()
    return state
}

// ---------------------------------------------------------------- AMP: connect, source, volume

/**
 * Output › AMP: connecting the amp (by USB when it's plugged in, else a Bluetooth scan), then its
 * source, main volume and mute.
 */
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
                state.connection == AmpConnection.IDLE && AmpLink.usbAmp() != null -> {
                    GlassChip("CONNECT USB", { AmpLink.usbAmp()?.let(AmpLink::connectUsb) }, arrow = false, accent = AmpAccent)
                    if (granted == 1) GlassChip("SCAN", AmpLink::startScan, arrow = false)
                }
                granted == 0 -> GlassChip("ALLOW BLUETOOTH", { permissions.launch(AmpLink.requiredPermissions()) }, arrow = false, accent = AmpAccent)
                state.connection == AmpConnection.SCANNING -> GlassChip("STOP", AmpLink::stopScan, arrow = false)
                state.connection == AmpConnection.IDLE -> {
                    state.lastDevice?.let { last -> GlassChip("CONNECT ${last.name}", { AmpLink.connect(last) }, arrow = false, accent = AmpAccent) }
                    GlassChip("SCAN", AmpLink::startScan, arrow = false)
                }
            }
        }
        state.message?.let { Text(it, color = Warn, fontSize = CarUi.MinText, modifier = Modifier.padding(top = 6.dp)) }
        if (granted == 1 && !AmpLink.bluetoothOn() && state.device?.usb != true) {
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
            Spacer(Modifier.height(12.dp))
            InputLevelsPanel(system)
            Spacer(Modifier.height(12.dp))
            SpeakerRolesPanel(state, system)
        }
        Spacer(Modifier.height(12.dp))
        UsbAudioPanel()
    }
}

/**
 * The USB audio devices plugged in and what each can play: the first step towards the app driving
 * the amp's USB audio input itself. Reading them doesn't take them from Android.
 */
@Composable
private fun UsbAudioPanel() {
    val context = LocalContext.current
    val reports by UsbAudioProbe.reports.collectAsStateWithLifecycle()
    AmpPanel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { Label("USB AUDIO OUTPUT") }
            GlassChip(if (reports == null) "READ USB AUDIO" else "READ AGAIN", { UsbAudioProbe.probe(context) }, arrow = false, accent = AmpAccent)
        }
        val list = reports
        when {
            list == null -> Caption("Reads what the amp's USB audio input can play: rates, bit depths and how it keeps time.")
            list.isEmpty() -> Caption("No USB audio device is plugged in.")
            else -> for (report in list) {
                Column(Modifier.padding(top = 8.dp)) {
                    for ((i, line) in report.lines().withIndex()) {
                        Text(line, color = if (i == 0) Color.White else Dim, fontSize = CarUi.MinText)
                    }
                }
            }
        }
    }
}

/** Each source's input level into the amp (its app's "Input Source volume"), three to a row. */
@Composable
private fun InputLevelsPanel(system: AmpSystem) {
    AmpPanel {
        Label("INPUT LEVELS")
        for (row in Dtx480e.SOURCES.indices.chunked(3)) {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.padding(bottom = 8.dp)) {
                for (source in row) {
                    Column(Modifier.weight(1f)) {
                        Text(Dtx480e.SOURCES[source], color = Dim, fontSize = CarUi.MinDenseText, modifier = Modifier.padding(bottom = 4.dp))
                        ValueStepper(
                            label = "${Dtx480e.SOURCES[source]} input level",
                            value = system.inputLevel(source).toFloat(),
                            valueRange = 0f..Dtx480e.INPUT_LEVEL_MAX.toFloat(),
                            step = 1f,
                            unit = "",
                            accentColor = AmpAccent,
                            onPreview = { v -> AmpLink.setSystem { it.withInputLevel(source, v.roundToInt()) } },
                            onCommit = { v -> AmpLink.setSystem { it.withInputLevel(source, v.roundToInt()) } },
                        )
                    }
                }
            }
        }
    }
}

/**
 * Each output's speaker role: tap an output, pick its role. Roles another output's role conflicts
 * with are greyed out, as in the amp's app; a new role can also bring that role's crossover and mix.
 */
@Composable
private fun SpeakerRolesPanel(state: AmpState, system: AmpSystem) {
    val roles = List(Dtx480e.OUTPUTS) { system.role(it) }
    var menuFor by remember { mutableIntStateOf(-1) }
    var pending by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    AmpPanel {
        Label("SPEAKER ROLES")
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (output in 0 until Dtx480e.OUTPUTS) {
                Box(Modifier.weight(1f)) {
                    val shape = RoundedCornerShape(10.dp)
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = CarUi.MinTouch + 8.dp)
                            .clip(shape)
                            .background(PanelFill)
                            .border(1.dp, PanelEdge, shape)
                            .clickable(enabled = state.canWrite, role = Role.Button) { menuFor = output }
                            .padding(horizontal = 6.dp, vertical = 5.dp)
                            .semantics { contentDescription = "Output ${output + 1} role" },
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Text("OUT ${output + 1}", color = Dim, fontSize = 12.sp, maxLines = 1)
                        Text(
                            Dtx480e.roleLabel(roles[output]),
                            color = Color.White, fontSize = CarUi.MinDenseText, fontWeight = FontWeight.Bold,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    GlassMenu(expanded = menuFor == output, onDismissRequest = { menuFor = -1 }) {
                        GlassNote("Output ${output + 1} plays:")
                        Dtx480e.SPEAKER_ROLES.forEachIndexed { role, label ->
                            GlassItem(
                                if (role == 0) "Unused" else label,
                                enabled = AmpRoles.allowed(roles, output, role),
                                checked = role == roles[output],
                            ) {
                                menuFor = -1
                                if (role != roles[output]) pending = output to role
                            }
                        }
                    }
                }
            }
        }
        Caption("A role another output's role covers is greyed out (FL FULL covers FL TW, FL MID and FL WOOF). Roles pair the L/R link.")
    }
    pending?.let { (output, role) ->
        val name = "${output + 1} ${Dtx480e.roleLabel(role)}"
        GlassDialog(
            title = "Output ${output + 1} → ${Dtx480e.roleLabel(role)}",
            icon = R.drawable.ic_twotone_settings_backup_restore_24dp,
            onDismissRequest = { pending = null },
            buttons = listOf(
                GlassButton("Cancel", GlassButtonKind.Cancel) { pending = null },
                GlassButton("Role only", GlassButtonKind.Primary) { pending = null; AmpLink.setRole(output, role, defaults = false) },
                GlassButton("Role + defaults", GlassButtonKind.Primary) { pending = null; AmpLink.setRole(output, role, defaults = true) },
            ),
        ) {
            GlassDialogText(
                "\"Role + defaults\" also sets $name's crossover and input mix to what the amp's app gives that role, " +
                    "replacing their current settings. \"Role only\" keeps them.",
            )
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

/**
 * Alignment › AMP: the selected output's on/off, polarity, L/R link, level, delay and phase trim; the
 * strip shows all eight, ⇄ marking a linked pair.
 */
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
        val partner = state.partner(selected)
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
                Column(Modifier.weight(1f)) {
                    if (partner == null) {
                        Label("LINK")
                        Box(Modifier.height(44.dp), contentAlignment = Alignment.CenterStart) {
                            Text("No L/R partner", color = Dim, fontSize = CarUi.MinDenseText)
                        }
                    } else {
                        Label("LINK ⇄ ${ampOutputName(state, partner)}")
                        BmwSegmentedControl(
                            options = listOf("OFF", "ON"),
                            selectedIndex = if (state.linkedPartner(selected) != null) 1 else 0,
                            onSelect = { i -> AmpLink.setLinked(selected, i == 1) },
                            optionAccents = listOf(Dim, DspColors.Delay),
                            segmentHeight = 44.dp,
                            segmentGap = 4.dp,
                        )
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Label("LEVEL (0–${Dtx480e.OUTPUT_GAIN_MAX})")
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
                    Label("DELAY · ${distanceCm(out.delay)} cm")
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
                Column(Modifier.weight(1f)) {
                    Label("PHASE TRIM")
                    ValueStepper(
                        label = "Output phase trim",
                        value = out.phase.toFloat(),
                        valueRange = 0f..Dtx480e.PHASE_MAX.toFloat(),
                        step = 1f,
                        unit = "°",
                        accentColor = DspColors.Delay,
                        onPreview = { v -> AmpLink.setOutput(selected) { it.copy(phase = v.roundToInt()) } },
                        onCommit = { v -> AmpLink.setOutput(selected) { it.copy(phase = v.roundToInt()) } },
                    )
                }
            }
            state.linkedPartner(selected)?.let { p ->
                Caption("Linked: level, polarity, crossover and EQ steps follow to ${ampOutputName(state, p)}. Mute, delay and phase stay per side.", top = 12.dp)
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

// ---------------------------------------------------------------- MIX: inputs into each output

/**
 * Output › AMP MIX: the amp's input mixer as a matrix, the eight outputs down the side and the 14
 * inputs across, each cell an input's level (0-100) in that output. Tap a cell, then set it with
 * the stepper below (or 0 / 50 / 100). The row picked is the output the other amp pages edit.
 */
@Composable
fun AmpMixerPage(modifier: Modifier = Modifier) = BmwDspTheme {
    val state = rememberAmpState()
    val output = AmpSelection.output
    var input by rememberSaveable { mutableIntStateOf(0) }
    AmpOutputsOr(state, modifier) {
        val headUnit = LocalContext.current.isHeadUnitDisplay()
        val inputs = Dtx480e.MIXER_LABELS
        // Room for 14 columns on the head unit; a phone scrolls them under a fixed output column.
        val cellWidth = if (headUnit) 72.dp else 56.dp
        val scroll = rememberScrollState()
        Column(Modifier.weight(1f).fillMaxWidth().padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("OUTPUT", color = Dim, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.width(MixRowLabelWidth))
                Row(Modifier.horizontalScroll(scroll), horizontalArrangement = Arrangement.spacedBy(MixGap)) {
                    inputs.forEachIndexed { i, label ->
                        Text(label, color = if (i == input) Color.White else Dim, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                            textAlign = TextAlign.Center, maxLines = 1, modifier = Modifier.width(cellWidth))
                    }
                }
            }
            for (o in 0 until Dtx480e.OUTPUTS) {
                val out = state.outputs[o] ?: continue
                Row(Modifier.fillMaxWidth().weight(1f), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        ampOutputName(state, o),
                        color = if (o == output) Color.White else Color(0xFFD7DCE2),
                        fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.width(MixRowLabelWidth),
                    )
                    Row(Modifier.fillMaxHeight().horizontalScroll(scroll), horizontalArrangement = Arrangement.spacedBy(MixGap)) {
                        inputs.indices.forEach { i ->
                            MixCell(out.mix[i], selected = o == output && i == input, Modifier.width(cellWidth).fillMaxHeight()) {
                                AmpSelection.output = o
                                input = i
                            }
                        }
                    }
                }
            }
        }
        val level = state.outputs[output]?.mix?.getOrNull(input) ?: 0
        fun set(v: Int) = AmpLink.setOutput(output) { o ->
            o.copy(mix = o.mix.toMutableList().also { it[input] = v.coerceIn(0, Dtx480e.MIX_MAX) })
        }
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                "${inputs[input]} → ${ampOutputName(state, output)}",
                color = Color.White, fontSize = CarUi.MinText, fontWeight = FontWeight.Bold, maxLines = 1,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
            ValueStepper(
                label = "Mix level",
                value = level.toFloat(),
                valueRange = 0f..Dtx480e.MIX_MAX.toFloat(),
                step = 1f,
                unit = "",
                accentColor = AmpAccent,
                onPreview = { set(it.roundToInt()) },
                onCommit = { set(it.roundToInt()) },
                boxWidth = 80.dp,
                height = 44.dp,
            )
            listOf(0, 50, 100).forEach { v -> GlassChip("$v", { set(v) }, arrow = false, accent = if (level == v) AmpAccent else null) }
        }
    }
}

private val MixRowLabelWidth = 96.dp
private val MixGap = 4.dp

/** One mixer cell: the level, filled in proportion; off (0) stays dark. */
@Composable
private fun MixCell(level: Int, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(6.dp)
    val fraction = level / Dtx480e.MIX_MAX.toFloat()
    Box(
        modifier
            .clip(shape)
            .background(PanelFill)
            .drawBehind { if (level > 0) drawRect(AmpAccent.copy(alpha = 0.18f + 0.5f * fraction)) }
            .border(if (selected) 2.dp else 1.dp, if (selected) Color.White else PanelEdge, shape)
            .clickable(interactionSource = source, indication = null, role = Role.Button, onClick = onClick)
            .bmwFocusRing(source, cornerRadius = 6.dp)
            .semantics { contentDescription = "Mix $level" },
        contentAlignment = Alignment.Center,
    ) {
        Text(if (level == 0) "–" else "$level", color = if (level == 0) Dim else Color.White, fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold, maxLines = 1)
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
                    ampOutputName(state, i) + if (state.linkedPartner(i) != null) " ⇄" else "",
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

/** "1 FL TW": the output's number and speaker role. */
internal fun ampOutputName(state: AmpState, output: Int): String =
    "${output + 1} ${Dtx480e.roleLabel(state.system?.role(output) ?: 0)}"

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
