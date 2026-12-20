package app.siphondsp.amp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AmpPairsTest {
    private fun band(freq: Int = 1000, level: Int = Dtx480e.EQ_LEVEL_FLAT, bw: Int = 95) = AmpEqBand(freq, level, bw, 0, 0)

    private fun out(gain: Int = 40, hp: Int = 80, lp: Int = 3000, bands: List<AmpEqBand> = List(Dtx480e.EQ_BANDS) { band() }) = AmpOutput(
        bands = bands, on = true, inverted = false, gain = gain, delay = 10, phase = 0,
        hpFreq = hp, hpType = 0, hpSlope = 3, lpFreq = lp, lpType = 0, lpSlope = 3,
        mix = List(Dtx480e.MIXER_INPUTS) { 0 },
    )

    @Test
    fun `roles pair front, rear, subs and surrounds`() {
        val roles = listOf(1, 7, 2, 8, 13, 16, 22, 23)
        assertEquals(1, AmpPairs.partner(roles, 0))
        assertEquals(0, AmpPairs.partner(roles, 1))
        assertEquals(3, AmpPairs.partner(roles, 2))
        assertEquals(5, AmpPairs.partner(roles, 4))
        assertEquals(6, AmpPairs.partner(roles, 7))
        assertEquals(AmpPairs.key(0, 1), AmpPairs.key(1, 0))
    }

    @Test
    fun `centre, mono sub and an unmatched role have no partner`() {
        val roles = listOf(19, 24, 1, 0, 0, 0, 0, 0)
        assertNull(AmpPairs.partner(roles, 0))
        assertNull(AmpPairs.partner(roles, 1))
        assertNull(AmpPairs.partner(roles, 2)) // FL TW with no FR TW
    }

    @Test
    fun `level and eq gain follow as steps, keeping the pair's difference`() {
        val old = out(gain = 40)
        val partner = out(gain = 35, bands = List(Dtx480e.EQ_BANDS) { band(level = 580) })
        val new = old.copy(gain = 42, bands = old.bands.toMutableList().also { it[3] = band(level = 630, bw = 100) })
        val p = AmpPairs.mirror(old, new, partner)
        assertEquals(37, p.gain)
        assertEquals(610, p.bands[3].level)
        assertEquals(100, p.bands[3].bw)
        assertEquals(580, p.bands[4].level)
    }

    @Test
    fun `frequencies follow by ratio and delay, mute and phase stay`() {
        val old = out(hp = 100)
        val partner = out(hp = 120).copy(delay = 99, on = false, phase = 90)
        val p = AmpPairs.mirror(old, old.copy(hpFreq = 200, delay = 0, phase = 10), partner)
        assertEquals(240, p.hpFreq)
        assertEquals(99, p.delay)
        assertEquals(false, p.on)
        assertEquals(90, p.phase)
    }

    @Test
    fun `a followed high pass never passes the partner's low pass`() {
        val old = out(hp = 1000, lp = 4000)
        val partner = out(hp = 1000, lp = 1500)
        val p = AmpPairs.mirror(old, old.copy(hpFreq = 2000), partner)
        assertEquals(1500, p.hpFreq)
        assertEquals(1500, p.lpFreq)
    }

    @Test
    fun `values are clamped to the amp's ranges`() {
        val old = out(gain = 50)
        val p = AmpPairs.mirror(old, old.copy(gain = 60), out(gain = 58))
        assertEquals(Dtx480e.OUTPUT_GAIN_MAX, p.gain)
    }
}
