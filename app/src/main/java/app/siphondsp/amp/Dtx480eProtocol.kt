package app.siphondsp.amp

/**
 * The wire format of the DTX480E amplifier's Bluetooth LE control link: the same frames its own
 * app (DT-Collect, which calls the model DTR480E) sends. Pure Kotlin, so the codec is unit-tested without a device.
 *
 * A frame is
 *
 * ```
 * A2 A2 A2 A3 | type | device | user | dataType | channel | dataId | 00 | 00 | lenLo lenHi | payload[len] | xor | AA
 * ```
 *
 * `xor` is every byte from `type` to the end of the payload XORed together. Requests are `type`
 * [TYPE_WRITE] or [TYPE_READ]; the amp answers [REPLY_OK] (a write landed), [REPLY_ERROR] (resend)
 * or [REPLY_DATA] (a read's data, laid out as the matching write's payload).
 */
object Dtx480eFrame {
    const val SYNC = 0xA2
    const val START = 0xA3
    const val END = 0xAA

    const val TYPE_WRITE = 0xB3
    const val TYPE_READ = 0xB4

    const val REPLY_OK = 100
    const val REPLY_ERROR = 101
    const val REPLY_DATA = 102

    const val DEVICE_ID = 1

    /** Bytes a frame adds round its payload: the sync run, the 10-byte header, xor and end. */
    const val OVERHEAD = 16

    /** The largest payload the amp sends (its own app's receive buffer is 800). */
    const val MAX_PAYLOAD = 800

    /** The amp's BLE link takes writes of at most this many bytes; a frame goes out in pieces. */
    const val BLE_CHUNK = 20

    /**
     * One request frame. [length] is the header's payload length, which reads also set (to 0 or 8)
     * with no payload bytes behind it: the frame is zero-padded out to [length].
     */
    fun encode(
        type: Int,
        dataType: Int,
        channel: Int,
        dataId: Int,
        payload: ByteArray = ByteArray(0),
        length: Int = payload.size,
        userId: Int = 0,
    ): ByteArray {
        require(length in 0..MAX_PAYLOAD && payload.size <= length) { "payload ${payload.size} > length $length" }
        val frame = ByteArray(length + OVERHEAD)
        frame[0] = SYNC.toByte()
        frame[1] = SYNC.toByte()
        frame[2] = SYNC.toByte()
        frame[3] = START.toByte()
        frame[4] = type.toByte()
        frame[5] = DEVICE_ID.toByte()
        frame[6] = userId.toByte()
        frame[7] = dataType.toByte()
        frame[8] = channel.toByte()
        frame[9] = dataId.toByte()
        frame[10] = 0
        frame[11] = 0
        frame[12] = (length and 0xFF).toByte()
        frame[13] = (length shr 8 and 0xFF).toByte()
        payload.copyInto(frame, 14)
        frame[length + 14] = checksum(frame, 4, length + 14)
        frame[length + 15] = END.toByte()
        return frame
    }

    /** XOR of [bytes] from [from] (inclusive) to [to] (exclusive). */
    fun checksum(bytes: ByteArray, from: Int, to: Int): Byte {
        var x = 0
        for (i in from until to) x = x xor (bytes[i].toInt() and 0xFF)
        return x.toByte()
    }

    /** [frame] cut into the pieces the BLE link takes. */
    fun chunks(frame: ByteArray, size: Int = BLE_CHUNK): List<ByteArray> =
        (frame.indices step size).map { frame.copyOfRange(it, minOf(it + size, frame.size)) }
}

/** One frame from the amp, as [Dtx480eFrameReader] read it. */
class Dtx480eReply(
    val type: Int,
    val userId: Int,
    val dataType: Int,
    val channel: Int,
    val dataId: Int,
    val payload: ByteArray,
) {
    /** True for the same request's answer: data replies echo the request's address. */
    fun answers(request: Dtx480eRequest): Boolean = when (type) {
        Dtx480eFrame.REPLY_DATA -> dataType == request.dataType && channel == request.channel
        else -> true
    }

    override fun toString() = "Reply(type=$type, dataType=$dataType, ch=$channel, id=$dataId, ${payload.size} bytes)"
}

/** A request's address and bytes, kept so a timeout or [Dtx480eFrame.REPLY_ERROR] can resend it. */
class Dtx480eRequest(
    val type: Int,
    val dataType: Int,
    val channel: Int,
    val dataId: Int,
    val payload: ByteArray = ByteArray(0),
    val length: Int = payload.size,
    val userId: Int = 0,
) {
    /** Writes to the same place replace each other in the send queue. */
    val key: Long get() = (type.toLong() shl 32) or (userId.toLong() shl 24) or (dataType.toLong() shl 16) or
        (channel.toLong() shl 8) or dataId.toLong()

    fun encode(): ByteArray = Dtx480eFrame.encode(type, dataType, channel, dataId, payload, length, userId)

    override fun toString() = "Request(type=$type, dataType=$dataType, ch=$channel, id=$dataId, len=$length)"
}

/**
 * Reassembles the amp's frames from the BLE notifications, which split them at any byte. A frame
 * whose checksum or end byte is wrong comes out as [Event.Corrupt], which the link treats as a
 * request to resend, as the amp's own app does.
 */
class Dtx480eFrameReader {
    sealed interface Event {
        class Frame(val reply: Dtx480eReply) : Event
        data object Corrupt : Event
    }

    private var syncCount = 0
    private var inFrame = false
    private val body = ByteArray(Dtx480eFrame.MAX_PAYLOAD + 12)
    private var count = 0

    fun reset() {
        syncCount = 0
        inFrame = false
        count = 0
    }

    fun feed(bytes: ByteArray): List<Event> {
        val out = ArrayList<Event>(1)
        for (b in bytes) feed(b.toInt() and 0xFF)?.let(out::add)
        return out
    }

    private fun feed(byte: Int): Event? {
        if (!inFrame) {
            when {
                byte == Dtx480eFrame.SYNC -> syncCount++
                byte == Dtx480eFrame.START && syncCount >= 3 -> { inFrame = true; count = 0 }
                else -> syncCount = 0
            }
            if (inFrame) syncCount = 0
            return null
        }
        body[count++] = byte.toByte()
        if (count < 10) return null
        val length = (body[8].toInt() and 0xFF) or (body[9].toInt() and 0xFF shl 8)
        if (length > Dtx480eFrame.MAX_PAYLOAD) {
            reset()
            return Event.Corrupt
        }
        // Header (10), payload, xor, end.
        if (count < length + 12) return null
        reset()
        val sum = Dtx480eFrame.checksum(body, 0, length + 10)
        if (body[length + 10] != sum || (body[length + 11].toInt() and 0xFF) != Dtx480eFrame.END) return Event.Corrupt
        return Event.Frame(
            Dtx480eReply(
                type = body[0].toInt() and 0xFF,
                userId = body[2].toInt() and 0xFF,
                dataType = body[3].toInt() and 0xFF,
                channel = body[4].toInt() and 0xFF,
                dataId = body[5].toInt() and 0xFF,
                payload = body.copyOfRange(10, 10 + length),
            ),
        )
    }
}
