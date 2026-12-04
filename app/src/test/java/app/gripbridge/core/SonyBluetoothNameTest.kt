package app.gripbridge.core

import org.junit.Assert.*
import org.junit.Test

class SonyBluetoothNameTest {
    private class Rig:SonyBluetoothName.Port {
        var time=0L;var name="Phone";var original:String?=null;var nativeTarget:String?=null
        val requests=mutableListOf<String>();val scheduled=java.util.ArrayDeque<()->Unit>()
        val ready=mutableListOf<String>();val failures=mutableListOf<String>();var restored=0
        val names=SonyBluetoothName(this,{time},{_,callback -> scheduled.add(callback)})
        override fun current()=name
        override fun set(name:String):Boolean { check(nativeTarget==null);nativeTarget=name;requests.add(name);return true }
        override fun original()=original
        override fun remember(name:String):Boolean { original=name;return true }
        override fun forget():Boolean { original=null;return true }
        fun start(sony:Boolean=true)=names.start(sony,{ready.add(it)},{failures.add(it)})
        fun stop()=names.restore({restored++},{failures.add(it)})
        fun deliver() { name=checkNotNull(nativeTarget);nativeTarget=null }
        fun tick() { time+=100;val count=scheduled.size;repeat(count) { scheduled.removeFirst().invoke() } }
    }
    @Test fun rapidStopStartWaitsForOldRestoreThenReappliesTheRequiredName() {
        val r=Rig();r.start();r.deliver();r.tick();assertEquals(listOf("ILCE-6400"),r.ready)
        r.stop();r.start();r.tick()
        assertEquals(1,r.ready.size);assertEquals("Phone",r.original);assertEquals("Phone",r.nativeTarget)
        r.deliver();r.tick();assertEquals("ILCE-6400",r.nativeTarget);assertEquals(0,r.restored)
        r.deliver();r.tick();assertEquals(2,r.ready.size);assertEquals("Phone",r.original)
        assertEquals(listOf("ILCE-6400","Phone","ILCE-6400"),r.requests)
    }
    @Test fun stopDuringInitialRenameWaitsBeforeRestoringAndClearingTheJournal() {
        val r=Rig();r.start();r.stop();r.tick()
        assertTrue(r.ready.isEmpty());assertEquals("Phone",r.original)
        r.deliver();r.tick();assertEquals("Phone",r.nativeTarget);assertNotNull(r.original)
        r.deliver();r.tick();assertEquals("Phone",r.name);assertNull(r.original);assertEquals(1,r.restored)
        assertTrue(r.ready.isEmpty())
    }
    @Test fun failedPendingNativeUpdateCannotOpenTheServerOrEraseRecoveryState() {
        val r=Rig();r.start();repeat(51) { r.tick() }
        assertTrue(r.ready.isEmpty());assertEquals(1,r.failures.size);assertEquals("Phone",r.original)
        r.stop();r.deliver();r.tick();assertEquals("Phone",r.nativeTarget)
        r.deliver();r.tick();assertNull(r.original)
    }
    @Test fun anotherAppChangingTheNameDoesNotAuthorizeOverwritingItDuringRestore() {
        val r=Rig();r.name="New name";r.original="Phone";r.stop()
        assertTrue(r.requests.isEmpty());assertEquals("New name",r.name);assertEquals("Phone",r.original)
        assertEquals(1,r.failures.size)
    }
}
