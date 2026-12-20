package app.siphondsp.amp

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import kotlin.concurrent.thread

/**
 * The DTX480E's USB port, as its PC software uses it: a HID device that carries the same frames as
 * Bluetooth ([Dtx480eFrame]), cut into 64-byte reports with the last one zero-padded. Replies come
 * back the same way; [Dtx480eFrameReader] skips the padding while it looks for the next frame.
 */
object Dtx480eHid {
    const val VENDOR_ID = 0x0483
    const val PRODUCT_ID = 0x5750
    const val REPORT_SIZE = 64

    fun isAmp(device: UsbDevice): Boolean = isAmp(device.vendorId, device.productId)

    fun isAmp(vendorId: Int, productId: Int): Boolean = vendorId == VENDOR_ID && productId == PRODUCT_ID

    /** [frame] as 64-byte output reports, the last zero-padded. */
    fun reports(frame: ByteArray): List<ByteArray> = (frame.indices step REPORT_SIZE).map { start ->
        ByteArray(REPORT_SIZE).also { frame.copyInto(it, 0, start, minOf(frame.size, start + REPORT_SIZE)) }
    }
}

/**
 * One open USB link to the amp. Reports go out on the HID interface's interrupt OUT endpoint, or as
 * SET_REPORT control transfers if it has none; a thread reads the IN endpoint until [close].
 */
internal class AmpUsbConnection private constructor(
    private val connection: UsbDeviceConnection,
    private val hid: UsbInterface,
    private val input: UsbEndpoint,
    private val output: UsbEndpoint?,
) {
    @Volatile private var open = true

    fun startReading(onBytes: (ByteArray) -> Unit) {
        thread(name = "amp-usb-in", isDaemon = true) {
            val buffer = ByteArray(maxOf(input.maxPacketSize, Dtx480eHid.REPORT_SIZE))
            while (open) {
                // A timeout and an error both return -1: an unplugged amp is caught by the detach
                // broadcast and by the session's reply timeout, so either just reads again.
                val n = connection.bulkTransfer(input, buffer, buffer.size, READ_TIMEOUT_MS)
                if (n > 0 && open) onBytes(buffer.copyOf(n))
            }
        }
    }

    fun send(frame: ByteArray): Boolean = open && Dtx480eHid.reports(frame).all { report ->
        val sent = if (output != null) {
            connection.bulkTransfer(output, report, report.size, WRITE_TIMEOUT_MS)
        } else {
            connection.controlTransfer(SET_REPORT_TYPE, SET_REPORT, OUTPUT_REPORT_0, hid.id, report, report.size, WRITE_TIMEOUT_MS)
        }
        sent == report.size
    }

    fun close() {
        open = false
        runCatching { connection.releaseInterface(hid) }
        runCatching { connection.close() }
    }

    companion object {
        private const val READ_TIMEOUT_MS = 250
        private const val WRITE_TIMEOUT_MS = 1_000
        private const val SET_REPORT_TYPE = 0x21 // host to device, class, interface
        private const val SET_REPORT = 0x09
        private const val OUTPUT_REPORT_0 = 0x0200

        /** Opens [device]'s HID interface (taking it from the system's HID driver), or null. */
        fun open(manager: UsbManager, device: UsbDevice): AmpUsbConnection? {
            for (i in 0 until device.interfaceCount) {
                val itf = device.getInterface(i)
                if (itf.interfaceClass != UsbConstants.USB_CLASS_HID) continue
                val endpoints = (0 until itf.endpointCount).map(itf::getEndpoint)
                    .filter { it.type == UsbConstants.USB_ENDPOINT_XFER_INT }
                val input = endpoints.firstOrNull { it.direction == UsbConstants.USB_DIR_IN } ?: continue
                val output = endpoints.firstOrNull { it.direction == UsbConstants.USB_DIR_OUT }
                val connection = manager.openDevice(device) ?: return null
                if (!connection.claimInterface(itf, true)) {
                    connection.close()
                    return null
                }
                return AmpUsbConnection(connection, itf, input, output)
            }
            return null
        }
    }
}
