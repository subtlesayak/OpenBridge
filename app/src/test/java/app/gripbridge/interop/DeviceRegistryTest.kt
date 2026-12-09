package app.gripbridge.interop

import app.gripbridge.core.CameraBookmark
import app.gripbridge.mic.DjiMicUsbProtocol
import app.gripbridge.remote.ObsAddress
import org.junit.Assert.*
import org.junit.Test

class DeviceRegistryTest {
    private class Store : DeviceIdentityStore {
        var saved = emptyMap<String, DeviceId>()
        var writes = 0
        var accept = true

        override fun read() = saved
        override fun write(identities: Map<String, DeviceId>): Boolean {
            writes++
            if (accept) saved = identities.toMap()
            return accept
        }
    }

    @Test
    fun freshInstallRegistersNothingAndBookmarksBecomeSeparateOpaqueDevices() {
        val store = Store()
        val registry = DeviceRegistry(store)
        val empty = listOfNotNull(LegacyDeviceRegistrations.grip(null), LegacyDeviceRegistrations.watch(null)) +
            LegacyDeviceRegistrations.cameras(emptyList())
        assertTrue(registry.reconcile(empty).devices.isEmpty())
        assertEquals(0, store.writes)

        val address = "02:00:00:00:00:01"
        val other = "02:00:00:00:00:02"
        val cameras = listOf(CameraBookmark(address, "Action 6"), CameraBookmark(other, "Action 6"))
        val snapshot = listOfNotNull(LegacyDeviceRegistrations.grip(address), LegacyDeviceRegistrations.watch(other)) +
            LegacyDeviceRegistrations.cameras(cameras)
        val devices = registry.reconcile(snapshot)
        assertEquals(4, devices.devices.map(Device::id).distinct().size)
        val grip = devices[LegacyDeviceRegistrations.gripRef(address)]!!
        assertTrue(grip.capabilities.controls.any { it.id == ControlId("MOVIE") })
        assertTrue(grip.capabilities.actions.isEmpty())
        assertEquals(InputDelivery.BRIDGE_RUNNING, grip.capabilities.inputDelivery)
        assertEquals(InputDelivery.BRIDGE_RUNNING,
            devices[LegacyDeviceRegistrations.watchRef(other)]?.capabilities?.inputDelivery)
        val camera = devices[LegacyDeviceRegistrations.djiRef(address)]!!
        assertTrue(camera.capabilities.actions.any { it.id == ActionId("camera.toggle_recording") })
        assertTrue(camera.capabilities.controls.isEmpty())
        assertTrue(store.saved.keys.all { it.matches(Regex("[0-9a-f]{64}")) })
        assertTrue(store.saved.values.none { address in it.value || other in it.value })

        val restarted = DeviceRegistry(store)
        val renamed = listOf(cameras[1], cameras[0].copy(name = "Tripod camera"))
        val savedInputs = listOfNotNull(
            LegacyDeviceRegistrations.grip(address.lowercase()), LegacyDeviceRegistrations.watch(other),
        )
        val restored = restarted.reconcile(savedInputs + LegacyDeviceRegistrations.cameras(renamed))
        assertEquals(camera.id, restored[LegacyDeviceRegistrations.djiRef(address)]?.id)
        assertEquals("Tripod camera", restored[LegacyDeviceRegistrations.djiRef(address)]?.label)
        assertEquals(grip.id, restored[LegacyDeviceRegistrations.gripRef(address)]?.id)
        assertEquals(1, store.writes)
    }

    @Test
    fun failedWriteRetriesAndRemovingADeviceKeepsItsIdentityForExplicitReaddition() {
        val store = Store().apply { accept = false }
        val registry = DeviceRegistry(store)
        val ref = DeviceRef(AdapterId("test"), "key")
        val candidate = DeviceRegistration(ref, "Test", DeviceCapabilities())
        val first = registry.reconcile(listOf(candidate))[ref]!!.id
        assertTrue(store.saved.isEmpty())
        store.accept = true
        assertEquals(first, registry.reconcile(listOf(candidate))[ref]?.id)
        assertEquals(listOf(first), store.saved.values.toList())

        assertNull(registry.reconcile(emptyList())[ref])
        assertEquals(listOf(first), store.saved.values.toList())
        val restarted = DeviceRegistry(store)
        assertTrue(restarted.reconcile(emptyList()).devices.isEmpty())
        assertEquals(first, restarted.reconcile(listOf(candidate))[ref]?.id)
    }

    @Test
    fun disabledWatchRemainsListedWithTheSameControlIdentities() {
        val address = "02:00:00:00:00:03"
        val registry = DeviceRegistry(Store())
        val saved = registry.reconcile(listOfNotNull(LegacyDeviceRegistrations.watch(address)))
            .listed(DeviceRole.INPUT).single()
        val paused = registry.reconcile(listOfNotNull(LegacyDeviceRegistrations.watch(address, enabled = false)))
            .listed(DeviceRole.INPUT).single()
        assertFalse(paused.enabled)
        assertEquals(saved.id, paused.id)
        assertEquals(DeviceAssignments.triggers(saved), DeviceAssignments.triggers(paused))
    }

    @Test
    fun deviceListShowsBothRolesForThePhoneAndKeepsRoutinesInTheActionPicker() {
        val phone = AndroidPhoneDevice.registration(hasFlashlight = true)
        val routines = RoutineAssignmentRouting.registration(listOf("test" to "Test routine"))
        val remote = DeviceRegistration(
            DeviceRef(AdapterId("test"), "remote"), "Controller",
            DeviceCapabilities(controls = listOf(Control(ControlId("button"), "Button", setOf(Gesture.ACTIVATE)))),
        )
        val speaker = DeviceRegistration(
            DeviceRef(AdapterId("test"), "speaker"), "Speaker",
            DeviceCapabilities(actions = listOf(ActionCapability(ActionId("play"), "Play"))),
        )
        val directory = DeviceRegistry(Store()).reconcile(listOf(speaker, routines, phone, remote))
        assertEquals(listOf("Controller", "Phone controls"), directory.listed(DeviceRole.INPUT).map(Device::label))
        assertEquals(listOf("Phone controls", "Speaker"), directory.listed(DeviceRole.OUTPUT).map(Device::label))
        assertEquals(InputDelivery.PHONE_BUTTONS, directory[phone.ref]?.capabilities?.inputDelivery)
        assertTrue(directory[routines.ref] in DeviceAssignments.endpoints(directory.devices))
    }

    @Test
    fun configuredCompanionKeepsItsSavedTriggerWhenTurnedOffAndBackOn() {
        val ref = GadgetbridgeRegistration.ref
        val store = Store()
        val registry = DeviceRegistry(store)
        assertNull(GadgetbridgeRegistration.saved(enabled = false, configured = false))

        val enabled = checkNotNull(GadgetbridgeRegistration.saved(enabled = true, configured = true))
        val device = checkNotNull(registry.reconcile(listOf(enabled))[ref])
        val control = device.capabilities.controls.single()
        val trigger = Trigger(device.id, control.id, Gesture.LONG_PRESS)

        val disabled = checkNotNull(GadgetbridgeRegistration.saved(enabled = false, configured = true))
        val paused = registry.reconcile(listOf(disabled)).listed(DeviceRole.INPUT).single()
        assertFalse(paused.enabled)
        assertTrue(trigger in DeviceAssignments.triggers(paused).map { it.second })

        val restarted = DeviceRegistry(store).reconcile(listOf(enabled)).listed(DeviceRole.INPUT).single()
        assertTrue(restarted.enabled)
        assertEquals(InputDelivery.COMPANION_FORWARDING, restarted.capabilities.inputDelivery)
        assertTrue(trigger in DeviceAssignments.triggers(restarted).map { it.second })
        assertEquals(1, store.writes)
    }

    @Test
    fun computerBookmarksSurviveTargetChangesAndRemovingProfileSelections() {
        val laptop = "02:00:00:00:00:ab"
        val desktop = "02:00:00:00:00:cd"
        val laptopRef = checkNotNull(MediaAssignmentRouting.computerRef(laptop))
        val desktopRef = checkNotNull(MediaAssignmentRouting.computerRef(desktop))
        val bookmarks = mutableMapOf<String, String?>()
        val identities = Store()
        val registry = DeviceRegistry(identities)
        val saveChanges: (Map<String, String?>) -> Boolean = {
            bookmarks.putAll(it)
            true
        }
        val computers = SavedComputers(bookmarks::toMap, saveChanges)
        val first = checkNotNull(registry.reconcile(computers.reconcile(mapOf(laptop to "Laptop")))[laptopRef])
        val assigned = Action(first.id, ActionId("media.play_pause"))

        val switched = registry.reconcile(computers.reconcile(mapOf(desktop to "Desktop")))
        assertEquals(first, switched.find(assigned.device))
        assertNotNull(switched[desktopRef])
        assertEquals(setOf(laptopRef.localId, desktopRef.localId), bookmarks.keys)

        val restarted = DeviceRegistry(identities)
        val restored = SavedComputers(bookmarks::toMap, saveChanges)
        val directory = restarted.reconcile(restored.reconcile(emptyMap()))
        assertEquals(listOf("Desktop", "Laptop"), directory.listed(DeviceRole.OUTPUT).map(Device::label))
        assertEquals(assigned.device, directory[laptopRef]?.id)
        assertEquals(2, identities.writes)
    }

    @Test
    fun forgottenComputerStaysOutOfProfileMigrationUntilExplicitlyAdded() {
        val laptop = "02:00:00:00:00:ab"
        val ref = checkNotNull(MediaAssignmentRouting.computerRef(laptop))
        val selections = mapOf(laptop to "Profile laptop")
        val bookmarks = mutableMapOf<String, String?>()
        val identities = Store()
        val registry = DeviceRegistry(identities)
        fun store() = SavedComputers(bookmarks::toMap) { changes ->
            bookmarks.putAll(changes)
            true
        }
        val computers = store()
        val id = checkNotNull(registry.reconcile(computers.reconcile(selections))[ref]).id

        assertTrue(computers.forget(ref))
        val restarted = store()
        assertTrue(restarted.isForgotten(ref))
        val restartedRegistry = DeviceRegistry(identities)
        assertNull(restartedRegistry.reconcile(restarted.reconcile(selections)).find(id))

        assertTrue(restarted.remember(laptop, "New Bluetooth name"))
        assertFalse(restarted.isForgotten(ref))
        val restored = checkNotNull(restartedRegistry.reconcile(restarted.reconcile(selections))[ref])
        assertEquals(id, restored.id)
        assertEquals("New Bluetooth name", restored.label)
        assertEquals(1, identities.writes)
    }

    @Test
    fun savedObsOffersRecordingActionsAndKeepsItsIdentityAcrossRestart() {
        val store = Store()
        assertNull(SavedOutputDevices.obs(null))
        val address = checkNotNull(ObsAddress.parse("10.0.0.1", 4455))
        val registration = checkNotNull(SavedOutputDevices.obs(address))
        val first = DeviceRegistry(store).reconcile(listOf(registration))
        val device = first.listed(DeviceRole.OUTPUT).single()
        assertTrue(first.listed(DeviceRole.INPUT).isEmpty())
        assertEquals(listOf(ActionId("obs.start_recording"), ActionId("obs.stop_recording")),
            DeviceAssignments.endpoints(first.devices).getValue(device).map(ActionCapability::id))

        val restarted = DeviceRegistry(store)
        assertEquals(device.id, restarted.reconcile(listOf(registration))[registration.ref]?.id)
        val replacement = checkNotNull(SavedOutputDevices.obs(ObsAddress.parse(address.ip, 4456)))
        val reconfigured = restarted.reconcile(listOf(replacement))
        assertNull(reconfigured.find(device.id))
        assertNotEquals(device.id, reconfigured[replacement.ref]?.id)
    }

    @Test
    fun savedUsbReceiverOffersClippingControlsUnderTheSameOpaqueIdentity() {
        val receiver = DjiMicUsbProtocol.Identity("USB receiver", "1.0", "fixture-receiver-01")
        val ref = SavedOutputDevices.receiverRef(receiver)
        val expectedDevice = DeviceId("saved-receiver")
        val store = Store().apply { saved = mapOf(ref.storageKey() to expectedDevice) }
        val directory = DeviceRegistry(store).reconcile(listOf(SavedOutputDevices.microphone(ref.localId, receiver.name)))
        val device = checkNotNull(directory[ref])

        assertEquals(expectedDevice, device.id)
        assertEquals(listOf(device), directory.listed(DeviceRole.OUTPUT))
        assertEquals(listOf(ActionId("mic.clipping_on"), ActionId("mic.clipping_off")),
            DeviceAssignments.endpoints(directory.devices).getValue(device).map(ActionCapability::id))
        assertEquals(listOf(true, false), MicrophoneAction.entries.map(MicrophoneAction::clippingEnabled))
        assertNotEquals(ref, SavedOutputDevices.receiverRef(receiver.copy(serial = "fixture-receiver-02")))
    }
}
