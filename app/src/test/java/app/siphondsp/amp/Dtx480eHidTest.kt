package app.siphondsp.amp

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The USB port's framing, as the amp's PC software sends it. */
class Dtx480eHidTest {
    @Test
    fun `the amp is matched by the PC software's vendor and product`() {
        assertTrue(Dtx480eHid.isAmp(0x0483, 0x5750))
        assertFalse(Dtx480eHid.isAmp(0x0483, 0x5740)) // another STM32 device
    }

    @Test
    fun `a short frame is one zero-padded report`() {
        val frame = Dtx480eFrame.encode(Dtx480eFrame.TYPE_READ, Dtx480e.DATA_SYSTEM, Dtx480e.SYS_MAIN, 0, length = 8)
        val reports = Dtx480eHid.reports(frame)
        assertEquals(1, reports.size)
        assertEquals(64, reports[0].size)
        assertArrayEquals(frame, reports[0].copyOf(frame.size))
        assertTrue(reports[0].drop(frame.size).all { it == 0.toByte() })
    }

    @Test
    fun `a long frame is cut into 64-byte reports, the last padded`() {
        val frame = Dtx480eFrame.encode(Dtx480eFrame.TYPE_WRITE, Dtx480e.DATA_SYSTEM, Dtx480e.SYS_SPEAKERS, 0, ByteArray(100) { it.toByte() })
        val reports = Dtx480eHid.reports(frame)
        assertEquals((frame.size + 63) / 64, reports.size)
        assertTrue(reports.all { it.size == 64 })
        assertArrayEquals(frame, reports.reduce { a, b -> a + b }.copyOf(frame.size))
    }

    @Test
    fun `replies split across padded reports are read back whole`() {
        val reader = Dtx480eFrameReader()
        val output = Dtx480eFrame.encode(Dtx480eFrame.REPLY_DATA, Dtx480e.DATA_OUTPUT, 2, 0, ByteArray(Dtx480e.OUTPUT_BLOCK + 8) { (it * 5).toByte() })
        val ok = Dtx480eFrame.encode(Dtx480eFrame.REPLY_OK, Dtx480e.DATA_SYSTEM, Dtx480e.SYS_MAIN, 0)
        val events = (Dtx480eHid.reports(output) + Dtx480eHid.reports(ok)).flatMap { reader.feed(it) }
        assertEquals(2, events.size)
        val first = (events[0] as Dtx480eFrameReader.Event.Frame).reply
        assertEquals(2, first.channel)
        assertEquals(Dtx480e.OUTPUT_BLOCK + 8, first.payload.size)
        assertEquals(Dtx480eFrame.REPLY_OK, (events[1] as Dtx480eFrameReader.Event.Frame).reply.type)
    }
}
