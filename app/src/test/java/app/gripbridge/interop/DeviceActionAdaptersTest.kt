package app.gripbridge.interop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceActionAdaptersTest {
    @Test
    fun matchingAdapterReceivesInputAndOriginForARegisteredDevice() {
        val trigger = Trigger(DeviceId("input"), ControlId("switch"), Gesture.ACTIVATE)
        val event = InputEvent(trigger, 127)
        val adapter = AdapterId("test-output")
        val ref = DeviceRef(adapter, "local-ref")
        val device = Device(DeviceId("output"), adapter, "Test output", DeviceCapabilities(actions = listOf(
            ActionCapability(ActionId("on"), "Turn on"),
            ActionCapability(ActionId("configured"), "Needs settings", requiresConfiguration = true),
        )))
        val directory = DeviceDirectory(mapOf(ref to device))
        val received = mutableListOf<String>()
        val request = ActionRequest(200)
        val binding = DeviceAdapters<String, String>(listOf(
            DeviceAdapter(adapter, { emptyList() }) { resolved, local, action, input, origin, execution, complete ->
                assertEquals(device, resolved)
                assertEquals(ref, local)
                assertEquals(event, input)
                assertEquals("physical", origin)
                assertEquals(ActionId("on"), action)
                assertEquals(request, execution)
                complete("confirmed")
            },
        ))
        val actions = listOf(Action(device.id, ActionId("on")), Action(device.id, ActionId("configured")))
        val result = AssignmentEngine<String> { binding.endpoint(directory, it, "physical") { request } }
            .route(event, listOf(Assignment(trigger, actions))) { _, receipt -> received += receipt }

        assertEquals(listOf(AssignmentEngine.Outcome.DISPATCHED, AssignmentEngine.Outcome.UNSUPPORTED), result.map { it.outcome })
        assertEquals(listOf("confirmed"), received)
        assertNull(binding.endpoint(directory, DeviceId("missing"), "physical") { request })
        assertNull(DeviceAdapters<String, String>(emptyList()).endpoint(directory, device.id, "physical") { request })
    }

    @Test
    fun aConfigurationIsUsableOnlyForItsMatchingDeviceAction() {
        val adapter = AdapterId("fixture-camera")
        val preset = ActionCapability(ActionId("camera.preset"), "Preset", requiresConfiguration = true)
        val otherAction = ActionCapability(ActionId("camera.other_preset"), "Other preset", requiresConfiguration = true)
        val first = Device(DeviceId("camera-one"), adapter, "First camera", DeviceCapabilities(actions = listOf(preset, otherAction)))
        val second = first.copy(id = DeviceId("camera-two"), label = "Second camera")
        val directory = DeviceDirectory(mapOf(DeviceRef(adapter, "one") to first, DeviceRef(adapter, "two") to second))
        val sent = mutableListOf<Action>()
        val adapters = DeviceAdapters<Action?, Unit>(listOf(
            DeviceAdapter(adapter, { emptyList() }, hasConfiguration = { device, action, configured ->
                configured == Action(device.id, action)
            }) { device, _, action, _, _, _, complete ->
                sent += Action(device.id, action)
                complete(Unit)
            },
        ))
        val config = Action(first.id, preset.id)
        val otherDevice = Action(second.id, preset.id)
        val otherPreset = Action(first.id, otherAction.id)
        val trigger = Trigger(DeviceId("source"), ControlId("press"), Gesture.ACTIVATE)
        val input = InputEvent(trigger, 40)
        val requested = listOf(config, otherDevice, otherPreset)
        fun route(arguments: Action?) = AssignmentEngine<Unit> {
            adapters.endpoint(directory, it, arguments) { ActionRequest(100) }
        }.route(input, listOf(Assignment(trigger, requested))) { _, _ -> }
        assertTrue(DeviceAssignments.endpoints(directory.devices).isEmpty())
        assertTrue(route(null).all { it.outcome == AssignmentEngine.Outcome.UNSUPPORTED })
        assertEquals(listOf(AssignmentEngine.Outcome.DISPATCHED, AssignmentEngine.Outcome.UNSUPPORTED,
            AssignmentEngine.Outcome.UNSUPPORTED), route(config).map { it.outcome })
        assertEquals(listOf(config), sent)
    }

    @Test
    fun actionReadinessUsesTheOwningAdapterAndItsConnection() {
        val adapter = AdapterId("fixture-light")
        val ref = DeviceRef(adapter, "local-light")
        val turnOn = ActionId("light.on")
        val light = Device(DeviceId("light"), adapter, "Light", DeviceCapabilities(
            actions = listOf(ActionCapability(turnOn, "Turn on")),
        ))
        val link = RoutineConnectionId("fixture-light-link")
        var unavailable: String? = null
        val adapters = DeviceAdapters<Unit, Unit>(listOf(
            DeviceAdapter(adapter, { emptyList() }, readiness = { resolved, local, id, receivedAt ->
                assertEquals(light, resolved)
                assertEquals(ref, local)
                assertEquals(turnOn, id)
                assertEquals(42L, receivedAt)
                ActionReadiness(link) { unavailable }
            }),
        ))
        val action = Action(light.id, turnOn)
        val check = checkNotNull(adapters.readiness(DeviceDirectory(mapOf(ref to light)), action, 42))
        assertEquals(link, check.connection)
        assertNull(check.unavailable())
        unavailable = "Connection changed."
        assertEquals(unavailable, check.unavailable())
        val forgotten = DeviceDirectory(emptyMap())
        assertNull(adapters.readiness(forgotten, action, 42))
        assertNull(adapters.readiness(forgotten, Action(DeviceId("camera"), ActionId("camera.capture_photo")), 42))
    }

    @Test
    fun newAdapterRegistersBothRolesAndUsesTheSameCapabilityAndAssignmentModel() {
        val adapter = AdapterId("fixture-desk-control")
        val ref = DeviceRef(adapter, "local-device-key")
        val discovered = DiscoveredDevice(ref, "Desk control", Transport.USB, DeviceRole.entries.toSet())
        val control = Control(ControlId("dial"), "Dial", setOf(Gesture.LONG_PRESS))
        val capability = ActionCapability(ActionId("lamp.on"), "Turn lamp on")
        val registration = DeviceRegistration(ref, discovered.label, DeviceCapabilities(listOf(control), listOf(capability)))
        val missingOwner = registration.copy(ref = DeviceRef(AdapterId("other"), "local-device-key"))
        val receipts = mutableListOf<String>()
        var enrolled = false
        var calls = 0
        val bindings = DeviceAdapters<Unit, String>(listOf(
            DeviceAdapter(adapter, { if (enrolled) listOf(registration, missingOwner) else emptyList() },
                outputControls = { device, _ -> OutputControls(device.id, 100, device.capabilities.actions) },
            ) { _, local, _, _, _, _, complete ->
                assertEquals(ref, local)
                calls++
                complete("lamp on confirmed")
            },
        ))
        val store = object : DeviceIdentityStore {
            private var values = emptyMap<String, DeviceId>()
            override fun read() = values
            override fun write(identities: Map<String, DeviceId>): Boolean {
                values = identities.toMap()
                return true
            }
        }
        val registry = DeviceRegistry(store)
        assertTrue(registry.reconcile(bindings.registrations()).devices.isEmpty())
        for (role in DeviceRole.entries) {
            assertEquals(listOf(discovered), DeviceDiscoverySession(role) { listOf(discovered) }.snapshot().devices)
        }
        enrolled = true
        val directory = registry.reconcile(bindings.registrations())
        val device = directory.devices.single()
        for (role in DeviceRole.entries) assertEquals(listOf(device), directory.listed(role))
        val (_, trigger) = DeviceAssignments.triggers(device).single()
        assertEquals(Trigger(device.id, control.id, Gesture.LONG_PRESS), trigger)
        val visibleActions = DeviceAssignments.endpoints(directory.devices).getValue(device)
        assertEquals(OutputControls(device.id, 100, visibleActions), bindings.outputControls(directory, device.id))
        val action = Action(device.id, visibleActions.single().id)
        val assignments = listOf(Assignment(trigger, listOf(action)))
        val router = AssignmentEngine<String> { binding ->
            bindings.endpoint(directory, binding, Unit) { ActionRequest(200) }
        }
        val event = InputEvent(trigger, 125)
        val test = ControlTest<String>()
        val inputs = DeviceInputRouter(test, directory::find, { activated ->
            assignments.singleOrNull { it.trigger == activated }?.actions.orEmpty()
        }) { source, observed, gesture ->
            InputObservation("${source.label} · ${observed.label} · ${gesture.label}", observed.label)
        }
        fun dispatch(input: InputEvent, actions: List<Action>) {
            router.route(input, listOf(Assignment(input.trigger, actions))) { _, receipt -> receipts += receipt }
        }
        test.start(device.id)
        assertEquals(DeviceInputRouter.Outcome.SELECTED, inputs.route(event, dispatch = ::dispatch))
        assertEquals(trigger, test.selection?.trigger)
        assertEquals(0, calls)
        test.stop(clearResults = false)
        inputs.cutOver(event.receivedAtNanos)
        assertEquals(DeviceInputRouter.Outcome.STALE, inputs.route(event, dispatch = ::dispatch))
        val newPress = event.copy(receivedAtNanos = 140)
        assertEquals(DeviceInputRouter.Outcome.ROUTED, inputs.route(newPress, dispatch = ::dispatch))
        assertEquals(DeviceInputRouter.Outcome.REPLAY, inputs.route(newPress, dispatch = ::dispatch))
        assertEquals(listOf("lamp on confirmed"), receipts)
        assertEquals(1, calls)
        assertEquals(device.id, DeviceRegistry(store).reconcile(bindings.registrations())[ref]?.id)
        val disabled = registry.reconcile(listOf(registration.copy(enabled = false)))
        assertNull(bindings.outputControls(disabled, device.id))
    }
}
