package app.hushh

import app.hushh.mesh.MeshCore
import app.hushh.messaging.Messaging
import app.hushh.mesh.RadioCommand
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCSignatureOverride
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.CoreBluetooth.CBATTErrorSuccess
import platform.CoreBluetooth.CBATTRequest
import platform.CoreBluetooth.CBAdvertisementDataServiceUUIDsKey
import platform.CoreBluetooth.CBAttributePermissionsReadable
import platform.CoreBluetooth.CBAttributePermissionsWriteable
import platform.CoreBluetooth.CBCentral
import platform.CoreBluetooth.CBCentralManager
import platform.CoreBluetooth.CBCentralManagerDelegateProtocol
import platform.CoreBluetooth.CBCentralManagerOptionRestoreIdentifierKey
import platform.CoreBluetooth.CBCentralManagerRestoredStatePeripheralsKey
import platform.CoreBluetooth.CBCentralManagerScanOptionAllowDuplicatesKey
import platform.CoreBluetooth.CBCharacteristic
import platform.CoreBluetooth.CBCharacteristicPropertyNotify
import platform.CoreBluetooth.CBCharacteristicPropertyRead
import platform.CoreBluetooth.CBCharacteristicPropertyWrite
import platform.CoreBluetooth.CBCharacteristicPropertyWriteWithoutResponse
import platform.CoreBluetooth.CBCharacteristicWriteWithoutResponse
import platform.CoreBluetooth.CBManagerStatePoweredOn
import platform.CoreBluetooth.CBMutableCharacteristic
import platform.CoreBluetooth.CBMutableService
import platform.CoreBluetooth.CBPeripheral
import platform.CoreBluetooth.CBPeripheralDelegateProtocol
import platform.CoreBluetooth.CBPeripheralManager
import platform.CoreBluetooth.CBPeripheralManagerDelegateProtocol
import platform.CoreBluetooth.CBPeripheralManagerOptionRestoreIdentifierKey
import platform.CoreBluetooth.CBPeripheralManagerRestoredStateServicesKey
import platform.CoreBluetooth.CBPeripheralStateConnected
import platform.CoreBluetooth.CBPeripheralStateConnecting
import platform.CoreBluetooth.CBService
import platform.CoreBluetooth.CBUUID
import platform.Foundation.NSData
import platform.Foundation.NSDate
import platform.Foundation.NSError
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSNumber
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSUUID
import platform.Foundation.create
import platform.Foundation.timeIntervalSince1970
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIApplicationWillEnterForegroundNotification
import platform.darwin.NSObject
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import platform.posix.memcpy

/**
 * The iOS Bluetooth adapter: carries the Mesh core's radio commands to CoreBluetooth and feeds the
 * core what happens there, as central and peripheral. CoreBluetooth calls back on the main queue,
 * where the core runs; calls back into the core from a command are dispatched, never reentrant.
 *
 * Link IDs: an outgoing Link has the peripheral's identifier, an incoming one `in:` and the
 * central's. A central becomes a Link when it subscribes (so iOS tells us when it leaves); its
 * writes before that are dropped. iOS can't drop a central, so dropping an incoming Link only stops
 * using it, for [DROPPED_FOR], after which the core is asked again.
 *
 * In the background iOS stops our tick loop, so every event first ticks the core. On going to the
 * background, pending connects (no timeout) go to devices seen in the last 15 minutes, so iOS wakes
 * hushh when they come near. Both managers use state restoration; after iOS ends the app, it is
 * restored once the UI starts the Mesh again (starting the Mesh without UI is #70).
 */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
class IosRadio(private val core: MeshCore, private val messaging: Messaging) :
    NSObject(), CBCentralManagerDelegateProtocol, CBPeripheralManagerDelegateProtocol, CBPeripheralDelegateProtocol {

    private lateinit var central: CBCentralManager
    private lateinit var peripheralManager: CBPeripheralManager
    private var characteristic: CBMutableCharacteristic? = null
    private var serviceAdded = false
    private var radioOn: Boolean? = null
    private var started = false
    private var lastTick = 0L

    /** Peripherals found by scanning or restored, with when last seen: Connect needs the object. */
    private val seen = LinkedHashMap<String, Pair<CBPeripheral, Long>>()

    /** Links we connect out, by peripheral identifier, including connects not up yet. */
    private val outgoing = mutableMapOf<String, Outgoing>()

    /** Pending connects made for the background, which the core didn't ask for. */
    private val pending = mutableSetOf<String>()

    /** Centrals that subscribed or wrote, by Link ID. */
    private val incoming = mutableMapOf<String, Incoming>()

    private class Outgoing(val peripheral: CBPeripheral) {
        var characteristic: CBCharacteristic? = null
        var reported = false

        /** The write the core handed over, until CoreBluetooth has room for it. */
        var waiting: ByteArray? = null
    }

    private class Incoming(val central: CBCentral) {
        var droppedAt: Long? = null
        val dropped get() = droppedAt != null
        var waiting: ByteArray? = null
    }

    private var closed = false
    private val observers = mutableListOf<Any>()

    fun begin() {
        messaging.keepOpenHint(true)
        central = CBCentralManager(this, null, mapOf<Any?, Any>(CBCentralManagerOptionRestoreIdentifierKey to "app.hushh.central"))
        peripheralManager = CBPeripheralManager(this, null, mapOf<Any?, Any>(CBPeripheralManagerOptionRestoreIdentifierKey to "app.hushh.peripheral"))
        val center = NSNotificationCenter.defaultCenter
        observers += center.addObserverForName(UIApplicationDidEnterBackgroundNotification, null, NSOperationQueue.mainQueue) { _ -> armPendingConnects() }
        observers += center.addObserverForName(UIApplicationWillEnterForegroundNotification, null, NSOperationQueue.mainQueue) { _ -> cancelPendingConnects() }
    }

    fun handle(command: RadioCommand) {
        if (closed) return
        when (command) {
            RadioCommand.Start -> start()
            is RadioCommand.Connect -> connect(command.deviceId)
            is RadioCommand.Disconnect -> disconnect(command.linkId)
            is RadioCommand.Write -> write(command.linkId, command.bytes)
        }
    }

    /** As [Radio.close]. */
    fun close() {
        closed = true
        observers.forEach { NSNotificationCenter.defaultCenter.removeObserver(it) }
        central.delegate = null
        peripheralManager.delegate = null
        if (central.state == CBManagerStatePoweredOn) {
            central.stopScan()
            for (link in outgoing.values) cancel(link.peripheral)
        }
        if (peripheralManager.state == CBManagerStatePoweredOn) {
            peripheralManager.stopAdvertising()
            peripheralManager.removeAllServices()
        }
        outgoing.clear()
        pending.clear()
        incoming.clear()
        seen.clear()
    }

    /** The core, ticked first if our tick loop stopped (in the background). */
    private fun core(): MeshCore {
        val now = now()
        if (now - lastTick >= 100) {
            lastTick = now
            core.tick(now)
        }
        return core
    }

    private fun now() = (NSDate().timeIntervalSince1970 * 1000).toLong()

    private fun later(block: () -> Unit) = dispatch_async(dispatch_get_main_queue(), block)

    private fun start() {
        started = true
        central.scanForPeripheralsWithServices(listOf(SERVICE), mapOf<Any?, Any>(CBCentralManagerScanOptionAllowDuplicatesKey to true))
        advertise()
        // Links restored as connected need their characteristic found again in this process.
        for ((_, link) in outgoing) {
            if (link.characteristic == null && link.peripheral.state == CBPeripheralStateConnected) {
                link.peripheral.discoverServices(listOf(SERVICE))
            }
        }
    }

    private fun advertise() {
        if (!started || peripheralManager.state != CBManagerStatePoweredOn) return
        if (!serviceAdded) {
            val characteristic = CBMutableCharacteristic(
                CHARACTERISTIC,
                CBCharacteristicPropertyNotify or CBCharacteristicPropertyWrite or CBCharacteristicPropertyWriteWithoutResponse or
                    CBCharacteristicPropertyRead,
                null,
                CBAttributePermissionsReadable or CBAttributePermissionsWriteable,
            )
            val service = CBMutableService(SERVICE, true)
            service.setCharacteristics(listOf(characteristic))
            this.characteristic = characteristic
            serviceAdded = true
            peripheralManager.addService(service) // advertising starts once it is added
            return
        }
        // No local name, for privacy, as bitchat.
        if (!peripheralManager.isAdvertising) peripheralManager.startAdvertising(mapOf<Any?, Any>(CBAdvertisementDataServiceUUIDsKey to listOf(SERVICE)))
    }

    // Radio on or off: the central's state decides.

    override fun centralManagerDidUpdateState(central: CBCentralManager) {
        val on = central.state == CBManagerStatePoweredOn
        if (on == radioOn) return
        radioOn = on
        if (!on) {
            // Commands are refused once off; forget everything and let the core drop its Links.
            started = false
            outgoing.clear()
            pending.clear()
            incoming.clear()
        }
        core().radioChanged(on)
    }

    override fun centralManager(central: CBCentralManager, willRestoreState: Map<Any?, *>) {
        @Suppress("UNCHECKED_CAST")
        val restored = willRestoreState[CBCentralManagerRestoredStatePeripheralsKey] as? List<CBPeripheral> ?: return
        val now = now()
        for (peripheral in restored) {
            val id = peripheral.identifier.UUIDString
            peripheral.delegate = this
            seen[id] = peripheral to now
            if (peripheral.state == CBPeripheralStateConnected || peripheral.state == CBPeripheralStateConnecting) {
                outgoing[id] = Outgoing(peripheral)
                if (peripheral.state == CBPeripheralStateConnecting) pending += id
            }
        }
    }

    // Central role.

    override fun centralManager(central: CBCentralManager, didDiscoverPeripheral: CBPeripheral, advertisementData: Map<Any?, *>, RSSI: NSNumber) {
        val id = didDiscoverPeripheral.identifier.UUIDString
        seen.remove(id)
        seen[id] = didDiscoverPeripheral to now()
        while (seen.size > MAX_SEEN) seen.remove(seen.keys.first())
        // 127 means iOS couldn't read the signal.
        if (RSSI.intValue != 127) core().deviceFound(id, RSSI.intValue)
    }

    private fun connect(id: String) {
        val peripheral = seen[id]?.first
            ?: central.retrievePeripheralsWithIdentifiers(listOf(NSUUID(id))).firstOrNull() as? CBPeripheral
        if (peripheral == null) return later { core().linkDisconnected(id) }
        peripheral.delegate = this
        // The core asked, so it is no longer a background pending connect to cancel on foreground.
        pending.remove(id)
        if (id !in outgoing) outgoing[id] = Outgoing(peripheral)
        central.connectPeripheral(peripheral, null)
    }

    override fun centralManager(central: CBCentralManager, didConnectPeripheral: CBPeripheral) {
        // A connect we already gave up on (cancelled, or the radio went off meanwhile) is closed.
        if (didConnectPeripheral.identifier.UUIDString !in outgoing) return cancel(didConnectPeripheral)
        didConnectPeripheral.discoverServices(listOf(SERVICE))
    }

    @ObjCSignatureOverride
    override fun centralManager(central: CBCentralManager, didDisconnectPeripheral: CBPeripheral, error: NSError?) {
        ended(didDisconnectPeripheral.identifier.UUIDString)
    }

    @ObjCSignatureOverride
    override fun centralManager(central: CBCentralManager, didFailToConnectPeripheral: CBPeripheral, error: NSError?) {
        ended(didFailToConnectPeripheral.identifier.UUIDString)
    }

    private fun ended(id: String) {
        pending.remove(id)
        if (outgoing.remove(id) != null) core().linkDisconnected(id)
    }

    override fun peripheral(peripheral: CBPeripheral, didDiscoverServices: NSError?) {
        val service = peripheral.services?.firstOrNull { (it as CBService).UUID == SERVICE } as? CBService
        if (service == null) return cancel(peripheral)
        peripheral.discoverCharacteristics(listOf(CHARACTERISTIC), service)
    }

    override fun peripheral(peripheral: CBPeripheral, didDiscoverCharacteristicsForService: CBService, error: NSError?) {
        val link = outgoing[peripheral.identifier.UUIDString] ?: return
        val characteristic = didDiscoverCharacteristicsForService.characteristics
            ?.firstOrNull { (it as CBCharacteristic).UUID == CHARACTERISTIC } as? CBCharacteristic
        if (characteristic == null) return cancel(peripheral)
        link.characteristic = characteristic
        peripheral.setNotifyValue(true, characteristic)
    }

    @ObjCSignatureOverride
    override fun peripheral(peripheral: CBPeripheral, didUpdateNotificationStateForCharacteristic: CBCharacteristic, error: NSError?) {
        val id = peripheral.identifier.UUIDString
        val link = outgoing[id] ?: return
        if (error != null || !didUpdateNotificationStateForCharacteristic.isNotifying) return cancel(peripheral)
        if (link.reported) return
        link.reported = true
        pending.remove(id)
        core().linkConnected(id, peripheral.maximumWriteValueLengthForType(CBCharacteristicWriteWithoutResponse).toInt())
    }

    @ObjCSignatureOverride
    override fun peripheral(peripheral: CBPeripheral, didUpdateValueForCharacteristic: CBCharacteristic, error: NSError?) {
        val id = peripheral.identifier.UUIDString
        if (outgoing[id]?.reported != true) return
        val bytes = didUpdateValueForCharacteristic.value?.toByteArray() ?: return
        core().bytesReceived(id, bytes)
    }

    override fun peripheralIsReadyToSendWriteWithoutResponse(peripheral: CBPeripheral) {
        sendOut(peripheral.identifier.UUIDString)
    }

    private fun cancel(peripheral: CBPeripheral) = central.cancelPeripheralConnection(peripheral)

    /** Pending connects to devices seen in the last 15 minutes, in the free outgoing slots. */
    private fun armPendingConnects() {
        if (radioOn != true) return
        val now = now()
        val free = MAX_OUTGOING - outgoing.size
        val targets = seen.entries.reversed()
            .filter { (id, seen) -> id !in outgoing && now - seen.second <= RECENT_FOR }
            .take(maxOf(0, free))
        for ((id, seen) in targets) {
            seen.first.delegate = this
            outgoing[id] = Outgoing(seen.first)
            pending += id
            central.connectPeripheral(seen.first, null)
        }
    }

    /** Back in the foreground scanning finds what is near, so pending connects that never came up are cancelled. */
    private fun cancelPendingConnects() {
        for (id in pending.toList()) {
            val link = outgoing[id] ?: continue
            if (link.reported) continue
            pending.remove(id)
            outgoing.remove(id)
            cancel(link.peripheral)
        }
    }

    // Peripheral role.

    override fun peripheralManagerDidUpdateState(peripheral: CBPeripheralManager) {
        // When the radio goes off iOS drops our service; it is added again when it returns.
        if (peripheral.state == CBManagerStatePoweredOn) advertise() else serviceAdded = false
    }

    override fun peripheralManager(peripheral: CBPeripheralManager, willRestoreState: Map<Any?, *>) {
        @Suppress("UNCHECKED_CAST")
        val services = willRestoreState[CBPeripheralManagerRestoredStateServicesKey] as? List<CBMutableService> ?: return
        val restored = services.firstOrNull { it.UUID == SERVICE }
            ?.characteristics?.firstOrNull { (it as CBCharacteristic).UUID == CHARACTERISTIC } as? CBMutableCharacteristic ?: return
        characteristic = restored
        serviceAdded = true
    }

    override fun peripheralManager(peripheral: CBPeripheralManager, didAddService: CBService, error: NSError?) {
        if (error != null) serviceAdded = false else advertise()
    }

    @ObjCSignatureOverride
    override fun peripheralManager(peripheral: CBPeripheralManager, central: CBCentral, didSubscribeToCharacteristic: CBCharacteristic) {
        report(central)
    }

    @ObjCSignatureOverride
    override fun peripheralManager(peripheral: CBPeripheralManager, central: CBCentral, didUnsubscribeFromCharacteristic: CBCharacteristic) {
        val id = INCOMING + central.identifier.UUIDString
        val link = incoming.remove(id) ?: return
        if (!link.dropped) core().linkDisconnected(id)
    }

    /**
     * One call can carry several separate writes (each at offset 0), or one long write in parts
     * (later offsets continue it). Each packet goes to the core once complete. Writes from a central
     * that hasn't subscribed are dropped.
     */
    override fun peripheralManager(peripheral: CBPeripheralManager, didReceiveWriteRequests: List<*>) {
        val requests = didReceiveWriteRequests.filterIsInstance<CBATTRequest>()
        for ((id, parts) in requests.groupBy { INCOMING + it.central.identifier.UUIDString }) {
            val link = incoming[id] ?: continue
            if (!usable(link)) continue
            val packets = mutableListOf<ByteArray>()
            for (part in parts) {
                val bytes = part.value?.toByteArray() ?: continue
                val last = packets.lastOrNull()
                if (part.offset.toInt() != 0 && last != null && part.offset.toInt() == last.size) {
                    packets[packets.lastIndex] = last + bytes
                } else {
                    packets += bytes
                }
            }
            for (packet in packets) if (packet.isNotEmpty()) core().bytesReceived(id, packet)
        }
        requests.firstOrNull()?.let { peripheral.respondToRequest(it, CBATTErrorSuccess) }
    }

    override fun peripheralManagerIsReadyToUpdateSubscribers(peripheral: CBPeripheralManager) {
        for (id in incoming.keys.toList()) sendIn(id)
    }

    /** Reports a central as an incoming Link when it subscribes. */
    private fun report(central: CBCentral) {
        val id = INCOMING + central.identifier.UUIDString
        if (id in incoming) return
        incoming[id] = Incoming(central)
        core().linkConnected(id, central.maximumUpdateValueLength.toInt(), incoming = true)
    }

    /** Whether a central's Link is in use. One the core dropped is offered to it again after [DROPPED_FOR]. */
    private fun usable(link: Incoming): Boolean {
        val droppedAt = link.droppedAt ?: return true
        if (now() - droppedAt < DROPPED_FOR) return false
        link.droppedAt = null
        val id = INCOMING + link.central.identifier.UUIDString
        core().linkConnected(id, link.central.maximumUpdateValueLength.toInt(), incoming = true)
        return !link.dropped
    }

    // Disconnects and writes.

    private fun disconnect(linkId: String) {
        if (linkId.startsWith(INCOMING)) {
            val link = incoming[linkId] ?: return
            link.droppedAt = now()
            link.waiting = null
        } else {
            val link = outgoing.remove(linkId) ?: return
            pending.remove(linkId)
            cancel(link.peripheral)
        }
        later { core().linkDisconnected(linkId) }
    }

    /**
     * The core hands over one write per Link and waits for writeDone. It goes once CoreBluetooth has
     * room, which it says through its "ready" callbacks; a write with nowhere to go is dropped.
     */
    private fun write(linkId: String, bytes: ByteArray) {
        if (linkId.startsWith(INCOMING)) {
            val link = incoming[linkId]?.takeIf { !it.dropped } ?: return later { core().writeDone(linkId) }
            link.waiting = bytes
            sendIn(linkId)
        } else {
            val link = outgoing[linkId]?.takeIf { it.characteristic != null } ?: return later { core().writeDone(linkId) }
            link.waiting = bytes
            sendOut(linkId)
        }
    }

    private fun sendOut(id: String) {
        val link = outgoing[id] ?: return
        val characteristic = link.characteristic ?: return
        val bytes = link.waiting ?: return
        if (!link.peripheral.canSendWriteWithoutResponse) return
        link.peripheral.writeValue(bytes.toNSData(), characteristic, CBCharacteristicWriteWithoutResponse)
        link.waiting = null
        later { core().writeDone(id) }
    }

    private fun sendIn(id: String) {
        val link = incoming[id]?.takeIf { !it.dropped } ?: return
        val characteristic = characteristic ?: return
        val bytes = link.waiting ?: return
        if (!peripheralManager.updateValue(bytes.toNSData(), characteristic, listOf(link.central))) return
        link.waiting = null
        later { core().writeDone(id) }
    }

}

/** bitchat's mainnet service and its one characteristic (bitchat iOS `BLEService`). */
private val SERVICE: CBUUID = CBUUID.UUIDWithString("F47B5E2D-4A9E-4C5A-9B3F-8E1D2C3A4B5C")
private val CHARACTERISTIC: CBUUID = CBUUID.UUIDWithString("A1B2C3D4-E5F6-4A5B-8C9D-0E1F2A3B4C5D")

private const val INCOMING = "in:"
private const val MAX_OUTGOING = 6
private const val MAX_SEEN = 64
private const val RECENT_FOR = 15 * 60_000L

/** As long as the core ignores a device it dropped for a weak signal. */
private const val DROPPED_FOR = 30_000L

@OptIn(ExperimentalForeignApi::class)
private fun NSData.toByteArray(): ByteArray {
    val size = length.toInt()
    val out = ByteArray(size)
    if (size > 0) out.usePinned { memcpy(it.addressOf(0), bytes, length) }
    return out
}

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
private fun ByteArray.toNSData(): NSData =
    if (isEmpty()) NSData() else usePinned { NSData.create(bytes = it.addressOf(0), length = size.toULong()) }
