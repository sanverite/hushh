package app.hushh

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.location.LocationManager
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.os.PowerManager
import android.os.SystemClock
import app.hushh.mesh.MeshCore
import app.hushh.mesh.NearbyFeed
import app.hushh.mesh.RadioCommand
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import java.util.UUID

/**
 * The Android Bluetooth adapter: carries the Mesh core's radio commands to the phone's radio and
 * feeds the core what happens there. Central always; peripheral (GATT server and advertising) where
 * the phone can advertise, else it only connects out and Nearby shows "can't be discovered".
 *
 * Every call into the core happens on the main thread, where the core already runs (#70 moves it to
 * its own thread). Bluetooth callbacks arrive on binder threads and are posted there.
 *
 * Link IDs: an outgoing Link has the device's address, an incoming one `in:` and the address.
 *
 * Known limit: on Android 12 and below a notification's bytes are read from the characteristic
 * object that our own writes also set, so in a rare race one received packet is lost.
 */
@SuppressLint("MissingPermission") // every Bluetooth call happens only while hasPermissions() holds
class AndroidRadio(private val context: Context, private val core: MeshCore, private val feed: NearbyFeed) {
    private val main = Handler(Looper.getMainLooper())
    private val bluetooth = context.getSystemService(BluetoothManager::class.java)
    private val power = context.getSystemService(PowerManager::class.java)

    /** What we last told the core about the radio; null until the first check. */
    private var radioOn: Boolean? = null
    private var server: BluetoothGattServer? = null
    private var characteristic: BluetoothGattCharacteristic? = null
    private var scanning = false

    /** Links we connected out, by device address, including connects not up yet. */
    private val outgoing = mutableMapOf<String, Outgoing>()

    /** Devices connected to our GATT server, by Link ID. A Link is reported once it subscribes or writes. */
    private val incoming = mutableMapOf<String, Incoming>()

    private class Outgoing(val gatt: BluetoothGatt) {
        var characteristic: BluetoothGattCharacteristic? = null
        var writeSize = DEFAULT_ATT_MTU - ATT_HEADER
        val link = WriteQueue()
    }

    private class Incoming(val device: BluetoothDevice) {
        var reported = false

        /** Refused by the core but kept open, because the connection also carries our Link out to it. */
        var dropped = false
        var writeSize = DEFAULT_ATT_MTU - ATT_HEADER

        /** A long write from the central, in parts, until it executes. */
        var prepared = ByteArray(0)
        val link = WriteQueue()
    }

    /** One write in flight per Link, as Android's Bluetooth stack requires. */
    private class WriteQueue {
        val waiting = ArrayDeque<ByteArray>()
        var busy = false
    }

    /** Checks the radio once a second from now on: on, allowed, and how to scan. */
    fun begin() {
        // A quick off and on can fall between two checks; the broadcast never misses it.
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1) == BluetoothAdapter.STATE_TURNING_OFF) turnedOff()
                check()
            }
        }
        ContextCompat.registerReceiver(
            context, receiver, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        main.post(object : Runnable {
            override fun run() {
                check()
                main.postDelayed(this, CHECK_EVERY)
            }
        })
    }

    /** Called by the core, on the main thread. Anything that calls the core back is posted, never reentrant. */
    fun handle(command: RadioCommand) {
        when (command) {
            RadioCommand.Start -> start()
            is RadioCommand.Connect -> connect(command.deviceId)
            is RadioCommand.Disconnect -> disconnect(command.linkId)
            is RadioCommand.Write -> write(command.linkId, command.bytes)
        }
    }

    /**
     * The radio counts as on when Bluetooth is on and allowed, and before Android 12 also Location,
     * without which scans find nothing.
     */
    private fun check() {
        val location = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ||
            LocationManagerCompat.isLocationEnabled(context.getSystemService(LocationManager::class.java))
        val on = bluetooth.adapter?.isEnabled == true && hasPermissions(context) && location
        if (on != radioOn) {
            radioOn = on
            if (!on) stop()
            core.radioChanged(on)
        }
        if (on) updateScan()
    }

    private fun turnedOff() {
        if (radioOn != true) return
        radioOn = false
        stop()
        core.radioChanged(false)
    }

    private fun start() {
        val adapter = bluetooth.adapter ?: return
        if (adapter.bluetoothLeAdvertiser == null || !adapter.isMultipleAdvertisementSupported) feed.discoverable(false)
        if (server == null) openServer()
        updateScan()
    }

    /** Closes everything; the core drops its Links when told the radio is off. */
    private fun stop() {
        stopScan()
        runCatching { bluetooth.adapter?.bluetoothLeAdvertiser?.stopAdvertising(advertiseCallback) }
        for (link in outgoing.values) link.gatt.close()
        outgoing.clear()
        incoming.clear()
        server?.close()
        server = null
        characteristic = null
    }

    // Peripheral role: our GATT server, and advertising once its service is added.

    private fun openServer() {
        val server = bluetooth.openGattServer(context, serverCallback) ?: return feed.discoverable(false)
        val characteristic = BluetoothGattCharacteristic(
            CHARACTERISTIC_UUID,
            BluetoothGattCharacteristic.PROPERTY_NOTIFY or BluetoothGattCharacteristic.PROPERTY_WRITE or
                BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE or BluetoothGattCharacteristic.PROPERTY_READ,
            BluetoothGattCharacteristic.PERMISSION_READ or BluetoothGattCharacteristic.PERMISSION_WRITE,
        )
        characteristic.addDescriptor(
            BluetoothGattDescriptor(CCCD_UUID, BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE),
        )
        val service = BluetoothGattService(SERVICE_UUID, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        service.addCharacteristic(characteristic)
        this.server = server
        this.characteristic = characteristic
        server.addService(service)
    }

    private fun advertise() {
        val advertiser = bluetooth.adapter?.bluetoothLeAdvertiser ?: return feed.discoverable(false)
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_BALANCED)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM)
            .setConnectable(true)
            .build()
        // No device name, for privacy, as bitchat.
        val data = AdvertiseData.Builder().addServiceUuid(ParcelUuid(SERVICE_UUID)).setIncludeDeviceName(false).build()
        advertiser.startAdvertising(settings, data, advertiseCallback)
    }

    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings) {
            main.post { feed.discoverable(true) }
        }

        override fun onStartFailure(errorCode: Int) {
            // Already advertising is fine; anything else means other phones can't find this one.
            if (errorCode != ADVERTISE_FAILED_ALREADY_STARTED) main.post { feed.discoverable(false) }
        }
    }

    private val serverCallback = object : BluetoothGattServerCallback() {
        override fun onServiceAdded(status: Int, service: BluetoothGattService) {
            main.post { if (status == BluetoothGatt.GATT_SUCCESS) advertise() else feed.discoverable(false) }
        }

        // Android reports every LE connection here, ours as central too, so a central only becomes
        // a Link once it subscribes or writes.
        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            main.post {
                val id = INCOMING + device.address
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    incoming.getOrPut(id) { Incoming(device) }
                } else if (incoming.remove(id)?.reported == true) {
                    core.linkDisconnected(id)
                }
            }
        }

        override fun onMtuChanged(device: BluetoothDevice, mtu: Int) {
            main.post {
                val id = INCOMING + device.address
                val link = incoming[id] ?: return@post
                link.writeSize = writeSizeOf(mtu)
                if (link.reported && !link.dropped) core.writeSizeChanged(id, link.writeSize)
            }
        }

        override fun onDescriptorWriteRequest(
            device: BluetoothDevice, requestId: Int, descriptor: BluetoothGattDescriptor,
            preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray?,
        ) {
            if (responseNeeded) server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, null)
            val subscribed = value?.contentEquals(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == true
            main.post { if (subscribed) report(device) }
        }

        override fun onCharacteristicWriteRequest(
            device: BluetoothDevice, requestId: Int, characteristic: BluetoothGattCharacteristic,
            preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray?,
        ) {
            if (responseNeeded) server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, value)
            val bytes = value ?: return
            main.post {
                val link = report(device) ?: return@post
                if (link.dropped) return@post
                if (!preparedWrite) {
                    core.bytesReceived(INCOMING + device.address, bytes)
                } else if (offset == link.prepared.size && offset + bytes.size <= MAX_LONG_WRITE) {
                    link.prepared += bytes
                }
            }
        }

        override fun onExecuteWrite(device: BluetoothDevice, requestId: Int, execute: Boolean) {
            server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, null)
            main.post {
                val link = incoming[INCOMING + device.address] ?: return@post
                val bytes = link.prepared
                link.prepared = ByteArray(0)
                if (execute && bytes.isNotEmpty() && !link.dropped) core.bytesReceived(INCOMING + device.address, bytes)
            }
        }

        override fun onCharacteristicReadRequest(device: BluetoothDevice, requestId: Int, offset: Int, characteristic: BluetoothGattCharacteristic) {
            server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, ByteArray(0))
        }

        override fun onNotificationSent(device: BluetoothDevice, status: Int) {
            main.post {
                val link = incoming[INCOMING + device.address] ?: return@post
                link.link.busy = false
                sendNext(INCOMING + device.address)
            }
        }
    }

    /** Reports a central as an incoming Link the first time it subscribes or writes. */
    private fun report(device: BluetoothDevice): Incoming? {
        val id = INCOMING + device.address
        val link = incoming.getOrPut(id) { Incoming(device) }
        if (!link.reported) {
            link.reported = true
            core.linkConnected(id, link.writeSize, incoming = true)
        }
        // The core may have refused it (full, or ignored).
        return incoming[id]
    }

    // Central role: scanning, and Links we connect out.

    /**
     * Scans continuously with the screen on or below 2 Links; with the screen off, 5 s of every 15,
     * or 3 s of every 18 at 6 Links or more.
     */
    private fun updateScan() {
        val links = outgoing.size + incoming.values.count { it.reported }
        val want = when {
            power.isInteractive || links < 2 -> true
            links >= 6 -> SystemClock.elapsedRealtime() % 18_000 < 3_000
            else -> SystemClock.elapsedRealtime() % 15_000 < 5_000
        }
        if (want && !scanning) startScan() else if (!want && scanning) stopScan()
    }

    private fun startScan() {
        val scanner = bluetooth.adapter?.bluetoothLeScanner ?: return
        val filter = ScanFilter.Builder().setServiceUuid(ParcelUuid(SERVICE_UUID)).build()
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES)
            .build()
        scanner.startScan(listOf(filter), settings, scanCallback)
        scanning = true
    }

    private fun stopScan() {
        if (!scanning) return
        scanning = false
        runCatching { bluetooth.adapter?.bluetoothLeScanner?.stopScan(scanCallback) }
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            if (result.isConnectable) main.post { core.deviceFound(result.device.address, result.rssi) }
        }

        // For example after 5 starts in 30 s: the next check tries again.
        override fun onScanFailed(errorCode: Int) {
            main.post { scanning = false }
        }
    }

    private fun connect(address: String) {
        val adapter = bluetooth.adapter ?: return
        val gatt = adapter.getRemoteDevice(address).connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE) ?: return
        outgoing[address] = Outgoing(gatt)
    }

    private fun disconnect(linkId: String) {
        if (linkId.startsWith(INCOMING)) {
            val link = incoming[linkId] ?: return
            if (link.device.address in outgoing) {
                // One connection carries both Links; cancelling it would cut our Link out too.
                link.dropped = true
                link.link.waiting.clear()
            } else {
                incoming.remove(linkId)
                server?.cancelConnection(link.device)
            }
        } else {
            val link = outgoing.remove(linkId) ?: return
            link.gatt.disconnect()
            link.gatt.close()
        }
        // Closed by us, so Android won't always call back: tell the core ourselves.
        main.post { core.linkDisconnected(linkId) }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            main.post {
                val address = gatt.device.address
                if (outgoing[address]?.gatt !== gatt) return@post
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    gatt.requestMtu(MAX_MTU)
                } else {
                    outgoing.remove(address)
                    gatt.close()
                    core.linkDisconnected(address)
                }
            }
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            main.post {
                val link = outgoing[gatt.device.address]?.takeIf { it.gatt === gatt } ?: return@post
                if (status == BluetoothGatt.GATT_SUCCESS) link.writeSize = writeSizeOf(mtu)
                gatt.discoverServices()
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            main.post {
                val link = outgoing[gatt.device.address]?.takeIf { it.gatt === gatt } ?: return@post
                val characteristic = gatt.getService(SERVICE_UUID)?.getCharacteristic(CHARACTERISTIC_UUID)
                if (characteristic == null) return@post disconnect(gatt.device.address)
                link.characteristic = characteristic
                gatt.setCharacteristicNotification(characteristic, true)
                val cccd = characteristic.getDescriptor(CCCD_UUID) ?: return@post disconnect(gatt.device.address)
                writeDescriptor(gatt, cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
            }
        }

        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            main.post {
                val link = outgoing[gatt.device.address]?.takeIf { it.gatt === gatt } ?: return@post
                if (status != BluetoothGatt.GATT_SUCCESS) return@post disconnect(gatt.device.address)
                core.linkConnected(gatt.device.address, link.writeSize)
            }
        }

        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
            main.post { core.bytesReceived(gatt.device.address, value) }
        }

        @Deprecated("Android 12 and below")
        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return
            @Suppress("DEPRECATION") val value = characteristic.value?.copyOf() ?: return
            main.post { core.bytesReceived(gatt.device.address, value) }
        }

        override fun onCharacteristicWrite(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            main.post {
                val link = outgoing[gatt.device.address]?.takeIf { it.gatt === gatt } ?: return@post
                link.link.busy = false
                sendNext(gatt.device.address)
            }
        }
    }

    // Writes: one at a time per Link.

    private fun write(linkId: String, bytes: ByteArray) {
        val queue = queueOf(linkId) ?: return
        queue.waiting.addLast(bytes)
        sendNext(linkId)
    }

    private fun queueOf(linkId: String) =
        if (linkId.startsWith(INCOMING)) incoming[linkId]?.takeIf { !it.dropped }?.link else outgoing[linkId]?.link

    private fun sendNext(linkId: String) {
        val queue = queueOf(linkId) ?: return
        while (!queue.busy) {
            val bytes = queue.waiting.removeFirstOrNull() ?: return
            // A write the stack refuses is dropped; the Mesh never retries per hop (ADR-0005).
            queue.busy = send(linkId, bytes)
        }
    }

    private fun send(linkId: String, bytes: ByteArray): Boolean {
        if (linkId.startsWith(INCOMING)) {
            val link = incoming[linkId] ?: return false
            val server = server ?: return false
            val characteristic = characteristic ?: return false
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                server.notifyCharacteristicChanged(link.device, characteristic, false, bytes) == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                characteristic.value = bytes
                @Suppress("DEPRECATION")
                server.notifyCharacteristicChanged(link.device, characteristic, false)
            }
        }
        val link = outgoing[linkId] ?: return false
        val characteristic = link.characteristic ?: return false
        val type = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            link.gatt.writeCharacteristic(characteristic, bytes, type) == BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            characteristic.writeType = type
            @Suppress("DEPRECATION")
            characteristic.value = bytes
            @Suppress("DEPRECATION")
            link.gatt.writeCharacteristic(characteristic)
        }
    }

    private fun writeDescriptor(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, value: ByteArray) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            gatt.writeDescriptor(descriptor, value)
        } else {
            @Suppress("DEPRECATION")
            descriptor.value = value
            @Suppress("DEPRECATION")
            gatt.writeDescriptor(descriptor)
        }
    }

    companion object {
        /** One write is the MTU less the ATT header, and never more than the 512 bytes an attribute holds. */
        private fun writeSizeOf(mtu: Int) = minOf(mtu - ATT_HEADER, 512)

        /** bitchat's mainnet service and its one characteristic (bitchat iOS `BLEService`). */
        val SERVICE_UUID: UUID = UUID.fromString("F47B5E2D-4A9E-4C5A-9B3F-8E1D2C3A4B5C")
        val CHARACTERISTIC_UUID: UUID = UUID.fromString("A1B2C3D4-E5F6-4A5B-8C9D-0E1F2A3B4C5D")
        private val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        private const val INCOMING = "in:"
        private const val CHECK_EVERY = 1_000L
        private const val MAX_MTU = 517
        private const val DEFAULT_ATT_MTU = 23
        private const val ATT_HEADER = 3

        /** A central's long write is kept up to this size, more than any bitchat packet in one write. */
        private const val MAX_LONG_WRITE = 64 * 1024

        /** The permissions Bluetooth needs: the Bluetooth ones from Android 12, location before. */
        val PERMISSIONS: Array<String> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_ADVERTISE)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }

        fun hasPermissions(context: Context) = PERMISSIONS.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
    }
}
