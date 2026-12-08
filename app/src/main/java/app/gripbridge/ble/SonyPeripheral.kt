@file:Suppress("DEPRECATION")
package app.gripbridge.ble

import android.annotation.SuppressLint
import android.bluetooth.*
import android.bluetooth.le.*
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.os.SystemClock
import app.gripbridge.core.hex
import app.gripbridge.core.SonyPairingGate
import app.gripbridge.core.SonyAdvertisement
import app.gripbridge.core.SonySecurityDiagnostics
import app.gripbridge.core.SonyLinkSecurity
import app.gripbridge.core.SonyGattReceipts
import app.gripbridge.core.SonyBluetoothName
import java.util.UUID

@SuppressLint("MissingPermission")
class SonyPeripheral(
    private val context: Context,
    private val log: (String) -> Unit,
    private val state: (String, Boolean, Boolean) -> Unit,
    private val input: (ByteArray, Long) -> Unit,
    private val resetKeys: () -> Unit,
    private val candidateBonded: () -> Unit,
) {
    private val handler = Handler(Looper.getMainLooper())
    private val manager = context.getSystemService(BluetoothManager::class.java)
    private val adapter get() = manager.adapter
    private val prefs = context.getSharedPreferences("sony",Context.MODE_PRIVATE)
    private val names=SonyBluetoothName(object:SonyBluetoothName.Port {
        override fun current()=adapter?.name ?: error("Bluetooth name is unavailable; enable Bluetooth and retry")
        override fun set(name:String)=adapter?.setName(name)==true
        override fun original()=prefs.getString("original_name",null)
        override fun remember(name:String)=prefs.edit().putString("original_name",name).commit()
        override fun forget()=prefs.edit().remove("original_name").commit()
    },SystemClock::elapsedRealtime,{delay,action -> handler.postDelayed(action,delay)})
    private var server: BluetoothGattServer? = null
    private var central: BluetoothDevice? = null
    private var subscribed = false
    private var serviceReady = false
    private var enabled = false
    private var advertising = false
    private val pairingGate = SonyPairingGate()
    private val linkSecurity = SonyLinkSecurity()
    private val gattReceipts = SonyGattReceipts()
    private var activeReceipt: SonyGattReceipts.Token? = null
    private var inputReceivedFor: SonyGattReceipts.Token? = null
    val inputReceivedOnConnection: Boolean get() {
        val receipt = activeReceipt ?: return false
        return inputReceivedFor === receipt && linkSecurity.connected && gattReceipts.isCurrent(receipt)
    }
    private var connectionReceiptElapsedMs = 0L
    val pairingWindowState get() = pairingGate.windowState(SystemClock.elapsedRealtime())
    val pairingWindowRemainingSeconds get() = pairingGate.remainingSeconds(SystemClock.elapsedRealtime())
    val pairingLinkReady: Boolean get() {
        val device = central ?: return false
        val receipt = activeReceipt ?: return false
        return approvedConnection(device) && gattReceipts.isAdmitted(receipt) &&
            linkSecurity.connected && device.bondState == BluetoothDevice.BOND_BONDED &&
            !pairingGate.isOpen(SystemClock.elapsedRealtime())
    }
    val hasSavedPeer get() = prefs.contains("trusted")
    internal val savedPeerAddress get() = prefs.getString("trusted", null)
    val savedPeerBondState: Int? get() {
        val saved = savedPeerAddress ?: return null
        return try { adapter?.getRemoteDevice(saved)?.bondState }
            catch (_: SecurityException) { null } catch (_: IllegalArgumentException) { null }
    }
    val savedPeerBonded get() = savedPeerBondState == BluetoothDevice.BOND_BONDED
    var useLeBondRecovery: Boolean
        get() = prefs.getBoolean("le_bond_recovery",false)
        set(value) { prefs.edit().putBoolean("le_bond_recovery",value).apply() }
    private var generation = 0
    private var pairingRevision = 0
    private var activeCallback: AdvertiseCallback? = null
    private var advertisementFailures = 0
    private val advertiseAgain = Runnable { advertise() }
    var localName = ""; private set
    var changingPairingName = false; private set

    fun start(useSonyName: Boolean) {
        if (enabled) return
        check(adapter != null && adapter.isEnabled) { "Bluetooth is off" }
        enabled = true; generation++; gattReceipts.start(generation); advertisementFailures = 0
        val token = generation
        names.start(useSonyName,onNameReady@{ name ->
            if (!enabled || token != generation) return@onNameReady
            localName = name
            try { openServer() } catch(e: Exception) { log("Sony GATT startup failed: ${e.message}"); state("GATT startup failed; stop and retry",false,false) }
        },{ message -> if(enabled && token==generation) { log(message);state("Name change failed; stop and retry",false,false) } })
    }
    fun changePairingName(useSonyName: Boolean, ready: () -> Unit, failed: (String) -> Unit): Boolean {
        if (!enabled || !serviceReady || central != null || changingPairingName ||
            pairingGate.isOpen(SystemClock.elapsedRealtime())) return false
        stopAdvertising()
        changingPairingName = true
        val token = generation
        names.start(useSonyName, onNameReady@{ name ->
            if (!enabled || token != generation) return@onNameReady
            localName = name
            changingPairingName = false
            advertisementFailures = 0
            ready()
        }, onFailure@{ message ->
            if (!enabled || token != generation) return@onFailure
            changingPairingName = false
            advertisementFailures = 0
            advertise()
            failed(message)
        })
        return true
    }

    internal fun refreshReconnectAdvertisement() {
        check(enabled && serviceReady && central == null && savedPeerBonded) {
            "A disconnected, paired grip is required."
        }
        check(!pairingGate.isOpen(SystemClock.elapsedRealtime())) { "Finish pairing before refreshing the grip." }
        advertisementFailures = 0
        stopAdvertising()
        state("Refreshing grip connection", false, false)
        advertise()
    }

    fun allowNextRemote() {
        check(enabled) { "Start Bridge first" }
        pairingGate.open(SystemClock.elapsedRealtime())
        val token = generation
        val window = ++pairingRevision
        if (central == null && serviceReady) {
            advertisementFailures = 0
            stopAdvertising()
            advertise()
        }
        handler.postDelayed({
            if (enabled && token == generation && window == pairingRevision && central == null && !pairingGate.isOpen(SystemClock.elapsedRealtime())) {
                advertisementFailures = 0
                stopAdvertising()
                advertise()
                log("Sony pairing advertisement expired; ordinary reconnect advertisement requested")
            }
        },60000)
        log("Sony pairing window: next incoming central approved for 60s. Hold MOVIE + C1 ~3s; keep other remotes off.")
    }
    private fun openServer() {
        serviceReady = false
        server = manager.openGattServer(context, callbackFor(generation)) ?: error("Cannot open Sony GATT server")
        val service = BluetoothGattService(SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        // Android authenticates each command write through link encryption, including
        // releases without encryption broadcasts. No MITM pairing mode is requested.
        service.addCharacteristic(BluetoothGattCharacteristic(INPUT,BluetoothGattCharacteristic.PROPERTY_WRITE,BluetoothGattCharacteristic.PERMISSION_WRITE_ENCRYPTED))
        val notify = BluetoothGattCharacteristic(OUTPUT,BluetoothGattCharacteristic.PROPERTY_NOTIFY,0)
        notify.addDescriptor(BluetoothGattDescriptor(CCCD,BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE))
        service.addCharacteristic(notify)
        check(server!!.addService(service)) { "Cannot register Sony FF00 service" }
        state("Registering FF00 service",false,false)
    }
    private fun advertise() {
        if (!enabled || !serviceReady || changingPairingName || central != null || advertising || activeCallback != null) return
        handler.removeCallbacks(advertiseAgain)
        val advertiser = try { adapter?.bluetoothLeAdvertiser }
        catch (_: SecurityException) {
            state("Bluetooth permission required", false, false)
            return
        }
        if (advertiser == null) {
            advertisingFailed(AdvertiseCallback.ADVERTISE_FAILED_INTERNAL_ERROR)
            return
        }
        val token = generation
        val pairing = pairingGate.isOpen(SystemClock.elapsedRealtime())
        val cb = object : AdvertiseCallback() {
            override fun onStartSuccess(settingsInEffect: AdvertiseSettings) {
                if (!enabled || generation != token || activeCallback !== this) { advertiser.stopAdvertising(this); return }
                advertisementFailures = 0; advertising = true
                val peer = central
                if(peer == null) state("Advertising as $localName",false,false)
                else state("Sony connected",true,peer.bondState == BluetoothDevice.BOND_BONDED)
                log("Sony connectable legacy advertisement active; pairing flag=$pairing; service 1800, manufacturer 012D; FF01 WRITE / FF02 NOTIFY")
            }
            override fun onStartFailure(errorCode: Int) {
                if (generation != token || activeCallback !== this) return
                advertisingFailed(errorCode)
            }
        }
        activeCallback = cb
        val manufacturer = SonyAdvertisement.manufacturerData(pairing)
        val data = AdvertiseData.Builder().addManufacturerData(SonyAdvertisement.COMPANY_ID,manufacturer)
            .addServiceUuid(ParcelUuid(UUID.fromString("00001800-0000-1000-8000-00805f9b34fb"))).build()
        val response = AdvertiseData.Builder().setIncludeDeviceName(true).build()
        try {
            advertiser.startAdvertising(AdvertiseSettings.Builder()
                .setConnectable(true).setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY).setTimeout(0).build(),data,response,cb)
        } catch (_: IllegalStateException) {
            advertisingFailed(AdvertiseCallback.ADVERTISE_FAILED_INTERNAL_ERROR)
        } catch (_: SecurityException) {
            activeCallback = null
            state("Bluetooth permission required", false, false)
        }
    }

    private fun advertisingFailed(errorCode: Int) {
        activeCallback = null
        advertising = false
        log("Sony advertiser failed: $errorCode")
        if (central != null) return
        val delay = SonyAdvertisement.retryDelayMs(errorCode, advertisementFailures)
        if (delay == null) {
            state("Grip advertising unavailable ($errorCode)", false, false)
        } else {
            advertisementFailures++
            state("Sony advertisement unavailable · retrying", false, false)
            log("Sony advertiser retry scheduled; delay_ms=$delay")
            handler.postDelayed(advertiseAgain, delay)
        }
    }

    private fun stopAdvertising() {
        handler.removeCallbacks(advertiseAgain)
        val callback = activeCallback
        activeCallback = null; advertising = false
        callback?.let { adapter?.bluetoothLeAdvertiser?.stopAdvertising(it) }
    }
    private fun approvedConnection(device: BluetoothDevice) = enabled && device.address == prefs.getString("trusted",null) && device == central
    private fun rememberBondedCandidate(device: BluetoothDevice, receipt: SonyGattReceipts.Token) {
        val bonded = {
            try { device.bondState == BluetoothDevice.BOND_BONDED }
            catch (_: SecurityException) { false }
        }
        if (pairingGate.confirmCandidate(receipt, bonded) { address ->
            prefs.edit().putString("trusted", address).apply()
        }) {
            log("Android confirmed the Sony bond; saved the new approved remote")
            candidateBonded()
        }
    }

    private fun trusted(device: BluetoothDevice, bondAtReceipt: Int, receiptElapsedMs: Long, receipt: SonyGattReceipts.Token?, encryptedAttWrite: Boolean): Boolean =
        enabled && receipt != null && receipt === activeReceipt && gattReceipts.isCurrent(receipt) && linkSecurity.acceptWrite(device.address == prefs.getString("trusted",null),device == central,
            bondAtReceipt,SystemClock.elapsedRealtime(),receiptElapsedMs,encryptedAttWrite)
    private fun currentSubscription(device: BluetoothDevice, receipt: SonyGattReceipts.Token?,
        descriptor: BluetoothGattDescriptor): Boolean =
        device == central && receipt != null && receipt === activeReceipt && gattReceipts.isAdmitted(receipt) &&
            descriptor === server?.getService(SERVICE)?.getCharacteristic(OUTPUT)?.getDescriptor(CCCD)

    private fun respond(device: BluetoothDevice, request: Int, status: Int, offset: Int = 0, value: ByteArray? = null) {
        server?.sendResponse(device,request,status,offset,value)
    }
    private fun callbackFor(serverGeneration: Int) = object : BluetoothGattServerCallback() {
        override fun onServiceAdded(status: Int, service: BluetoothGattService) { handler.post {
            if (!enabled || generation != serverGeneration || server?.getService(SERVICE) !== service) return@post
            if (status == BluetoothGatt.GATT_SUCCESS) { serviceReady = true; advertise() }
            else { state("GATT service registration failed",false,false); log("Sony addService failed: $status") }
        } }
        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            val receiptElapsedMs = SystemClock.elapsedRealtime()
            val receipt = when {
                newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS ->
                    gattReceipts.connected(serverGeneration,device.address,receiptElapsedMs)
                newState == BluetoothProfile.STATE_DISCONNECTED ->
                    gattReceipts.disconnected(serverGeneration,device.address,receiptElapsedMs)
                else -> null
            }
            handler.post {
                if (!enabled || generation != serverGeneration || receipt == null) return@post
                if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                    if (!gattReceipts.isCurrent(receipt)) return@post
                    if (central != null && central != device) {
                        gattReceipts.reject(receipt); server?.cancelConnection(device); return@post
                    }
                    if (central == device && activeReceipt === receipt && linkSecurity.connected) return@post
                    val known = device.address == prefs.getString("trusted",null)
                    val bondAtConnection = device.bondState
                    val admission = gattReceipts.admit(receipt,SystemClock.elapsedRealtime()) ?: return@post
                    if (admission.overflowed) {
                        gattReceipts.reject(receipt); server?.cancelConnection(device)
                        log("Sony connection rejected: pre-admission security metadata overflow"); return@post
                    }
                    val observed = SonyLinkSecurity()
                    observed.connect(receipt.connectedAtMs,0,bondAtConnection)
                    admission.events.forEach { applySecurityEvent(observed,it) }
                    val decision = pairingGate.accept(known,SystemClock.elapsedRealtime(),useLeBondRecovery,
                        Build.VERSION.SDK_INT >= 33,bondAtConnection == BluetoothDevice.BOND_NONE,observed.sessionEncrypted,receipt)
                    if (!decision.admitted) {
                        gattReceipts.reject(receipt)
                        log("Incoming central rejected: approval or active bond missing; use Pair Sony first")
                        server?.cancelConnection(device); return@post
                    }
                    pairingRevision++
                    central = device; subscribed = false; resetKeys(); activeReceipt = receipt
                    connectionReceiptElapsedMs = receipt.connectedAtMs
                    linkSecurity.connect(receipt.connectedAtMs,decision.pairingCandidateUntil,bondAtConnection)
                    admission.events.forEach { applySecurityEvent(linkSecurity,it) }
                    rememberBondedCandidate(device, receipt)
                    if (admission.events.isNotEmpty()) log("Sony current GATT receipt admitted with ${admission.events.size} pending security observations")
                    if (admission.expired) log("Sony pending security metadata expired before GATT admission; no encryption carried forward")
                    log("Sony advertiser registration retained during connection/bonding")
                    state("Sony connected",true,device.bondState == BluetoothDevice.BOND_BONDED)
                    log("Approved Sony central connected; bond state=${device.bondState}; receipt_elapsed_ms=$receiptElapsedMs")
                    if (decision.requestTypedBond && Build.VERSION.SDK_INT >= 33) {
                        try {
                            val lePeer = adapter.getRemoteLeDevice(device.address,BluetoothDevice.ADDRESS_TYPE_RANDOM)
                            log("Explicit Sony LE-random bond requested; Android started=${lePeer.createBond()}. Confirm its Pair prompt if shown")
                        } catch(e: Exception) {
                            log("Sony bond recovery request failed (${e.javaClass.simpleName}); use Android pairing confirmation or retry explicitly")
                        }
                    }
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    if (central == device && activeReceipt === receipt) {
                        if (receiptElapsedMs < connectionReceiptElapsedMs) return@post
                        finishDisconnect(device, receipt, "GATT status $status", receiptElapsedMs)
                    } else if (central == null) {
                        resumeAdvertisingAfterDisconnect("GATT connection ended before admission")
                    }
                }
            }
        }
        override fun onConnectionUpdated(device: BluetoothDevice, interval: Int, latency: Int, supervisionTimeout: Int, status: Int) {
            if (!GattConnectionDiagnostics.available() || status != BluetoothGatt.GATT_SUCCESS) return
            val receivedAt = SystemClock.elapsedRealtime()
            val receipt = gattReceipts.current(serverGeneration, device.address, receivedAt) ?: return
            val parameters = GattConnectionDiagnostics.parameters(interval, latency, supervisionTimeout) ?: return
            handler.post {
                if (enabled && generation == serverGeneration && central == device && activeReceipt === receipt &&
                    gattReceipts.isAdmitted(receipt)) {
                    log("Sony GATT parameters $parameters receipt_elapsed_ms=$receivedAt")
                }
            }
        }
        override fun onCharacteristicWriteRequest(device: BluetoothDevice, requestId: Int, characteristic: BluetoothGattCharacteristic, preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray) {
            val receivedAtNanos = SystemClock.elapsedRealtimeNanos()
            val receiptElapsedMs = receivedAtNanos / 1_000_000
            val receipt = gattReceipts.current(serverGeneration,device.address,receiptElapsedMs)
            val bondAtReceipt = device.bondState
            val approvedAtReceipt = device.address == prefs.getString("trusted", null)
            // Match the registered attribute instance and its encryption permission;
            // another characteristic's callback must never become security evidence.
            val encryptedAttWrite=characteristic.uuid==INPUT && characteristic.permissions and BluetoothGattCharacteristic.PERMISSION_WRITE_ENCRYPTED!=0
            val bytes = value.copyOf()
            handler.post {
                if (!enabled || generation != serverGeneration) return@post
                if (!approvedAtReceipt || !trusted(device,bondAtReceipt,receiptElapsedMs,receipt,
                        encryptedAttWrite && characteristic===server?.getService(SERVICE)?.getCharacteristic(INPUT))) {
                    if (responseNeeded) respond(device,requestId,BluetoothGatt.GATT_WRITE_NOT_PERMITTED)
                    log("Sony FF01 untrusted write dropped (GATT=${BluetoothGatt.GATT_WRITE_NOT_PERMITTED}); receipt_elapsed_ms=$receiptElapsedMs")
                    return@post // Discard now: never decode, mutate held keys, buffer or replay this write.
                }
                val status = when {
                    characteristic.uuid != INPUT -> BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED
                    preparedWrite -> BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED
                    offset != 0 -> BluetoothGatt.GATT_INVALID_OFFSET
                    bytes.size !in 2..3 -> BluetoothGatt.GATT_INVALID_ATTRIBUTE_LENGTH
                    else -> BluetoothGatt.GATT_SUCCESS
                }
                if (responseNeeded) respond(device,requestId,status)
                log("Sony FF01 RX ${bytes.hex()} (GATT=$status); receipt_elapsed_ms=$receiptElapsedMs")
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    inputReceivedFor = receipt
                    input(bytes,receivedAtNanos)
                }
            }
        }
        override fun onExecuteWrite(device: BluetoothDevice, requestId: Int, execute: Boolean) { handler.post {
            if (!enabled || generation != serverGeneration) return@post
            respond(device,requestId,BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED)
        } }
        override fun onDescriptorReadRequest(device: BluetoothDevice, requestId: Int, offset: Int, descriptor: BluetoothGattDescriptor) {
            val receipt = gattReceipts.current(serverGeneration,device.address,SystemClock.elapsedRealtime())
            handler.post {
                if (!enabled || generation != serverGeneration) return@post
                val bytes = if (subscribed) byteArrayOf(1,0) else byteArrayOf(0,0)
                when {
                    !currentSubscription(device,receipt,descriptor) -> respond(device,requestId,BluetoothGatt.GATT_READ_NOT_PERMITTED)
                    offset !in 0..2 -> respond(device,requestId,BluetoothGatt.GATT_INVALID_OFFSET)
                    else -> respond(device,requestId,BluetoothGatt.GATT_SUCCESS,offset,bytes.copyOfRange(offset,2))
                }
            }
        }
        override fun onDescriptorWriteRequest(device: BluetoothDevice, requestId: Int, descriptor: BluetoothGattDescriptor, preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray) {
            val receipt = gattReceipts.current(serverGeneration,device.address,SystemClock.elapsedRealtime())
            val bytes = value.copyOf()
            handler.post {
                if (!enabled || generation != serverGeneration) return@post
                val status = when {
                    !currentSubscription(device,receipt,descriptor) -> BluetoothGatt.GATT_WRITE_NOT_PERMITTED
                    offset != 0 -> BluetoothGatt.GATT_INVALID_OFFSET
                    preparedWrite -> BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED
                    !bytes.contentEquals(byteArrayOf(0,0)) && !bytes.contentEquals(byteArrayOf(1,0)) -> BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED
                    else -> BluetoothGatt.GATT_SUCCESS
                }
                if (status == BluetoothGatt.GATT_SUCCESS) { subscribed = bytes[0] == 1.toByte(); log("Sony FF02 CCCD notifications=$subscribed (no unverified status bytes sent)") }
                if (responseNeeded) respond(device,requestId,status)
            }
        }
    }
    fun onBondChanged(device: BluetoothDevice, observation: SonySecurityDiagnostics.BondObservation) {
        if (!enabled) return
        val receipt = gattReceipts.bond(generation,device.address,observation) ?: return
        if (receipt !== activeReceipt || device != central) return
        val line = SonySecurityDiagnostics.bondLine(observation,true,true) ?: return
        log(line)
        observeLinkSecurity { linkSecurity.observeBond(observation) }
        if (observation.reportsBonded) rememberBondedCandidate(device, receipt)
        state("Sony connected",true,observation.reportsBonded)
    }
    fun onEncryptionChanged(device: BluetoothDevice, observation: SonySecurityDiagnostics.EncryptionObservation) {
        if (!enabled) return
        val receipt = gattReceipts.encryption(generation,device.address,observation) ?: return
        if (receipt !== activeReceipt || device != central) return
        val line = SonySecurityDiagnostics.encryptionLine(observation,true,true) ?: return
        log(line)
        observeLinkSecurity { linkSecurity.observeEncryption(observation) }
    }
    private fun applySecurityEvent(target: SonyLinkSecurity, event: SonyGattReceipts.SecurityEvent) {
        when (event) {
            is SonyGattReceipts.SecurityEvent.Encryption -> target.observeEncryption(event.observation)
            is SonyGattReceipts.SecurityEvent.Bond -> target.observeBond(event.observation)
            is SonyGattReceipts.SecurityEvent.LeKeyMissing -> target.observeLeKeyMissing(event.receiptElapsedMs)
        }
    }
    private fun observeLinkSecurity(observe: () -> Unit) {
        val wasEncrypted = linkSecurity.sessionEncrypted
        val bondWasLost = linkSecurity.bondLostDuringSession
        observe()
        if ((wasEncrypted && !linkSecurity.sessionEncrypted) ||
            (!bondWasLost && linkSecurity.bondLostDuringSession && !linkSecurity.sessionEncrypted)) {
            inputReceivedFor = null
            resetKeys()
        }
    }
    fun onPairingRequest(device: BluetoothDevice, observation: SonySecurityDiagnostics.PairingObservation) {
        SonySecurityDiagnostics.pairingLine(observation,
            enabled && (device == central || device.address == prefs.getString("trusted", null)))?.let(log)
    }
    fun onKeyMissing(device: BluetoothDevice, receiptElapsedMs: Long, reason: Any?) {
        if (!enabled || device.address != prefs.getString("trusted", null)) return
        SonySecurityDiagnostics.keyMissingLine(receiptElapsedMs, reason, approvedPeer = true)?.let(log)
        if (!SonySecurityDiagnostics.isLeKeyMissing(reason)) return
        val receipt = gattReceipts.leKeyMissing(generation, device.address, receiptElapsedMs) ?: return
        if (receipt === activeReceipt && device == central) {
            observeLinkSecurity { linkSecurity.observeLeKeyMissing(receiptElapsedMs) }
        }
    }
    fun onAclDisconnected(device: BluetoothDevice, receiptElapsedMs: Long) {
        if (!enabled) return
        val receipt = gattReceipts.disconnected(generation,device.address,receiptElapsedMs,true) ?: return
        if (receipt === activeReceipt && device == central) {
            rememberBondedCandidate(device, receipt)
            if (!linkSecurity.disconnectIfCurrent(receiptElapsedMs)) return
            resetKeys()
            log("Sony LE ACL disconnected; link trust cleared; receipt_elapsed_ms=$receiptElapsedMs")
        }
        // Give the regular GATT disconnect callback time to finish cleanup.
        handler.postDelayed({
            if (gattReceipts.retireDisconnected(receipt)) {
                if (activeReceipt === receipt) {
                    finishDisconnect(device, receipt, "LE ACL disconnected; GATT callback absent", receiptElapsedMs)
                } else if (central == null) {
                    resumeAdvertisingAfterDisconnect("LE connection ended before admission; GATT callback absent")
                }
            }
        }, DISCONNECT_CALLBACK_GRACE_MS)
    }

    private fun finishDisconnect(device: BluetoothDevice, receipt: SonyGattReceipts.Token, reason: String, receiptElapsedMs: Long) {
        // Some grips disconnect as soon as Android finishes bonding.
        rememberBondedCandidate(device, receipt)
        pairingGate.discardCandidate(receipt)
        linkSecurity.disconnectIfCurrent(receiptElapsedMs)
        central = null
        activeReceipt = null
        inputReceivedFor = null
        connectionReceiptElapsedMs = 0L
        subscribed = false
        resetKeys()
        log("Sony disconnected ($reason); receipt_elapsed_ms=$receiptElapsedMs")
        state("Sony disconnected", false, false)
        resumeAdvertisingAfterDisconnect("Sony link disconnected")
    }

    private fun resumeAdvertisingAfterDisconnect(reason: String) {
        if (!gattReceipts.canResumeAdvertising(generation)) return
        log("$reason; refreshing Sony advertising")
        try {
            advertisementFailures = 0
            stopAdvertising()
            advertise()
        } catch (_: SecurityException) {
            state("Bluetooth permission required", false, false)
            log("Sony reconnect advertising unavailable after Bluetooth permission change")
        }
    }

    fun restoreName(): Boolean {
        if(enabled) { log("Stop the bridge before restoring its Bluetooth name");return false }
        if(!prefs.contains("original_name")) return true
        if (adapter?.isEnabled != true) { log("Bluetooth off: name restoration pending; enable Bluetooth and tap Restore name"); return false }
        var accepted=true
        names.restore({log("Original Bluetooth name restored")},{message -> accepted=false;log(message)})
        return accepted
    }
    fun hasNameJournal() = prefs.contains("original_name")
    fun stop() {
        changingPairingName = false
        enabled = false; serviceReady = false; generation++; gattReceipts.stop(); pairingRevision++; pairingGate.close()
        try { stopAdvertising() } catch (_: SecurityException) { log("Permission lost; advertiser cleanup delegated to Android") }
        try { central?.let { server?.cancelConnection(it) } } catch (_: SecurityException) { log("Permission lost; central disconnect delegated to Android") }
        try { server?.close() }
        finally { server = null; central = null; activeReceipt = null; inputReceivedFor = null; connectionReceiptElapsedMs = 0L; subscribed = false; linkSecurity.disconnect(); resetKeys(); state("Stopped",false,false) }
        restoreName()
    }
    companion object {
        private const val DISCONNECT_CALLBACK_GRACE_MS = 1000L
        val SERVICE: UUID = UUID.fromString("8000ff00-ff00-ffff-ffff-ffffffffffff")
        val INPUT: UUID = UUID.fromString("8000ff01-ff00-ffff-ffff-ffffffffffff")
        val OUTPUT: UUID = UUID.fromString("8000ff02-ff00-ffff-ffff-ffffffffffff")
        val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    }
}
