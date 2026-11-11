package com.oak404.redcast.toys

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
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** A toy nearby, from a scan. */
data class FoundToy(val address: String, val name: String, val rssi: Int)

/** A toy this phone remembers, and how its link is. */
data class ToyInfo(
    val address: String,
    val name: String,
    /** The model's key ("lush-4"), or "" when unknown. */
    val modelKey: String,
    val modelName: String,
    /** idle, connecting, connected or lost. */
    val state: String,
    val battery: Int?,
)

data class ToyStatus(
    val supported: Boolean = false,
    val permitted: Boolean = false,
    val bluetoothOn: Boolean = false,
    val scanning: Boolean = false,
    val found: List<FoundToy> = emptyList(),
    val toys: List<ToyInfo> = emptyList(),
) {
    val connected: Boolean get() = toys.any { it.state == "connected" }
}

/**
 * Lovense toys straight over Bluetooth, with no Lovense app in between, ported
 * from Chronicle's ToyLink. Each toy speaks short text commands ([Lovense])
 * over one write and one notify characteristic.
 *
 * This is the last stop before the toy: every level is capped at the
 * viewer's ceiling here too, a toy is sent 0 before the phone lets go of it,
 * and [onLinkLost] tells the player when a link drops so it stops the run.
 * Timing and auto-stop live in [ToyGovernor].
 *
 * Everything runs on the main thread; Bluetooth callbacks post back to it.
 */
@SuppressLint("MissingPermission")
class ToyLink(
    context: Context,
    private val ceiling: () -> Int,
    /** How each toy plays, by address; a toy without an entry plays [ToyPref]'s defaults. */
    private val prefs: () -> Map<String, ToyPref> = { emptyMap() },
) {

    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val store = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private val _status = MutableStateFlow(ToyStatus())
    val status: StateFlow<ToyStatus> = _status.asStateFlow()

    /** What each connected toy's motors were last sent, by address (dev overlay). */
    private val _sent = MutableStateFlow<Map<String, IntArray>>(emptyMap())
    val sent: StateFlow<Map<String, IntArray>> = _sent.asStateFlow()

    /** Co-play: the partner pressed their stop. Their toys stay still until they start again. */
    private val _partnerStopped = MutableStateFlow(false)
    val partnerStopped: StateFlow<Boolean> = _partnerStopped.asStateFlow()

    fun setPartnerStopped(stopped: Boolean) {
        _partnerStopped.value = stopped
    }

    /** Set by whoever is driving the toys, to stop when a link drops. */
    var onLinkLost: (() -> Unit)? = null

    private inner class Link(val address: String, var name: String) {
        var gatt: BluetoothGatt? = null
        var tx: BluetoothGattCharacteristic? = null
        val queue = CommandQueue(scheduler) { command ->
            val gatt = gatt
            val out = tx
            gatt != null && out != null && write(gatt, out, command)
        }
        var state = "idle"
        var battery: Int? = null
        var toyType = ""
        var firmware = 0
        /** What each motor was last sent (already capped). */
        var levels = IntArray(0)
        lateinit var poll: Runnable
        lateinit var endTest: Runnable

        val model: Lovense.Model get() = Lovense.modelFor(toyType, firmware, name)
        val connected: Boolean get() = gatt != null && tx != null
    }

    private val scheduler = object : Scheduler {
        override fun post(delayMs: Long, task: Runnable) {
            main.postDelayed(task, delayMs)
        }

        override fun cancel(task: Runnable) {
            main.removeCallbacks(task)
        }
    }

    private var scanning = false
    private var watching = false
    private val endWatch = Runnable { if (watching) stopScan() }
    private val release = Runnable { disconnect() }
    private val found = LinkedHashMap<String, FoundToy>()
    private val links = LinkedHashMap<String, Link>()
    private val endScan = Runnable { stopScan() }

    init {
        publish()
    }

    // ---- Remembered toys and permissions --------------------------------------

    private fun rememberedToys(): LinkedHashMap<String, String> {
        val out = LinkedHashMap<String, String>()
        runCatching { JSONArray(store.getString(KEY_TOYS, "[]")) }.getOrNull()?.let { list ->
            for (i in 0 until list.length()) {
                val toy = list.optJSONObject(i) ?: continue
                val address = toy.optString("address")
                if (address.isNotBlank()) out[address] = toy.optString("name", "Lovense toy")
            }
        }
        return out
    }

    private fun saveRemembered(toys: Map<String, String>) {
        val list = JSONArray()
        toys.forEach { (address, name) -> list.put(JSONObject().put("address", address).put("name", name)) }
        store.edit().putString(KEY_TOYS, list.toString()).apply()
    }

    val hasToys: Boolean get() = rememberedToys().isNotEmpty()

    fun permitted(): Boolean = permissions().all {
        app.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
    }

    private fun adapter() = (app.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    private fun bluetoothOn(): Boolean = runCatching { adapter()?.isEnabled == true }.getOrDefault(false)

    /** Refresh what the screens show: permissions and Bluetooth may have changed. */
    fun refresh() = publish()

    private fun publish() {
        val toys = rememberedToys().map { (address, name) ->
            val link = links[address]
            ToyInfo(
                address = address,
                name = name,
                modelKey = (link?.model ?: Lovense.modelFor("", 0, name)).key,
                modelName = (link?.model ?: Lovense.modelFor("", 0, name)).name,
                state = link?.state ?: "idle",
                battery = link?.battery,
            )
        }
        _status.value = ToyStatus(
            supported = app.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE),
            permitted = permitted(),
            bluetoothOn = bluetoothOn(),
            scanning = scanning && !watching,
            found = found.values.filter { it.address !in rememberedToys() }.sortedByDescending { it.rssi },
            toys = toys,
        )
    }

    // ---- Finding toys -----------------------------------------------------------

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val name = result.scanRecord?.deviceName ?: runCatching { result.device.name }.getOrNull() ?: return
            if (!name.startsWith(Lovense.NAME_PREFIX)) return
            main.post {
                val address = result.device.address
                found[address] = FoundToy(address, name, result.rssi)
                // A remembered toy came into range: connect.
                val remembered = rememberedToys()
                if (remembered.containsKey(address) && links[address]?.gatt == null) {
                    connect(address, remembered[address].takeUnless { it.isNullOrBlank() } ?: name)
                    if (watching && remembered.keys.all { links[it]?.gatt != null }) stopScan()
                }
                publish()
            }
        }

        override fun onScanFailed(errorCode: Int) {
            Log.w(TAG, "scan failed $errorCode")
            main.post {
                scanning = false
                publish()
            }
        }
    }

    /** Look for nearby Lovense toys for a few seconds. */
    fun scan() {
        if (!permitted() || !bluetoothOn()) return publish()
        val scanner = adapter()?.bluetoothLeScanner ?: return
        stopScan()
        found.clear()
        watching = false
        scanning = true
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        runCatching { scanner.startScan(null, settings, scanCallback) }.onFailure { scanning = false }
        main.postDelayed(endScan, SCAN_MS)
        publish()
    }

    /**
     * Quietly wait for the remembered toys to switch on, then connect. Called wherever a toy is
     * about to be wanted (the player, the Toys settings) and after a link drops. It gives up after
     * [WATCH_MS], so a toy left in a drawer doesn't keep the phone scanning; the next call looks again.
     */
    fun watch() {
        main.removeCallbacks(release)
        val waiting = rememberedToys().keys.filter { links[it]?.gatt == null }
        if (waiting.isEmpty() || !permitted() || !bluetoothOn()) return publish()
        if (scanning) {
            // Already looking: keep looking for a while longer.
            if (watching) {
                main.removeCallbacks(endWatch)
                main.postDelayed(endWatch, WATCH_MS)
            }
            return publish()
        }
        val scanner = adapter()?.bluetoothLeScanner ?: return
        watching = true
        scanning = true
        val filters = waiting.map { ScanFilter.Builder().setDeviceAddress(it).build() }
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_POWER).build()
        runCatching { scanner.startScan(filters, settings, scanCallback) }.onFailure { scanning = false }
        main.removeCallbacks(endWatch)
        main.postDelayed(endWatch, WATCH_MS)
        publish()
    }

    /**
     * The app left the screen. Stop looking for toys now, and let go of the ones held after
     * [RELEASE_MS] unless the app is back by then ([watch] cancels it), so a toy isn't kept from
     * its own app, and the phone's Bluetooth isn't kept busy, by a Redcast nobody is looking at.
     */
    fun onAppHidden() {
        if (watching) stopScan()
        main.removeCallbacks(release)
        if (links.values.any { it.gatt != null }) main.postDelayed(release, RELEASE_MS)
    }

    /**
     * Everything still, right now, skipping the line: for when the app is going down and nothing
     * queued can be counted on to go out. Best effort; safe to call from any thread.
     */
    fun stopNow() {
        for (link in links.values.toList()) {
            val gatt = link.gatt ?: continue
            val out = link.tx ?: continue
            val model = link.model
            runCatching { Lovense.commands(model, IntArray(model.motors.size)).forEach { write(gatt, out, it) } }
        }
    }

    private fun stopScan() {
        main.removeCallbacks(endScan)
        main.removeCallbacks(endWatch)
        if (scanning) runCatching { adapter()?.bluetoothLeScanner?.stopScan(scanCallback) }
        scanning = false
        watching = false
        publish()
    }

    // ---- Connecting -------------------------------------------------------------

    /** Add this toy (remembered from now on) and connect to it. */
    fun pick(address: String) {
        val remembered = rememberedToys()
        if (!remembered.containsKey(address) && remembered.size >= MAX_TOYS) return
        remembered[address] = found[address]?.name ?: remembered[address] ?: "Lovense toy"
        saveRemembered(remembered)
        links[address]?.let { disconnectOne(it) }
        connect(address, remembered.getValue(address))
        publish()
    }

    /** Stop it, let go, and don't look for it again. */
    fun forget(address: String) {
        links[address]?.let { disconnectOne(it) }
        links.remove(address)
        val remembered = rememberedToys()
        remembered.remove(address)
        saveRemembered(remembered)
        publish()
    }

    private fun connect(address: String, name: String) {
        if (!permitted()) return
        val device: BluetoothDevice = runCatching { adapter()?.getRemoteDevice(address) }.getOrNull() ?: return
        val link = links.getOrPut(address) { newLink(address, name) }
        if (link.gatt != null) return
        link.name = name
        link.state = "connecting"
        link.gatt = runCatching {
            device.connectGatt(app, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
        }.getOrNull()
        if (link.gatt == null) link.state = "lost"
    }

    private fun newLink(address: String, name: String): Link {
        val link = Link(address, name)
        link.endTest = Runnable { if (link.connected) setLevelsOn(link, IntArray(link.model.motors.size), force = true) }
        link.poll = object : Runnable {
            var polls = 0
            override fun run() {
                if (link.state != "connected") return
                polls += 1
                if (polls % BATTERY_EVERY == 0) send(link, "Battery;")
                main.postDelayed(this, POLL_MS)
            }
        }
        return link
    }

    /** Stop and let go of every toy, but keep them remembered. */
    fun disconnect() {
        main.removeCallbacks(release)
        links.values.toList().forEach { disconnectOne(it) }
        publish()
    }

    private fun disconnectOne(link: Link) {
        main.removeCallbacks(link.poll)
        main.removeCallbacks(link.endTest)
        val gatt = link.gatt
        val out = link.tx
        val model = link.model
        link.gatt = null
        link.tx = null
        link.queue.clear()
        link.levels = IntArray(0)
        if (gatt != null) {
            // Stop first, and give the stop a moment to reach the toy.
            if (out != null) Lovense.commands(model, IntArray(model.motors.size)).forEach { write(gatt, out, it) }
            main.postDelayed({
                runCatching { gatt.disconnect() }
                runCatching { gatt.close() }
            }, 300)
        }
        if (link.state != "idle") link.state = "lost"
    }

    private fun linkOf(gatt: BluetoothGatt): Link? = links.values.firstOrNull { it.gatt === gatt }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            main.post {
                val link = linkOf(gatt) ?: return@post
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    runCatching { gatt.discoverServices() }
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    runCatching { gatt.close() }
                    val wasOn = link.connected
                    link.gatt = null
                    link.tx = null
                    link.queue.clear()
                    link.levels = IntArray(0)
                    main.removeCallbacks(link.poll)
                    link.state = "lost"
                    publish()
                    if (wasOn) onLinkLost?.invoke()
                    // Wait for it to come back on.
                    main.postDelayed({ watch() }, 2_000)
                }
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            main.post {
                val link = linkOf(gatt) ?: return@post
                val service = gatt.services.firstOrNull { service ->
                    service.uuid == OLD_SERVICE || service.uuid == UART_SERVICE ||
                        service.uuid.toString().lowercase().endsWith(LOVENSE_SUFFIX)
                }
                val writable = BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE
                val out = service?.characteristics?.firstOrNull { it.properties and writable != 0 }
                val back = service?.characteristics?.firstOrNull { it.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0 }
                if (out == null) {
                    Log.w(TAG, "no Lovense service on ${gatt.device.address}")
                    disconnectOne(link)
                    publish()
                    return@post
                }
                link.tx = out
                link.queue.clear()
                if (back != null) {
                    runCatching { gatt.setCharacteristicNotification(back, true) }
                    back.getDescriptor(CCCD)?.let { descriptor ->
                        val ok = runCatching {
                            if (Build.VERSION.SDK_INT >= 33) {
                                gatt.writeDescriptor(descriptor, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == BluetoothGatt.GATT_SUCCESS
                            } else {
                                @Suppress("DEPRECATION")
                                descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                                @Suppress("DEPRECATION")
                                gatt.writeDescriptor(descriptor)
                            }
                        }.getOrDefault(false)
                        // Writes wait for the descriptor to be set (or for the queue to give up on it).
                        if (ok) link.queue.hold()
                    }
                }
                link.state = "connected"
                // Whatever it was doing before this phone took it, it starts still.
                setLevelsOn(link, IntArray(link.model.motors.size), force = true)
                send(link, "DeviceType;")
                send(link, "Battery;")
                main.removeCallbacks(link.poll)
                main.postDelayed(link.poll, POLL_MS)
                publish()
            }
        }

        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            main.post { linkOf(gatt)?.queue?.written() }
        }

        override fun onCharacteristicWrite(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            main.post { linkOf(gatt)?.queue?.written() }
        }

        @Deprecated("Android 12 and older")
        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            @Suppress("DEPRECATION")
            val value = characteristic.value ?: return
            heard(gatt, String(value))
        }

        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
            heard(gatt, String(value))
        }
    }

    /** What a toy says back: its type (`EI:3:...;`) or battery (`85;`). */
    private fun heard(gatt: BluetoothGatt, raw: String) {
        val reply = raw.trim().trimEnd(';')
        main.post {
            val link = linkOf(gatt) ?: return@post
            when {
                reply.contains(':') -> {
                    val parts = reply.split(':')
                    link.toyType = parts[0].filter { it.isLetterOrDigit() }.take(8)
                    link.firmware = parts.getOrNull(1)?.trim()?.toIntOrNull() ?: 0
                    if (link.levels.size != link.model.motors.size) link.levels = IntArray(link.model.motors.size)
                }
                reply.trimStart('s').toIntOrNull() != null -> {
                    link.battery = reply.trimStart('s').toInt().coerceIn(0, 100)
                }
            }
            publish()
        }
    }

    // ---- Commands ---------------------------------------------------------------

    /** [urgent] for a stop: it goes ahead of anything else waiting. */
    private fun send(link: Link, command: String, urgent: Boolean = false) = link.queue.send(command, urgent)

    private fun write(gatt: BluetoothGatt, out: BluetoothGattCharacteristic, command: String): Boolean {
        val bytes = command.toByteArray()
        val type = if (out.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0) {
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        } else {
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        }
        return runCatching {
            if (Build.VERSION.SDK_INT >= 33) {
                gatt.writeCharacteristic(out, bytes, type) == BluetoothGatt.GATT_SUCCESS
            } else {
                @Suppress("DEPRECATION")
                out.writeType = type
                @Suppress("DEPRECATION")
                out.value = bytes
                @Suppress("DEPRECATION")
                gatt.writeCharacteristic(out)
            }
        }.getOrDefault(false)
    }

    /**
     * A short buzz to check a toy is paired: half the ceiling (at least a
     * gentle 3) for [TEST_MS], then still.
     */
    fun test(address: String) {
        val link = links[address]?.takeIf { it.connected } ?: return
        main.removeCallbacks(link.endTest)
        setLevelsOn(link, Lovense.motorLevels(link.model, maxOf(3, ceiling() / 2)), force = false)
        main.postDelayed(link.endTest, TEST_MS)
    }

    /** Every connected toy at [level] (0-20), never above the ceiling. 0 stops them. */
    fun setLevel(level: Int) {
        for (link in links.values) {
            if (!link.connected) continue
            setLevelsOn(link, Lovense.motorLevels(link.model, level), force = level == 0)
        }
    }

    /**
     * Each connected toy plays its own part of [signals]: its role, its own top, split across its
     * motors, and nothing if it's switched off or its person stopped. [Signals.ZERO] stops them all.
     */
    fun setMix(signals: Signals) {
        val all = prefs()
        val stop = signals == Signals.ZERO
        val connected = links.values.filter { it.connected }
        val first = connected.map { all[it.address] ?: ToyPref() }.firstOrNull { it.enabled }?.role ?: ToyRole.Rhythm
        val out = HashMap<String, IntArray>()
        for (link in connected) {
            val pref = all[link.address] ?: ToyPref()
            val stopped = pref.owner == ToyOwner.Partner && _partnerStopped.value
            val levels = ToyMix.levels(link.model, pref, signals, ceiling(), first, stopped)
            setLevelsOn(link, levels, force = stop)
            out[link.address] = link.levels
        }
        _sent.value = out
    }

    /** Only what changed goes out, except a full stop. */
    private fun setLevelsOn(link: Link, requested: IntArray, force: Boolean) {
        val model = link.model
        val top = ceiling().coerceIn(0, Lovense.MAX_LEVEL)
        val next = IntArray(model.motors.size) { requested.getOrElse(it) { 0 }.coerceIn(0, top) }
        val before = if (link.levels.size == next.size) Lovense.commands(model, link.levels) else emptyList()
        val stop = next.all { it == 0 }
        Lovense.commands(model, next).forEachIndexed { index, command ->
            if (force || before.getOrNull(index) != command) send(link, command, urgent = stop)
        }
        link.levels = next
    }

    companion object {
        private const val TAG = "RedcastToy"
        private const val PREFS = "toys"
        private const val KEY_TOYS = "toys"
        private const val SCAN_MS = 12_000L
        /** How long a quiet watch for remembered toys runs before giving up. */
        private const val WATCH_MS = 120_000L
        /** How long the toys are held after the app leaves the screen. */
        private const val RELEASE_MS = 60_000L

        private const val POLL_MS = 5_000L
        /** Battery every minute while connected. */
        private const val BATTERY_EVERY = 12
        /** Toys held at once (Android manages about seven GATT links). */
        const val MAX_TOYS = 4
        const val TEST_MS = 2_000L

        private val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        private val OLD_SERVICE: UUID = UUID.fromString("0000fff0-0000-1000-8000-00805f9b34fb")
        private val UART_SERVICE: UUID = UUID.fromString("6e400001-b5a3-f393-e0a9-e50e24dcca9e")
        private const val LOVENSE_SUFFIX = "-4bd4-bbd5-a6920e4c5653"

        fun permissions(): Array<String> = if (Build.VERSION.SDK_INT >= 31) {
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
    }
}
