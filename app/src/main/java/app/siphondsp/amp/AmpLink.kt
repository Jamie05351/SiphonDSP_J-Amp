package app.siphondsp.amp

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.SystemClock
import androidx.annotation.VisibleForTesting
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import java.util.UUID

/** Where the link to the amp is. */
enum class AmpConnection { IDLE, SCANNING, CONNECTING, LOADING, READY }

/** An amp to connect to: a Bluetooth address, or with [usb] the amp's USB port (address is its device path). */
data class AmpDevice(val name: String, val address: String, val usb: Boolean = false)

/** Everything the amp pages show, from [AmpLink.state]. */
data class AmpState(
    val connection: AmpConnection = AmpConnection.IDLE,
    val devices: List<AmpDevice> = emptyList(),
    val device: AmpDevice? = null,
    /** The last device connected to, offered for a one-tap reconnect. */
    val lastDevice: AmpDevice? = null,
    /** The version string the amp reported, e.g. "DSP-680-31EQ-V1.0". */
    val firmware: String? = null,
    /** The amp didn't report the DTX480E's firmware tag: writes wait for [AmpLink.allowUnknownDevice]. */
    val unrecognised: Boolean = false,
    val outputs: List<AmpOutput?> = List(Dtx480e.OUTPUTS) { null },
    val system: AmpSystem? = null,
    /** The last problem, shown until the next connect. */
    val message: String? = null,
    /** Linked L/R pairs, as [AmpPairs.key]s; kept in this app, not on the amp. */
    val links: Set<Int> = emptySet(),
) {
    val ready: Boolean get() = connection == AmpConnection.READY
    val canWrite: Boolean get() = ready && !unrecognised

    /** The output that pairs with [output] by speaker role, linked or not. */
    fun partner(output: Int): Int? {
        val sys = system ?: return null
        return AmpPairs.partner(List(Dtx480e.OUTPUTS) { sys.role(it) }, output)
    }

    /** [partner] while the pair is linked, else null. */
    fun linkedPartner(output: Int): Int? = partner(output)?.takeIf { AmpPairs.key(output, it) in links }
}

/**
 * The link to the DTX480E, over Bluetooth LE or its USB port (the same frames either way: see
 * [Dtx480eHid]): connect, read everything, then keep the amp in step
 * with the pages' edits. One request is in flight at a time, as with the amp's own app: each waits
 * for the amp's answer, is resent on an error answer or a 3 s silence, and five failures in a row
 * drop the link. Edits to the same block replace each other while queued, so holding a stepper
 * sends the latest value, not every step. When idle the link polls the amp's status (source,
 * volume, mute), which its remote and knob also change.
 *
 * USB is preferred: plugging the amp in connects it by USB, replacing a Bluetooth link, and
 * unplugging it drops the link. App-wide, so leaving the amp pages keeps the connection.
 */
@SuppressLint("MissingPermission") // Every Bluetooth call is behind hasPermissions().
object AmpLink {
    private val SERVICE: UUID = UUID.fromString("0000ae30-0000-1000-8000-00805f9b34fb")
    private val WRITE: UUID = UUID.fromString("0000ae01-0000-1000-8000-00805f9b34fb")
    private val NOTIFY: UUID = UUID.fromString("0000ae02-0000-1000-8000-00805f9b34fb")
    private val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    private const val PREFS = "external_amp"
    private const val KEY_ADDRESS = "address"
    private const val KEY_NAME = "name"
    private const val KEY_LINKS = "links"
    private const val ACTION_USB_PERMISSION = "app.siphondsp.amp.USB_PERMISSION"

    private const val REPLY_TIMEOUT_MS = 3_000L
    private const val ATTEMPTS = 5
    private const val POLL_MS = 500L
    private const val SCAN_MS = 12_000L
    private const val GATT_OP_TIMEOUT_MS = 2_000L

    /** After a main-block edit, ignore the status poll's source/volume/mute this long, so a
     *  poll answered before the write landed doesn't flick the value back. */
    private const val MAIN_SETTLE_MS = 1_500L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _state = MutableStateFlow(AmpState())
    val state: StateFlow<AmpState> = _state.asStateFlow()

    private lateinit var appContext: Context
    // Set on the main thread, read on the binder threads the GATT callbacks run on.
    @Volatile private var gatt: BluetoothGatt? = null
    @Volatile private var writeChar: BluetoothGattCharacteristic? = null
    @Volatile private var usb: AmpUsbConnection? = null
    private var session: Job? = null
    private var scanStop: Job? = null

    private val reader = Dtx480eFrameReader()
    private val replies = Channel<Dtx480eFrameReader.Event>(Channel.UNLIMITED)
    private val gattOp = Mutex()
    @Volatile private var opDone: CompletableDeferred<Boolean>? = null
    @Volatile private var ready: CompletableDeferred<Boolean>? = null

    private val queueLock = Any()
    private val queue = LinkedHashMap<Long, Dtx480eRequest>()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    @Volatile private var mainEditedAt = 0L

    fun init(context: Context) {
        if (::appContext.isInitialized) return
        appContext = context.applicationContext
        val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val links = prefs.getStringSet(KEY_LINKS, emptySet()).orEmpty().mapNotNull { it.toIntOrNull() }.toSet()
        _state.update { it.copy(links = links) }
        val address = prefs.getString(KEY_ADDRESS, null)
        if (address != null) {
            _state.update { it.copy(lastDevice = AmpDevice(prefs.getString(KEY_NAME, null) ?: address, address)) }
        }
        val filter = IntentFilter().apply {
            addAction(ACTION_USB_PERMISSION)
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        ContextCompat.registerReceiver(appContext, usbReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        usbAmp()?.let(::connectUsb)
    }

    // ---------------------------------------------------------------- USB

    private fun usbManager(): UsbManager? = appContext.getSystemService(UsbManager::class.java)

    /** The amp, if it's plugged in by USB. */
    fun usbAmp(): UsbDevice? = runCatching { usbManager()?.deviceList?.values?.firstOrNull(Dtx480eHid::isAmp) }.getOrNull()

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val device = usbDeviceExtra(intent)?.takeIf(Dtx480eHid::isAmp) ?: return
            when (intent.action) {
                ACTION_USB_PERMISSION ->
                    if (intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) connectUsb(device)
                    else _state.update { it.copy(message = "USB access to the amp wasn't allowed") }
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> connectUsb(device)
                UsbManager.ACTION_USB_DEVICE_DETACHED ->
                    if (_state.value.device?.let { it.usb && it.address == device.deviceName } == true) disconnect("The amp's USB cable was unplugged")
            }
        }
    }

    private fun usbDeviceExtra(intent: Intent): UsbDevice? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
        }

    /**
     * Connects to the amp over USB, replacing any Bluetooth link; asks for USB access first if the
     * app doesn't have it yet (Android grants it without asking when the amp's plug-in opened the app).
     */
    fun connectUsb(device: UsbDevice) {
        if (!::appContext.isInitialized || !Dtx480eHid.isAmp(device)) return
        val current = _state.value
        if (current.device?.let { it.usb && it.address == device.deviceName } == true && current.connection != AmpConnection.IDLE) return
        val manager = usbManager() ?: return
        if (!manager.hasPermission(device)) {
            val intent = Intent(ACTION_USB_PERMISSION).setPackage(appContext.packageName)
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            manager.requestPermission(device, PendingIntent.getBroadcast(appContext, 0, intent, flags))
            return
        }
        stopScan()
        disconnect()
        val amp = AmpDevice("DTX480E (USB)", device.deviceName, usb = true)
        beginSession(amp)
        val link = AmpUsbConnection.open(manager, device)
        if (link == null) {
            disconnect("Couldn't open the amp's USB port")
            return
        }
        usb = link
        link.startReading { bytes -> received(bytes) }
        ready?.complete(true)
    }

    /** The runtime permissions scanning and connecting need on this Android version. */
    fun requiredPermissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }

    fun hasPermissions(context: Context): Boolean = requiredPermissions().all {
        ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
    }

    private fun adapter() = appContext.getSystemService(BluetoothManager::class.java)?.adapter

    fun bluetoothOn(): Boolean = adapter()?.isEnabled == true

    // ---------------------------------------------------------------- scanning

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val name = result.scanRecord?.deviceName ?: result.device.name ?: return
            val device = AmpDevice(name, result.device.address)
            _state.update { s ->
                if (s.devices.any { it.address == device.address }) s
                else s.copy(devices = (s.devices + device).sortedBy { it.name.lowercase() })
            }
        }

        override fun onScanFailed(errorCode: Int) {
            _state.update { it.copy(connection = AmpConnection.IDLE, message = "Bluetooth scan failed ($errorCode)") }
        }
    }

    fun startScan() {
        if (!hasPermissions(appContext) || _state.value.connection != AmpConnection.IDLE) return
        val scanner = adapter()?.takeIf { it.isEnabled }?.bluetoothLeScanner
        if (scanner == null) {
            _state.update { it.copy(message = "Bluetooth is off") }
            return
        }
        _state.update { it.copy(connection = AmpConnection.SCANNING, devices = emptyList(), message = null) }
        scanner.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), scanCallback)
        scanStop = scope.launch {
            delay(SCAN_MS)
            stopScan()
        }
    }

    fun stopScan() {
        scanStop?.cancel()
        scanStop = null
        if (_state.value.connection != AmpConnection.SCANNING) return
        runCatching { adapter()?.bluetoothLeScanner?.stopScan(scanCallback) }
        _state.update { it.copy(connection = AmpConnection.IDLE) }
    }

    // ---------------------------------------------------------------- connecting

    fun connect(device: AmpDevice) {
        if (!hasPermissions(appContext)) return
        stopScan()
        disconnect()
        val remote: BluetoothDevice = adapter()?.takeIf { it.isEnabled }?.getRemoteDevice(device.address) ?: run {
            _state.update { it.copy(message = "Bluetooth is off") }
            return
        }
        appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_ADDRESS, device.address).putString(KEY_NAME, device.name).apply()
        beginSession(device)
        gatt = remote.connectGatt(appContext, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
    }

    /** A fresh session for [device]: it starts reading the amp once [ready] completes. */
    private fun beginSession(device: AmpDevice) {
        reader.reset()
        while (replies.tryReceive().isSuccess) Unit
        synchronized(queueLock) { queue.clear() }
        ready = CompletableDeferred()
        _state.update {
            AmpState(
                connection = AmpConnection.CONNECTING,
                device = device,
                lastDevice = if (device.usb) it.lastDevice else device,
                links = it.links,
            )
        }
        session = scope.launch { runSession() }
    }

    fun disconnect(message: String? = null) {
        session?.cancel()
        session = null
        gatt?.let { g ->
            runCatching { g.disconnect() }
            runCatching { g.close() }
        }
        gatt = null
        writeChar = null
        usb?.close()
        usb = null
        ready?.complete(false)
        opDone?.complete(false)
        _state.update {
            it.copy(
                connection = if (it.connection == AmpConnection.SCANNING) it.connection else AmpConnection.IDLE,
                message = message ?: it.message,
            )
        }
    }

    /** Shows [state] as if an amp had sent it: render tests only, no link is opened. */
    @VisibleForTesting
    internal fun showForTest(state: AmpState) = _state.update { state }

    /** Lets writes go to an amp whose firmware string isn't the DTX480E's. */
    fun allowUnknownDevice() = _state.update { it.copy(unrecognised = false) }

    /**
     * Drops the link [g] belongs to, unless a reconnect has replaced it by the time this runs:
     * a late callback from an old connection must never close the new one.
     */
    private fun dropLater(g: BluetoothGatt, message: () -> String) {
        scope.launch { if (g == gatt) disconnect(message()) }
    }

    // Every callback first checks that [g] is the current connection: after a disconnect and a
    // quick reconnect, an old connection's late callback would otherwise set the new one's write
    // characteristic, complete its setup early or feed its reply stream.
    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (g != gatt) return
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                g.discoverServices()
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                dropLater(g) { if (_state.value.ready) "The amp disconnected" else "Couldn't connect ($status)" }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (g != gatt) return
            val service = g.getService(SERVICE)
            val write = service?.getCharacteristic(WRITE)
            val notify = service?.getCharacteristic(NOTIFY)
            if (status != BluetoothGatt.GATT_SUCCESS || write == null || notify == null) {
                dropLater(g) { "This device isn't a DTX480E (no control service)" }
                return
            }
            writeChar = write
            g.setCharacteristicNotification(notify, true)
            val cccd = notify.getDescriptor(CCCD)
            if (cccd == null) {
                ready?.complete(true)
                return
            }
            val enable = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            val started = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                g.writeDescriptor(cccd, enable) == BluetoothGatt.GATT_SUCCESS
            } else {
                @Suppress("DEPRECATION")
                cccd.value = enable
                @Suppress("DEPRECATION")
                g.writeDescriptor(cccd)
            }
            if (!started) ready?.complete(true)
        }

        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            if (g != gatt) return
            ready?.complete(true)
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            if (g != gatt) return
            opDone?.complete(status == BluetoothGatt.GATT_SUCCESS)
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
            if (g != gatt) return
            received(characteristic, value)
        }

        @Deprecated("Before Android 13")
        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if (g != gatt) return
            @Suppress("DEPRECATION")
            received(characteristic, characteristic.value ?: return)
        }
    }

    private fun received(characteristic: BluetoothGattCharacteristic, value: ByteArray) {
        if (characteristic.uuid != NOTIFY) return
        received(value)
    }

    private fun received(value: ByteArray) {
        synchronized(reader) { reader.feed(value) }.forEach { replies.trySend(it) }
    }

    // ---------------------------------------------------------------- the session

    private suspend fun runSession() {
        if (withTimeoutOrNull(15_000) { ready?.await() } != true) {
            disconnect(_state.value.message ?: "Couldn't connect")
            return
        }
        _state.update { it.copy(connection = AmpConnection.LOADING) }
        for (request in Dtx480eCodec.loadRequests()) {
            if (!exchange(request)) return
        }
        _state.update { it.copy(connection = AmpConnection.READY) }
        while (true) {
            val next = synchronized(queueLock) {
                queue.entries.firstOrNull()?.let { queue.remove(it.key) }
            }
            val ok = if (next != null) {
                exchange(next)
            } else {
                withTimeoutOrNull(POLL_MS) { wake.receive() }
                if (synchronized(queueLock) { queue.isEmpty() }) exchange(Dtx480eCodec.statusRequest()) else true
            }
            if (!ok) return
        }
    }

    /** Sends [request] until the amp answers it; false (and the link dropped) after [ATTEMPTS]. */
    private suspend fun exchange(request: Dtx480eRequest): Boolean {
        val frame = request.encode()
        repeat(ATTEMPTS) {
            while (replies.tryReceive().isSuccess) Unit
            if (!sendFrame(frame)) return@repeat
            val deadline = SystemClock.elapsedRealtime() + REPLY_TIMEOUT_MS
            while (true) {
                val left = deadline - SystemClock.elapsedRealtime()
                if (left <= 0) break
                val event = withTimeoutOrNull(left) { replies.receive() } ?: break
                if (event !is Dtx480eFrameReader.Event.Frame) break // corrupt: resend
                val reply = event.reply
                if (reply.type == Dtx480eFrame.REPLY_ERROR) break
                if (!reply.answers(request)) continue
                if (reply.type == Dtx480eFrame.REPLY_DATA) handleData(reply)
                return true
            }
        }
        Timber.w("Amp didn't answer $request")
        disconnect("The amp stopped answering")
        return false
    }

    private suspend fun sendFrame(frame: ByteArray): Boolean {
        usb?.let { link -> return withContext(Dispatchers.IO) { link.send(frame) } }
        return sendBle(frame)
    }

    private suspend fun sendBle(frame: ByteArray): Boolean = gattOp.withLock {
        val g = gatt ?: return false
        val c = writeChar ?: return false
        for (chunk in Dtx480eFrame.chunks(frame)) {
            val done = CompletableDeferred<Boolean>()
            opDone = done
            val started = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                g.writeCharacteristic(c, chunk, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE) == BluetoothGatt.GATT_SUCCESS
            } else {
                @Suppress("DEPRECATION")
                c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                @Suppress("DEPRECATION")
                c.value = chunk
                @Suppress("DEPRECATION")
                g.writeCharacteristic(c)
            }
            if (!started || withTimeoutOrNull(GATT_OP_TIMEOUT_MS) { done.await() } != true) return false
        }
        true
    }

    private fun handleData(reply: Dtx480eReply) {
        val p = reply.payload
        when (reply.dataType) {
            Dtx480e.DATA_OUTPUT -> {
                val out = Dtx480eCodec.decodeOutput(p) ?: return
                if (reply.channel !in 0 until Dtx480e.OUTPUTS) return
                _state.update { s -> s.copy(outputs = s.outputs.toMutableList().also { it[reply.channel] = out }) }
            }
            Dtx480e.DATA_SYSTEM -> when (reply.channel) {
                Dtx480e.SYS_VERSION -> {
                    val text = String(ByteArray(minOf(17, p.size)) { p[it] }, Charsets.US_ASCII).trimEnd('\u0000', ' ')
                    _state.update { it.copy(firmware = text, unrecognised = !text.contains(Dtx480e.FIRMWARE_TAG)) }
                }
                Dtx480e.SYS_MAIN -> updateSystem { it.copy(main = p.copyOf(8)) }
                Dtx480e.SYS_SPEAKERS -> updateSystem { it.copy(speakers = p.copyOf(32)) }
                Dtx480e.SYS_SOURCE_LEVELS -> updateSystem { it.copy(sourceLevels = p.copyOf(8)) }
                Dtx480e.SYS_PREFS -> updateSystem { it.copy(prefs = p.copyOf(8)) }
                Dtx480e.SYS_MISC -> updateSystem { it.copy(misc = p.copyOf(8)) }
                Dtx480e.SYS_STATUS -> {
                    if (p.size < 4 || SystemClock.elapsedRealtime() - mainEditedAt < MAIN_SETTLE_MS) return
                    if (synchronized(queueLock) { queue.values.any { it.dataType == Dtx480e.DATA_SYSTEM && it.channel == Dtx480e.SYS_MAIN } }) return
                    updateSystem { s ->
                        val main = s.main.copyOf()
                        main[0] = p[0]
                        main[2] = p[1]
                        main[3] = p[2]
                        main[5] = p[3]
                        s.copy(main = main)
                    }
                }
            }
        }
    }

    private fun updateSystem(change: (AmpSystem) -> AmpSystem) =
        _state.update { it.copy(system = change(it.system ?: AmpSystem())) }

    // ---------------------------------------------------------------- edits from the pages

    private fun enqueue(vararg requests: Dtx480eRequest) {
        synchronized(queueLock) { requests.forEach { queue[it.key] = it } }
        wake.trySend(Unit)
    }

    /**
     * Links or unlinks [output] with its L/R partner: while linked, an edit to either side follows to
     * the other ([AmpPairs.mirror]). Turning the link on changes neither side.
     */
    fun setLinked(output: Int, linked: Boolean) {
        val partner = _state.value.partner(output) ?: return
        val key = AmpPairs.key(output, partner)
        _state.update { it.copy(links = if (linked) it.links + key else it.links - key) }
        if (::appContext.isInitialized) {
            appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putStringSet(KEY_LINKS, _state.value.links.map { it.toString() }.toSet()).apply()
        }
    }

    /** Sets output [index]'s band [band], and its linked partner's; the amp gets them as soon as the queue reaches them. */
    fun setBand(index: Int, band: Int, value: AmpEqBand) =
        setOutput(index) { it.copy(bands = it.bands.toMutableList().also { b -> b[band] = value }) }

    /**
     * Replaces output [index]'s level, delay, polarity, crossover, mix or EQ; only changed blocks are
     * sent. With [mirror], the edit follows to a linked partner; bulk edits (copy an EQ, flat an
     * output) pass false, since they set values rather than step them.
     */
    fun setOutput(index: Int, mirror: Boolean = true, change: (AmpOutput) -> AmpOutput) {
        val s = _state.value
        val old = s.outputs.getOrNull(index) ?: return
        if (!s.canWrite) return
        val new = change(old)
        if (new == old) return
        val partner = if (mirror) s.linkedPartner(index) else null
        val partnerOld = partner?.let { s.outputs[it] }
        val partnerNew = partnerOld?.let { AmpPairs.mirror(old, new, it) }
        _state.update { st ->
            st.copy(outputs = st.outputs.toMutableList().also {
                it[index] = new
                if (partner != null && partnerNew != null) it[partner] = partnerNew
            })
        }
        val writes = writesFor(index, old, new) +
            if (partner != null && partnerOld != null && partnerNew != null) writesFor(partner, partnerOld, partnerNew) else emptyList()
        enqueue(*writes.toTypedArray())
    }

    private fun writesFor(index: Int, old: AmpOutput, new: AmpOutput): List<Dtx480eRequest> = buildList {
        if (Dtx480eCodec.basicPayload(new).contentEquals(Dtx480eCodec.basicPayload(old)).not()) add(Dtx480eCodec.writeBasic(index, new))
        if (Dtx480eCodec.xoverPayload(new).contentEquals(Dtx480eCodec.xoverPayload(old)).not()) add(Dtx480eCodec.writeXover(index, new))
        for (g in 0 until 3) {
            if (new.mix.subList(g * 8, g * 8 + 8) != old.mix.subList(g * 8, g * 8 + 8)) add(Dtx480eCodec.writeMix(index, new, g))
        }
        new.bands.forEachIndexed { b, band -> if (band != old.bands[b]) add(Dtx480eCodec.writeBand(index, b, band)) }
    }

    /** Source, main volume, main mute, speaker roles or input levels: each changed block is sent. */
    fun setSystem(change: (AmpSystem) -> AmpSystem) {
        val s = _state.value
        val old = s.system ?: return
        if (!s.canWrite) return
        val new = change(old)
        val writes = buildList {
            if (!new.main.contentEquals(old.main)) add(Dtx480eCodec.writeMain(new))
            if (!new.speakers.contentEquals(old.speakers)) add(Dtx480eCodec.writeSpeakers(new))
            if (!new.sourceLevels.contentEquals(old.sourceLevels)) add(Dtx480eCodec.writeInputLevels(new))
        }
        if (writes.isEmpty()) return
        if (!new.main.contentEquals(old.main)) mainEditedAt = SystemClock.elapsedRealtime()
        _state.update { it.copy(system = new) }
        enqueue(*writes.toTypedArray())
    }

    /**
     * Gives [output] speaker role [role]; with [defaults], also the crossover and input mix the amp's
     * app gives that role ([AmpRoles.withDefaults]). A role another output's role conflicts with is
     * refused, as in the amp's app.
     */
    fun setRole(output: Int, role: Int, defaults: Boolean) {
        val sys = _state.value.system ?: return
        if (!AmpRoles.allowed(List(Dtx480e.OUTPUTS) { sys.role(it) }, output, role)) return
        setSystem { it.withRole(output, role) }
        if (defaults) setOutput(output, mirror = false) { AmpRoles.withDefaults(it, role) }
    }
}
