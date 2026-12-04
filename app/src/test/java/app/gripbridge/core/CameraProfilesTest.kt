package app.gripbridge.core

import org.junit.Assert.*
import org.junit.Test

class CameraProfilesTest {
    @Test fun rSdkModelsCanAuthorizeAndSubscribeWithoutStartingCapture() {
        for (model in listOf(0xFF33L, 0xFF330000L, 0xFF44L, 0xFF55L, 0xFF66L)) {
            val rig = Rig(model)
            assertEquals(DjiSession.Auth.AUTHORIZED, rig.session.auth)
            assertEquals(CameraProfiles.find(model), rig.session.profile)
            assertEquals(listOf(0x19, 0x19, 5), rig.sent.map { it.id })
            assertEquals(Recording.UNKNOWN, rig.session.recording)
        }
    }

    @Test fun unknownModelCannotCompleteAuthorization() {
        val rig = Rig(0x1234)
        assertEquals(DjiSession.Auth.FAILED, rig.session.auth)
        assertEquals(1, rig.sent.size)
        assertNull(rig.session.profile)
    }

    @Test fun wifiGalleryIsAvailableOnlyForAction6() {
        assertEquals(listOf(0xFF55), CameraProfiles.all.filter { it.supportsWifiGallery }.map { it.id })
    }

    @Test fun action4UsesItsWireIdAndAcceptsTheMatchingModeAckAlias() {
        val wireId = 0xFF330000L
        val rig = Rig(wireId)
        rig.status(1)
        val results = mutableListOf<TargetDelivery>()
        rig.session.selectPhotoMode { results.add(it) }
        val command = rig.sent.last()
        assertEquals(4, command.id)
        assertArrayEquals(hexBytes("00 00 33 FF 05 00 00 00 00"), command.payload)
        rig.ack(command.sequence + 1, 3)
        rig.status(5)
        assertTrue(rig.session.busy)
        assertTrue(results.isEmpty())
        rig.ack(command.sequence, 3)
        assertFalse(rig.session.busy)
        assertEquals(listOf(TargetDelivery.State.ACKNOWLEDGED), results.map { it.state })
    }

    @Test fun osmo360UsesPanoramicModesForRecordAndPhoto() {
        val rig = Rig(0xFF66)
        rig.status(1)
        rig.session.record(true)
        assertEquals(3, rig.sent.size)
        rig.session.selectVideoMode()
        val mode = rig.sent.last()
        assertEquals(0x38, mode.payload[4].toInt())
        rig.ack(mode.sequence, 4)
        rig.status(0x38)
        assertTrue(rig.session.inVideoMode)
        assertEquals(Recording.IDLE, rig.session.recording)
        rig.session.record(true)
        val start = rig.sent.last()
        assertArrayEquals(hexBytes("66 FF 00 00 00 00 00 00 00"), start.payload)
        rig.ack(start.sequence, 3)
        assertTrue(rig.session.busy)
        rig.status(0x38, 3)
        assertEquals(Recording.RECORDING, rig.session.recording)
        assertFalse(rig.session.busy)

        rig.session.record(false)
        val stop = rig.sent.last()
        assertEquals(1, stop.payload[4].toInt())
        rig.status(0x38)
        rig.ack(stop.sequence, 3)
        rig.session.selectPhotoMode()
        val photo = rig.sent.last()
        assertEquals(0x3F, photo.payload[4].toInt())
        rig.ack(photo.sequence, 4)
        rig.status(0x3F)
        assertTrue(rig.session.inPhotoMode)
        assertEquals(Recording.UNKNOWN, rig.session.recording)
        rig.session.capturePhoto()
        assertEquals(0x11, rig.sent.last().id)
    }

    @Test fun action4SharedRoutineUsesItsExtendedWireIdentity() {
        verifySharedCameraRoutine(0xFF330000L, hexBytes("00 00 33 FF"), video = 1, photo = 5)
    }

    @Test fun action5ProSharedRoutineUsesItsOwnWireIdentity() {
        verifySharedCameraRoutine(0xFF44L, hexBytes("44 FF 00 00"), video = 1, photo = 5)
    }

    @Test fun osmo360SharedRoutineRequiresPanoramicVideoAndPhotoModes() {
        verifySharedCameraRoutine(0xFF66L, hexBytes("66 FF 00 00"), video = 0x38, photo = 0x3F)
    }

    private fun verifySharedCameraRoutine(wireId: Long, identity: ByteArray, video: Int, photo: Int) {
        val rig = Rig(wireId)
        val results = mutableListOf<TargetDelivery.State>()
        val deliver: (TargetDelivery) -> Unit = { results += it.state }
        rig.status(video)
        val beforePhoto = rig.sent.size
        rig.session.prepareRoutinePhoto()(deliver)
        assertEquals(listOf(TargetDelivery.State.FAILED), results)
        assertEquals(beforePhoto, rig.sent.size)

        for (start in listOf(true, false)) {
            val beforeRecording = rig.sent.size
            val beforeResult = results.size
            rig.session.prepareRoutineRecording(start)(deliver)
            assertEquals(beforeRecording + 1, rig.sent.size)
            val command = rig.sent.last()
            assertEquals(3, command.id)
            assertArrayEquals(identity, command.payload.copyOfRange(0, 4))
            assertEquals(if (start) 0 else 1, command.payload[4].toInt())

            rig.ack(command.sequence + 1, command.id)
            rig.status(video, if (start) 3 else 1)
            assertEquals(beforeResult, results.size)
            rig.ack(command.sequence, command.id)
            assertEquals(beforeResult + 1, results.size)
            assertEquals(TargetDelivery.State.ACKNOWLEDGED, results.last())
        }

        rig.status(photo)
        val stalePhoto = rig.session.prepareRoutinePhoto()
        rig.session.disconnect()
        rig.authorize(wireId)
        rig.status(photo)
        val afterReconnect = rig.sent.size
        stalePhoto(deliver)
        assertEquals(afterReconnect, rig.sent.size)
        assertEquals(TargetDelivery.State.FAILED, results.last())

        rig.session.prepareRoutinePhoto()(deliver)
        assertEquals(afterReconnect + 1, rig.sent.size)
        val picture = rig.sent.last()
        assertEquals(0x11, picture.id)
        assertEquals(0, picture.set)
        assertArrayEquals(hexBytes("01 01 00 00"), picture.payload)
        rig.ack(picture.sequence, picture.id, set = 0)
        assertEquals(TargetDelivery.State.ACKNOWLEDGED, results.last())
    }

    private class Rig(model: Long) {
        val sent = mutableListOf<DjiProtocol.Frame>()
        val session = DjiSession(123, ByteArray(6), { 100L }, { bytes, done ->
            sent += checkNotNull(DjiProtocol.decode(bytes))
            done(true)
        }, {}, {})

        init { authorize(model) }

        fun authorize(model: Long) {
            session.begin(false, 1234)
            session.receive(DjiProtocol.Frame(2, 40, 0, 0x19, DjiProtocol.connection(model, ByteArray(6), 2, 0)))
        }

        fun status(mode: Int, state: Int = 1) {
            val payload = ByteArray(38)
            payload[0] = mode.toByte()
            payload[1] = state.toByte()
            session.receive(DjiProtocol.Frame(0, 42, 0x1D, 2, payload))
        }

        fun ack(sequence: Int, id: Int, set: Int = 0x1D) {
            session.receive(DjiProtocol.Frame(0x20, sequence, set, id, byteArrayOf(0)))
        }
    }
}
