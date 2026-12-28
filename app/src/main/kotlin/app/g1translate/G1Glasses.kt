package app.g1translate

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import app.g1translate.core.G1Protocol
import app.g1translate.core.G1Protocol.Side
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Bluetooth link to both arms of the G1. Finds them, reconnects when they drop out, and shows
 * whatever was last passed to [show]. Text that is replaced before it could be sent is skipped.
 *
 * Bluetooth events and connection state live on one handler thread; sending happens on another,
 * because each packet waits for the glasses to confirm it.
 */
@SuppressLint("MissingPermission")
class G1Glasses(
    private val context: Context,
    private val minGapMs: () -> Int,
    private val onStatus: (text: String, connected: Boolean) -> Unit,
) {

    private val adapter = context.getSystemService(BluetoothManager::class.java).adapter
    private val thread = HandlerThread("glasses").apply { start() }
    private val handler = Handler(thread.looper)
    private val lock = Object()

    private var wanted: String? = null
    private var shown: String? = null
    @Volatile private var closing = false
    private var sequence = 0
    @Volatile private var arms: Map<Side, Arm> = emptyMap()
    private val found = mutableMapOf<String, MutableMap<Side, BluetoothDevice>>()
    private var scanning = false

    private val sender = Thread(::sendLoop, "glasses-send").apply { start() }

    init {
        handler.post(::find)
    }

    fun show(text: String) = synchronized(lock) {
        wanted = text
        lock.notifyAll()
    }

    /** Leaves the text screen and disconnects. May take up to a few seconds; don't call on the main thread. */
    fun close() {
        synchronized(lock) {
            closing = true
            lock.notifyAll()
        }
        sender.join(4_000)
        handler.post {
            handler.removeCallbacksAndMessages(null)
            stopScan()
            arms.values.forEach { it.disconnect() }
            thread.quitSafely()
        }
    }

    // Finding

    private fun find() {
        if (adapter?.isEnabled != true) {
            onStatus("Glasses: turn on Bluetooth", false)
            handler.postDelayed(::find, 5_000)
            return
        }
        onStatus("Glasses: searching", false)
        // Glasses that are already linked to the phone may not advertise, so try known ones first.
        adapter.bondedDevices.forEach { consider(it, it.name) }
        if (arms.isEmpty()) {
            scanning = true
            adapter.bluetoothLeScanner?.startScan(
                null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), scan,
            )
        }
    }

    private val scan = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            handler.post { consider(result.device, result.scanRecord?.deviceName ?: result.device.name) }
        }

        override fun onScanFailed(errorCode: Int) = Report.add("scan failed: $errorCode")
    }

    private fun consider(device: BluetoothDevice, name: String?) {
        val arm = G1Protocol.parseName(name) ?: return
        if (arms.isNotEmpty()) return
        val pair = found.getOrPut(arm.pair) { mutableMapOf() }
        if (pair.put(arm.side, device) == null) Report.add("found ${arm.side} of pair ${arm.pair}, bond ${device.bondState}")
        if (pair.size < 2) return
        stopScan()
        arms = pair.mapValues { (side, d) -> Arm(side, d) }
        reportStatus()
        // One at a time: Android handles overlapping connection attempts badly.
        arms.getValue(Side.LEFT).connect()
        handler.postDelayed({ arms.getValue(Side.RIGHT).connect() }, 1_500)
    }

    private fun stopScan() {
        if (scanning) adapter.bluetoothLeScanner?.stopScan(scan)
        scanning = false
    }

    private fun reportStatus() = onStatus(
        when (arms.values.count { it.ready }) {
            2 -> "Glasses: connected"
            1 -> "Glasses: connecting (one side ready)"
            else -> "Glasses: connecting"
        },
        bothReady(),
    )

    // Sending

    private fun sendLoop() {
        var nextHeartbeat = 0L
        while (true) {
            val text = synchronized(lock) {
                while (!closing && (wanted == shown || !bothReady())) {
                    val now = System.nanoTime() / 1_000_000
                    if (bothReady() && now >= nextHeartbeat) break
                    lock.wait(if (bothReady()) (nextHeartbeat - now).coerceAtLeast(1) else 1_000)
                }
                if (closing) null else wanted.takeIf { it != shown }
            }
            if (closing) {
                if (bothReady()) sendToBoth(listOf(G1Protocol.EXIT))
                return
            }
            if (text != null) {
                val started = System.nanoTime()
                val ok = sendToBoth(G1Protocol.text(text, sequence++))
                if (ok) synchronized(lock) { shown = text }
                else Report.add("text not confirmed after ${(System.nanoTime() - started) / 1_000_000} ms")
                Thread.sleep(if (ok) minGapMs().toLong() else 1_000)
            }
            val now = System.nanoTime() / 1_000_000
            if (now >= nextHeartbeat) {
                nextHeartbeat = now + HEARTBEAT_MS
                if (!sendToBoth(listOf(G1Protocol.heartbeat(sequence++)))) Report.add("heartbeat not confirmed")
            }
        }
    }

    private fun bothReady() = arms.size == 2 && arms.values.all { it.ready }

    /** Even Realities asks for the left side first, then the right after the left has confirmed. */
    private fun sendToBoth(packets: List<ByteArray>): Boolean {
        val left = arms.getValue(Side.LEFT).send(packets)
        val right = arms.getValue(Side.RIGHT).send(packets)
        return left && right
    }

    private inner class Arm(val side: Side, val device: BluetoothDevice) : BluetoothGattCallback() {
        @Volatile var ready = false
        private var gatt: BluetoothGatt? = null
        private var write: BluetoothGattCharacteristic? = null
        private val replies = LinkedBlockingQueue<ByteArray>()
        private var failures = 0
        private var unanswered = 0

        fun connect() {
            Report.add("$side connecting")
            gatt?.close()
            gatt = device.connectGatt(context, false, this, BluetoothDevice.TRANSPORT_LE, BluetoothDevice.PHY_LE_1M_MASK, handler)
            handler.postDelayed(giveUp, 35_000)
        }

        fun disconnect() {
            ready = false
            handler.removeCallbacks(giveUp)
            gatt?.disconnect()
            gatt?.close()
            gatt = null
        }

        private val giveUp = Runnable { if (!ready) retry("timeout") }

        private fun retry(reason: String) {
            disconnect()
            failures++
            val wait = (2_000L * failures).coerceAtMost(20_000)
            Report.add("$side lost: $reason, again in $wait ms")
            synchronized(lock) { shown = null }
            reportStatus()
            handler.postDelayed(::connect, wait)
        }

        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (g !== gatt) return
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> if (!g.requestMtu(G1Protocol.MTU)) g.discoverServices()
                BluetoothProfile.STATE_DISCONNECTED -> retry("status $status")
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            Report.add("$side packet size $mtu, status $status")
            if (write == null || !ready) g.discoverServices()
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            val service = g.getService(UUID.fromString(G1Protocol.SERVICE))
            val notify = service?.getCharacteristic(UUID.fromString(G1Protocol.NOTIFY))
            write = service?.getCharacteristic(UUID.fromString(G1Protocol.WRITE))
            val config = notify?.getDescriptor(UUID.fromString(G1Protocol.NOTIFY_CONFIG))
            if (write == null || config == null) return retry("text service not found, status $status")
            g.setCharacteristicNotification(notify, true)
            g.writeDescriptor(config, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
        }

        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) return retry("notifications refused, status $status")
            if (device.bondState == BluetoothDevice.BOND_NONE) device.createBond()
            g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
            handler.postDelayed({
                if (g !== gatt) return@postDelayed
                g.writeCharacteristic(write!!, G1Protocol.INIT, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE)
                handler.removeCallbacks(giveUp)
                failures = 0
                unanswered = 0
                ready = true
                Report.add("$side ready")
                reportStatus()
                synchronized(lock) { lock.notifyAll() }
            }, 500)
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            if (value.isNotEmpty()) replies.offer(value)
        }

        /** Called on the sending thread. */
        fun send(packets: List<ByteArray>): Boolean = packets.all(::sendOne)

        private fun sendOne(packet: ByteArray): Boolean {
            replies.clear()
            if (!ready || !write(packet)) return false
            val deadline = System.nanoTime() + REPLY_MS * 1_000_000
            while (true) {
                val left = deadline - System.nanoTime()
                val reply = (if (left > 0) replies.poll(left, TimeUnit.NANOSECONDS) else null) ?: break
                if (reply[0] == packet[0]) {
                    unanswered = 0
                    if (!G1Protocol.isSuccess(reply)) Report.add("$side refused ${packet[0]}: ${reply.take(4)}")
                    return G1Protocol.isSuccess(reply)
                }
            }
            if (++unanswered == MAX_UNANSWERED) handler.post { if (ready) retry("no answers") }
            return false
        }

        private fun write(packet: ByteArray): Boolean {
            repeat(10) {
                val g = gatt ?: return false
                val target = write ?: return false
                val result = g.writeCharacteristic(target, packet, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE)
                if (result == BluetoothStatusCodes.SUCCESS) return true
                Thread.sleep(20) // The previous write is still going out.
            }
            return false
        }
    }

    private companion object {
        const val HEARTBEAT_MS = 8_000L
        const val REPLY_MS = 1_000L
        const val MAX_UNANSWERED = 5
    }
}
