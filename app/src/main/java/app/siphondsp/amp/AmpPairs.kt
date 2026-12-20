package app.siphondsp.amp

import kotlin.math.roundToInt

/**
 * Left/right output pairs and how an edit to one side follows to the other while the pair is linked.
 * The link lives in this app, as in the amp's own app: the amp knows nothing of it.
 *
 * As in the amp's app, values that are set per side follow as offsets, so a pair that differs keeps
 * its difference: level, EQ gain and bandwidth add the same step, and frequencies (EQ and crossover)
 * scale by the same ratio. Filter types and slopes are copied, and a polarity flip flips the partner.
 * Mute, delay, phase trim and the input mix are never linked: they're what differs between sides.
 */
object AmpPairs {
    /**
     * The role that pairs with [role]: FL ↔ FR (each of the six front roles), RL ↔ RR, L SUB ↔ R SUB
     * and SURR L ↔ SURR R. Null for a role with no partner (centre, mono sub, unused).
     */
    fun partnerRole(role: Int): Int? = when (role) {
        in 1..6 -> role + 6
        in 7..12 -> role - 6
        in 13..15 -> role + 3
        in 16..18 -> role - 3
        22 -> 23
        23 -> 22
        25 -> 26
        26 -> 25
        else -> null
    }

    /** The first other output whose role pairs with [output]'s, or null. */
    fun partner(roles: List<Int>, output: Int): Int? {
        val want = partnerRole(roles.getOrElse(output) { 0 }) ?: return null
        return roles.indices.firstOrNull { it != output && roles[it] == want }
    }

    /** One key per pair, whichever side it's asked from. */
    fun key(a: Int, b: Int): Int = minOf(a, b) * Dtx480e.OUTPUTS + maxOf(a, b)

    /** [partner] after the edit that turned [old] into [new] on the other side of its pair. */
    fun mirror(old: AmpOutput, new: AmpOutput, partner: AmpOutput): AmpOutput {
        var p = partner
        if (new.gain != old.gain) p = p.copy(gain = (p.gain + new.gain - old.gain).coerceIn(0, Dtx480e.OUTPUT_GAIN_MAX))
        if (new.inverted != old.inverted) p = p.copy(inverted = !p.inverted)
        if (new.hpType != old.hpType) p = p.copy(hpType = new.hpType)
        if (new.hpSlope != old.hpSlope) p = p.copy(hpSlope = new.hpSlope)
        if (new.hpFreq != old.hpFreq) p = p.copy(hpFreq = scale(p.hpFreq, old.hpFreq, new.hpFreq))
        if (new.lpType != old.lpType) p = p.copy(lpType = new.lpType)
        if (new.lpSlope != old.lpSlope) p = p.copy(lpSlope = new.lpSlope)
        if (new.lpFreq != old.lpFreq) p = p.copy(lpFreq = scale(p.lpFreq, old.lpFreq, new.lpFreq))
        val bothFiltersOn = p.hpSlope != Dtx480e.XOVER_SLOPE_OFF && p.lpSlope != Dtx480e.XOVER_SLOPE_OFF
        if (bothFiltersOn && p.hpFreq > p.lpFreq) {
            // The amp's app keeps the high pass at or below the low pass; move the side that followed.
            p = if (new.hpFreq != old.hpFreq) p.copy(hpFreq = p.lpFreq) else p.copy(lpFreq = p.hpFreq)
        }
        if (new.bands != old.bands) {
            p = p.copy(bands = p.bands.mapIndexed { b, pb -> mirrorBand(old.bands[b], new.bands[b], pb) })
        }
        return p
    }

    fun mirrorBand(old: AmpEqBand, new: AmpEqBand, partner: AmpEqBand): AmpEqBand {
        if (new == old) return partner
        var p = partner
        if (new.freqHz != old.freqHz) p = p.withFreq(scale(p.freqHz, old.freqHz, new.freqHz))
        if (new.level != old.level) p = p.copy(level = (p.level + new.level - old.level).coerceIn(Dtx480e.EQ_LEVEL_MIN, Dtx480e.EQ_LEVEL_MAX))
        if (new.bw != old.bw) p = p.copy(bw = (p.bw + new.bw - old.bw).coerceIn(Dtx480e.EQ_BW_MIN, Dtx480e.EQ_BW_MAX))
        if (new.shelf != old.shelf) p = p.copy(shelf = new.shelf)
        if (new.type != old.type) p = p.copy(type = new.type)
        return p
    }

    private fun scale(value: Int, from: Int, to: Int): Int =
        if (from <= 0) to.coerceIn(20, 20_000) else (value.toLong() * to / from.toDouble()).roundToInt().coerceIn(20, 20_000)
}
