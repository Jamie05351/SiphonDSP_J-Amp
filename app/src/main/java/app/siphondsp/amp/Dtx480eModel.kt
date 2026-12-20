package app.siphondsp.amp

import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * The DTX480E's settings as the amp stores them: raw integers, with the conversions to the units
 * the UI shows. Read from the amp's [Dtx480eFrame.REPLY_DATA] payloads and written back field
 * block by field block ([Dtx480eCodec]). Fields this app doesn't edit are kept as read, so a write
 * never changes them.
 */
object Dtx480e {
    /** The outputs the amp's app reads and edits (its board has 8 in use). */
    const val OUTPUTS = 8
    const val EQ_BANDS = 31
    /**
     * The mixer's inputs as the amp's app labels them, in mix-byte order. The amp keeps 24 mix
     * levels per output, but its app shows (and the hardware has) only these 14.
     */
    val MIXER_LABELS = listOf(
        "HI 1", "HI 2", "HI 3", "HI 4",
        "RCA1 L", "RCA1 R", "RCA2 L", "RCA2 R",
        "BT L", "BT R", "OPT L", "OPT R", "USB L", "USB R",
    )
    /** A mix level: 0 (off) to 100 (full), in steps of 1. */
    const val MIX_MAX = 100
    const val MIXER_INPUTS = 24

    /** The version string the amp reports must contain this, as its own app checks. */
    const val FIRMWARE_TAG = "DSP-680-31EQ-V"

    const val DATA_OUTPUT = 3
    const val DATA_SYSTEM = 4
    const val DATA_PLAYER = 5

    // An output's blocks (dataId); 0..30 are its EQ bands.
    const val OUT_BASIC = 31
    const val OUT_XOVER = 32
    const val OUT_MIX_1 = 33
    const val OUT_MIX_2 = 34
    const val OUT_MIX_3 = 35

    /** An output's whole block as a read returns it: 31 bands of 8 bytes, basic, crossover, mixer. */
    const val OUTPUT_BLOCK = EQ_BANDS * 8 + 8 + 8 + MIXER_INPUTS

    // System blocks (channel, with dataType DATA_SYSTEM).
    const val SYS_STATUS = 3
    const val SYS_VERSION = 136
    const val SYS_MAIN = 144
    const val SYS_SPEAKERS = 145
    const val SYS_SOURCE_LEVELS = 149
    const val SYS_PREFS = 150
    const val SYS_MISC = 151

    const val MAIN_VOLUME_MAX = 66
    const val OUTPUT_GAIN_MAX = 60
    const val PHASE_MAX = 360
    /** Each source's input level (system block 149), 0..100 in the amp's app. */
    const val INPUT_LEVEL_MAX = 100
    const val DELAY_MAX_SAMPLES = 960
    const val SAMPLE_RATE = 48_000

    const val EQ_LEVEL_FLAT = 600
    const val EQ_LEVEL_MIN = 400
    const val EQ_LEVEL_MAX = 800
    const val EQ_BW_MIN = 4
    const val EQ_BW_MAX = 295

    const val XOVER_SLOPE_OFF = 8

    /** The amp's input sources, in the order of [SystemState.source]. */
    val SOURCES = listOf("HI-LEVEL", "AUX", "BT", "DIGITAL", "OPTICAL", "USB")

    /** Crossover filter families, in the order of [AmpOutput.hpType] / [AmpOutput.lpType]. */
    val FILTER_TYPES = listOf("L-R", "BESSEL", "BUTTER")

    /** The amp's speaker-role codes (its system block 145), as short labels. */
    val SPEAKER_ROLES = listOf(
        "—", "FL TW", "FL MID", "FL WOOF", "FL MID/TW", "FL MID/WF", "FL FULL",
        "FR TW", "FR MID", "FR WOOF", "FR MID/TW", "FR MID/WF", "FR FULL",
        "RL TW", "RL WOOF", "RL FULL", "RR TW", "RR WOOF", "RR FULL",
        "C TW", "C WOOF", "C FULL", "L SUB", "R SUB", "SUB", "SURR L", "SURR R",
    )

    fun roleLabel(role: Int): String = SPEAKER_ROLES.getOrElse(role) { "OUT" }
}

/** One parametric band of an output. */
data class AmpEqBand(
    val freqHz: Int,
    /** 0.1 dB steps, [Dtx480e.EQ_LEVEL_FLAT] = 0 dB. */
    val level: Int,
    /** Bandwidth index: `bw * 0.01 + 0.05` octaves. */
    val bw: Int,
    /** Kept as read (the amp's shelf setting, unused by its app's band editor). */
    val shelf: Int,
    /** Kept as read (the amp's filter type for the band). */
    val type: Int,
) {
    val gainDb: Float get() = (level - Dtx480e.EQ_LEVEL_FLAT) / 10f
    val octaves: Float get() = bw * 0.01f + 0.05f
    val q: Float get() = octavesToQ(octaves)

    fun withGainDb(db: Float) = copy(level = (Dtx480e.EQ_LEVEL_FLAT + (db * 10f).roundToInt()).coerceIn(Dtx480e.EQ_LEVEL_MIN, Dtx480e.EQ_LEVEL_MAX))
    fun withOctaves(oct: Float) = copy(bw = ((oct - 0.05f) * 100f).roundToInt().coerceIn(Dtx480e.EQ_BW_MIN, Dtx480e.EQ_BW_MAX))
    fun withFreq(hz: Int) = copy(freqHz = hz.coerceIn(20, 20_000))

    companion object {
        fun octavesToQ(n: Float): Float {
            val p = 2.0.pow(n.toDouble())
            return (sqrt(p) / (p - 1.0)).toFloat()
        }
    }
}

/** One output channel: its EQ, level, delay, polarity, crossover and input mix. */
data class AmpOutput(
    val bands: List<AmpEqBand>,
    /** The amp's "mute" byte: 1 is playing, 0 is muted. */
    val on: Boolean,
    val inverted: Boolean,
    /** 0..[Dtx480e.OUTPUT_GAIN_MAX], the amp's own scale. */
    val gain: Int,
    /** In samples at 48 kHz, 0..[Dtx480e.DELAY_MAX_SAMPLES]. */
    val delay: Int,
    /** Phase trim in degrees, 0..[Dtx480e.PHASE_MAX] (the amp app's "phase tuning"). */
    val phase: Int,
    val hpFreq: Int,
    val hpType: Int,
    val hpSlope: Int,
    val lpFreq: Int,
    val lpType: Int,
    val lpSlope: Int,
    /** Each input's level into this output, 0..100. */
    val mix: List<Int>,
) {
    val delayMs: Float get() = delay * 1000f / Dtx480e.SAMPLE_RATE

    companion object {
        /** "6 dB/oct" .. "48 dB/oct", or "OFF". */
        fun slopeLabel(slope: Int): String = if (slope in 0..7) "${(slope + 1) * 6} dB/oct" else "OFF"
    }
}

/**
 * The amp's system blocks, kept as the raw payloads read so a write sends back every byte this app
 * doesn't edit unchanged. Accessors name the bytes the amp's own app uses.
 */
data class AmpSystem(
    val main: ByteArray = ByteArray(8),
    val speakers: ByteArray = ByteArray(32),
    val sourceLevels: ByteArray = ByteArray(8),
    val prefs: ByteArray = ByteArray(8),
    val misc: ByteArray = ByteArray(8),
) {
    val source: Int get() = main.u8(0)
    val mainVolume: Int get() = main.u16(2)
    /** The main-mute byte is 1 while playing, 0 when muted (like an output's). */
    val muted: Boolean get() = main.u8(5) == 0

    /** Output [output]'s speaker role ([Dtx480e.SPEAKER_ROLES]). */
    fun role(output: Int): Int = speakers.u8(output)

    /** A password is set on the amp (its app then asks for it before editing). */
    val locked: Boolean get() = misc.u8(4) or misc.u8(5) or misc.u8(6) or misc.u8(7) != 0

    /** Source [source]'s input level ([Dtx480e.SOURCES] order), 0..[Dtx480e.INPUT_LEVEL_MAX]. */
    fun inputLevel(source: Int): Int = sourceLevels.u8(source)

    fun withInputLevel(source: Int, level: Int) =
        copy(sourceLevels = sourceLevels.copyOf(8).also { it[source] = level.coerceIn(0, Dtx480e.INPUT_LEVEL_MAX).toByte() })

    fun withRole(output: Int, role: Int) =
        copy(speakers = speakers.copyOf(32).also { it[output] = role.coerceIn(0, Dtx480e.SPEAKER_ROLES.size - 1).toByte() })

    fun withSource(source: Int) = copy(main = main.copyOf().also { it[0] = source.toByte() })
    fun withMainVolume(v: Int) = copy(main = main.copyOf().also { it.put16(2, v.coerceIn(0, Dtx480e.MAIN_VOLUME_MAX)) })
    fun withMuted(m: Boolean) = copy(main = main.copyOf().also { it[5] = if (m) 0 else 1 })

    override fun equals(other: Any?): Boolean = other is AmpSystem && main.contentEquals(other.main) &&
        speakers.contentEquals(other.speakers) && sourceLevels.contentEquals(other.sourceLevels) &&
        prefs.contentEquals(other.prefs) && misc.contentEquals(other.misc)

    override fun hashCode(): Int = listOf(main, speakers, sourceLevels, prefs, misc).fold(0) { h, b -> 31 * h + b.contentHashCode() }
}

internal fun ByteArray.u8(i: Int): Int = if (i < size) this[i].toInt() and 0xFF else 0
internal fun ByteArray.u16(i: Int): Int = u8(i) or (u8(i + 1) shl 8)
internal fun ByteArray.put16(i: Int, v: Int) {
    this[i] = (v and 0xFF).toByte()
    this[i + 1] = (v shr 8 and 0xFF).toByte()
}

/** Payloads to and from [AmpOutput] / [AmpSystem], and the requests the link sends. */
object Dtx480eCodec {
    fun decodeOutput(p: ByteArray): AmpOutput? {
        if (p.size < Dtx480e.OUTPUT_BLOCK) return null
        val bands = List(Dtx480e.EQ_BANDS) { b ->
            val o = b * 8
            AmpEqBand(p.u16(o), p.u16(o + 2), p.u16(o + 4), p.u8(o + 6), p.u8(o + 7))
        }
        var o = Dtx480e.EQ_BANDS * 8
        val basic = o
        o += 8
        val xover = o
        o += 8
        return AmpOutput(
            bands = bands,
            on = p.u8(basic) != 0,
            inverted = p.u8(basic + 1) != 0,
            gain = p.u16(basic + 2),
            delay = p.u16(basic + 4),
            phase = p.u16(basic + 6),
            hpFreq = p.u16(xover),
            hpType = p.u8(xover + 2),
            hpSlope = p.u8(xover + 3),
            lpFreq = p.u16(xover + 4),
            lpType = p.u8(xover + 6),
            lpSlope = p.u8(xover + 7),
            mix = List(Dtx480e.MIXER_INPUTS) { p.u8(o + it) },
        )
    }

    fun bandPayload(b: AmpEqBand) = ByteArray(8).apply {
        put16(0, b.freqHz); put16(2, b.level); put16(4, b.bw); this[6] = b.shelf.toByte(); this[7] = b.type.toByte()
    }

    fun basicPayload(o: AmpOutput) = ByteArray(8).apply {
        this[0] = if (o.on) 1 else 0; this[1] = if (o.inverted) 1 else 0
        put16(2, o.gain); put16(4, o.delay); put16(6, o.phase)
    }

    fun xoverPayload(o: AmpOutput) = ByteArray(8).apply {
        put16(0, o.hpFreq); this[2] = o.hpType.toByte(); this[3] = o.hpSlope.toByte()
        put16(4, o.lpFreq); this[6] = o.lpType.toByte(); this[7] = o.lpSlope.toByte()
    }

    /** Inputs `8 * group + 1 .. 8 * group + 8` of [o]'s mix (group 0..2). */
    fun mixPayload(o: AmpOutput, group: Int) = ByteArray(8) { o.mix[group * 8 + it].toByte() }

    // ---------------------------------------------------------------- requests

    private fun read(dataType: Int, channel: Int, dataId: Int = 0, length: Int = 0) =
        Dtx480eRequest(Dtx480eFrame.TYPE_READ, dataType, channel, dataId, length = length)

    private fun write(dataType: Int, channel: Int, dataId: Int, payload: ByteArray) =
        Dtx480eRequest(Dtx480eFrame.TYPE_WRITE, dataType, channel, dataId, payload)

    /** What the amp's app reads on connecting, in its order (the version check first). */
    fun loadRequests(): List<Dtx480eRequest> = buildList {
        add(read(Dtx480e.DATA_SYSTEM, Dtx480e.SYS_VERSION, dataId = 119))
        add(read(Dtx480e.DATA_SYSTEM, Dtx480e.SYS_SOURCE_LEVELS, length = 8))
        add(read(Dtx480e.DATA_SYSTEM, Dtx480e.SYS_MAIN, length = 8))
        add(read(Dtx480e.DATA_SYSTEM, Dtx480e.SYS_SPEAKERS))
        for (ch in 0 until Dtx480e.OUTPUTS) add(read(Dtx480e.DATA_OUTPUT, ch, length = 8))
        add(read(Dtx480e.DATA_SYSTEM, Dtx480e.SYS_MISC))
        add(read(Dtx480e.DATA_SYSTEM, Dtx480e.SYS_PREFS))
    }

    /** The idle poll: source, main volume and mute, which the amp's remote and knob also change. */
    fun statusRequest() = read(Dtx480e.DATA_SYSTEM, Dtx480e.SYS_STATUS, dataId = 2)

    fun writeBand(output: Int, band: Int, b: AmpEqBand) = write(Dtx480e.DATA_OUTPUT, output, band, bandPayload(b))
    fun writeBasic(output: Int, o: AmpOutput) = write(Dtx480e.DATA_OUTPUT, output, Dtx480e.OUT_BASIC, basicPayload(o))
    fun writeXover(output: Int, o: AmpOutput) = write(Dtx480e.DATA_OUTPUT, output, Dtx480e.OUT_XOVER, xoverPayload(o))
    fun writeMix(output: Int, o: AmpOutput, group: Int) = write(Dtx480e.DATA_OUTPUT, output, Dtx480e.OUT_MIX_1 + group, mixPayload(o, group))
    fun writeMain(s: AmpSystem) = write(Dtx480e.DATA_SYSTEM, Dtx480e.SYS_MAIN, 0, s.main.copyOf())
    fun writeSpeakers(s: AmpSystem) = write(Dtx480e.DATA_SYSTEM, Dtx480e.SYS_SPEAKERS, 0, s.speakers.copyOf(32))
    fun writeInputLevels(s: AmpSystem) = write(Dtx480e.DATA_SYSTEM, Dtx480e.SYS_SOURCE_LEVELS, 0, s.sourceLevels.copyOf(8))
}
