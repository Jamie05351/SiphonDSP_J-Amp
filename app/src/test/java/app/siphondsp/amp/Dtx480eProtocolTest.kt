package app.siphondsp.amp

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Dtx480eProtocolTest {

    private fun bytes(vararg b: Int) = ByteArray(b.size) { b[it].toByte() }

    @Test
    fun `status poll encodes as the amp app sends it`() {
        // A2 A2 A2 A3 | B4 01 00 04 03 02 00 00 | 00 00 | xor AA, xor = B4^01^04^03^02 = B0.
        val frame = Dtx480eCodec.statusRequest().encode()
        assertArrayEquals(bytes(0xA2, 0xA2, 0xA2, 0xA3, 0xB4, 0x01, 0x00, 0x04, 0x03, 0x02, 0x00, 0x00, 0x00, 0x00, 0xB0, 0xAA), frame)
    }

    @Test
    fun `reads with a length send that many zero bytes`() {
        val frame = Dtx480eFrame.encode(Dtx480eFrame.TYPE_READ, Dtx480e.DATA_OUTPUT, 5, 0, length = 8)
        assertEquals(24, frame.size)
        assertEquals(8, frame[12].toInt())
        assertTrue((14 until 22).all { frame[it].toInt() == 0 })
        assertEquals(Dtx480eFrame.checksum(frame, 4, 22), frame[22])
        assertEquals(0xAA.toByte(), frame[23])
    }

    @Test
    fun `band write carries frequency, level and width little-endian`() {
        val band = AmpEqBand(freqHz = 1000, level = 630, bw = 100, shelf = 0, type = 0)
        val frame = Dtx480eCodec.writeBand(2, 7, band).encode()
        assertEquals(Dtx480eFrame.TYPE_WRITE.toByte(), frame[4])
        assertEquals(Dtx480e.DATA_OUTPUT.toByte(), frame[7])
        assertEquals(2.toByte(), frame[8])
        assertEquals(7.toByte(), frame[9])
        assertArrayEquals(bytes(0xE8, 0x03, 0x76, 0x02, 0x64, 0x00, 0x00, 0x00), frame.copyOfRange(14, 22))
    }

    @Test
    fun `chunks are at most 20 bytes and rebuild the frame`() {
        val frame = Dtx480eFrame.encode(Dtx480eFrame.TYPE_WRITE, Dtx480e.DATA_SYSTEM, Dtx480e.SYS_SPEAKERS, 0, ByteArray(32) { it.toByte() })
        val chunks = Dtx480eFrame.chunks(frame)
        assertTrue(chunks.all { it.size <= 20 })
        assertArrayEquals(frame, chunks.reduce { a, b -> a + b })
    }

    private fun reply(type: Int, dataType: Int, channel: Int, payload: ByteArray): ByteArray =
        Dtx480eFrame.encode(type, dataType, channel, 0, payload)

    @Test
    fun `reader reassembles a reply split across notifications`() {
        val payload = ByteArray(Dtx480e.OUTPUT_BLOCK + 8) { (it * 7).toByte() }
        val frame = reply(Dtx480eFrame.REPLY_DATA, Dtx480e.DATA_OUTPUT, 3, payload)
        val reader = Dtx480eFrameReader()
        val events = Dtx480eFrame.chunks(frame, 20).flatMap { reader.feed(it) }
        assertEquals(1, events.size)
        val r = (events[0] as Dtx480eFrameReader.Event.Frame).reply
        assertEquals(Dtx480eFrame.REPLY_DATA, r.type)
        assertEquals(3, r.channel)
        assertArrayEquals(payload, r.payload)
    }

    @Test
    fun `reader skips noise before the sync run and reads back-to-back frames`() {
        val ok = reply(Dtx480eFrame.REPLY_OK, Dtx480e.DATA_SYSTEM, Dtx480e.SYS_MAIN, ByteArray(0))
        val data = reply(Dtx480eFrame.REPLY_DATA, Dtx480e.DATA_SYSTEM, Dtx480e.SYS_MAIN, bytes(1, 0, 30, 0, 0, 1, 0, 0))
        val events = Dtx480eFrameReader().feed(bytes(0x00, 0xA2, 0x13, 0xA2) + ok + data)
        assertEquals(2, events.size)
        assertEquals(Dtx480eFrame.REPLY_OK, (events[0] as Dtx480eFrameReader.Event.Frame).reply.type)
        assertEquals(8, (events[1] as Dtx480eFrameReader.Event.Frame).reply.payload.size)
    }

    @Test
    fun `reader reports a bad checksum as corrupt`() {
        val frame = reply(Dtx480eFrame.REPLY_DATA, Dtx480e.DATA_SYSTEM, Dtx480e.SYS_MAIN, ByteArray(8))
        frame[16] = 0x55
        val events = Dtx480eFrameReader().feed(frame)
        assertEquals(listOf(Dtx480eFrameReader.Event.Corrupt), events)
    }

    @Test
    fun `output block decodes and re-encodes field for field`() {
        val bands = List(Dtx480e.EQ_BANDS) { AmpEqBand(20 + it * 600, 600 + it - 15, 4 + it * 9, it % 3, it % 2) }
        val out = AmpOutput(
            bands = bands, on = true, inverted = true, gain = 42, delay = 480, limiter = 300,
            hpFreq = 80, hpType = 2, hpSlope = 3, lpFreq = 3500, lpType = 0, lpSlope = 8,
            mix = List(Dtx480e.MIXER_INPUTS) { if (it == 0) 100 else it },
        )
        val block = bands.fold(ByteArray(0)) { acc, b -> acc + Dtx480eCodec.bandPayload(b) } +
            Dtx480eCodec.basicPayload(out) + Dtx480eCodec.xoverPayload(out) +
            (0 until 3).fold(ByteArray(0)) { acc, g -> acc + Dtx480eCodec.mixPayload(out, g) } +
            ByteArray(8) // the amp's 296-byte block pads the end
        assertEquals(out, Dtx480eCodec.decodeOutput(block))
        assertEquals(10f, out.delayMs, 1e-4f)
    }

    @Test
    fun `short output block is rejected`() {
        assertEquals(null, Dtx480eCodec.decodeOutput(ByteArray(100)))
    }

    @Test
    fun `eq units match the amp app's scales`() {
        val flat = AmpEqBand(1000, Dtx480e.EQ_LEVEL_FLAT, 95, 0, 0)
        assertEquals(0f, flat.gainDb, 0f)
        assertEquals(1.0f, flat.octaves, 1e-6f)
        assertEquals(1.414f, flat.q, 0.01f)
        assertEquals(-3.5f, flat.withGainDb(-3.5f).gainDb, 1e-6f)
        assertEquals(Dtx480e.EQ_LEVEL_MAX, flat.withGainDb(99f).level)
        assertEquals(Dtx480e.EQ_BW_MIN, flat.withOctaves(0f).bw)
        // The amp app's own table: bw index 4 (0.09 oct) is Q 16.05.
        assertEquals(16.05f, AmpEqBand(1000, 600, 4, 0, 0).q, 0.05f)
    }

    @Test
    fun `system main block keeps unknown bytes and flips mute the amp's way`() {
        val sys = AmpSystem(main = bytes(2, 9, 30, 0, 1, 1, 4, 7))
        assertEquals(2, sys.source)
        assertEquals(30, sys.mainVolume)
        assertFalse(sys.muted)
        val muted = sys.withMuted(true).withMainVolume(66).withSource(5)
        assertArrayEquals(bytes(5, 9, 66, 0, 1, 0, 4, 7), muted.main)
        assertTrue(muted.muted)
        assertNotNull(Dtx480eCodec.writeMain(muted).payload)
        assertArrayEquals(muted.main, Dtx480eCodec.writeMain(muted).payload)
    }

    @Test
    fun `queued writes to one block share a key`() {
        val a = Dtx480eCodec.writeBand(1, 4, AmpEqBand(100, 600, 50, 0, 0))
        val b = Dtx480eCodec.writeBand(1, 4, AmpEqBand(200, 610, 50, 0, 0))
        val c = Dtx480eCodec.writeBand(1, 5, AmpEqBand(200, 610, 50, 0, 0))
        assertEquals(a.key, b.key)
        assertTrue(a.key != c.key)
    }
}
