package app.siphondsp.amp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AmpRolesTest {
    private val roles = listOf(1, 7, 2, 8, 3, 9, 22, 23) // FL/FR TW, MID, WOOF, L/R SUB

    @Test
    fun `a role in use, or covering or covered by one in use, is refused`() {
        assertFalse(AmpRoles.allowed(roles, 2, 1)) // FL TW is output 1's
        assertFalse(AmpRoles.allowed(roles, 2, 6)) // FL FULL covers FL TW and FL WOOF
        assertFalse(AmpRoles.allowed(roles, 2, 4)) // FL MID/TW covers FL TW
        assertTrue(AmpRoles.allowed(roles, 2, 2)) // its own role
        assertTrue(AmpRoles.allowed(roles, 2, 19)) // C TW is free
        assertTrue(AmpRoles.allowed(roles, 2, 0)) // unused always is
    }

    @Test
    fun `covering works both ways`() {
        val withFull = listOf(6, 0, 0, 0, 0, 0, 0, 0)
        assertFalse(AmpRoles.allowed(withFull, 1, 1))
        assertFalse(AmpRoles.allowed(withFull, 1, 5))
        assertTrue(AmpRoles.allowed(withFull, 1, 7))
    }

    @Test
    fun `defaults follow the amp app's crossover and mix`() {
        val out = AmpOutput(
            bands = emptyList(), on = true, inverted = false, gain = 40, delay = 0, phase = 0,
            hpFreq = 1, hpType = 2, hpSlope = 0, lpFreq = 1, lpType = 2, lpSlope = 0, mix = List(Dtx480e.MIXER_INPUTS) { 7 },
        )
        val tw = AmpRoles.withDefaults(out, 7) // FR TW
        assertEquals(4000, tw.hpFreq)
        assertEquals(3, tw.hpSlope)
        assertEquals(Dtx480e.XOVER_SLOPE_OFF, tw.lpSlope)
        assertEquals(0, tw.hpType)
        assertEquals(listOf(0, 100, 0, 0, 0, 100), tw.mix.take(6)) // right inputs
        val sub = AmpRoles.withDefaults(out, 22) // L SUB
        assertEquals(Dtx480e.XOVER_SLOPE_OFF, sub.hpSlope)
        assertEquals(80, sub.lpFreq)
        assertEquals(listOf(100, 0, 0, 0, 100, 0), sub.mix.take(6))
        val centre = AmpRoles.withDefaults(out, 19)
        assertEquals(listOf(50, 50, 0, 0, 50, 50), centre.mix.take(6))
        assertEquals(40, centre.gain)
    }
}
