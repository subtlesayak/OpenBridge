package app.gripbridge.core

/** Serializes Android's asynchronous name changes across Start/Stop requests.
 * A superseded native request must settle before another name can be requested. */
internal class SonyBluetoothName(private val port:Port,private val now:()->Long,private val later:(Long,()->Unit)->Unit) {
    interface Port {
        fun current():String
        fun set(name:String):Boolean
        fun original():String?
        fun remember(name:String):Boolean
        fun forget():Boolean
    }
    private var revision=0L
    private var pending:String?=null
    fun start(sony:Boolean,ready:(String)->Unit,failed:(String)->Unit)=request(sony,false,ready,failed)
    fun restore(ready:()->Unit,failed:(String)->Unit)=request(false,true,{ready()},failed)
    private fun request(sony:Boolean,restoring:Boolean,ready:(String)->Unit,failed:(String)->Unit) {
        val token=++revision;val deadline=now()+5000
        fun step() {
            if(token!=revision) return
            try {
                val current=port.current()
                pending?.let { target ->
                    if(current==target) pending=null
                    else {
                        if(now()>=deadline) failed("Bluetooth name change is still pending; stop and retry after Android finishes")
                        else later(100,::step)
                        return
                    }
                }
                val original=port.original()
                val target=if(sony) COMPATIBLE else if(original!=null && current==COMPATIBLE) original else current
                if(sony && original==null && current!=COMPATIBLE)
                    check(port.remember(current)) { "Cannot save original Bluetooth name; name unchanged" }
                if(!sony && original!=null && current!=COMPATIBLE && current!=original && restoring) {
                    failed("Bluetooth name changed elsewhere; saved name retained for explicit restoration");return
                }
                if(current!=target) {
                    if(now()>=deadline) { failed("Bluetooth name change timed out; stop and retry");return }
                    check(port.set(target)) { "Android refused Bluetooth name change; stop and retry" }
                    pending=target;later(100,::step);return
                }
                // Never remove a journal for an old restore while a new Start owns it.
                if(!sony && original!=null && current==original)
                    check(port.forget()) { "Could not clear the confirmed Bluetooth name recovery journal" }
                ready(current)
            } catch(_:SecurityException) { failed("Bluetooth access was lost; allow Nearby devices and retry name restoration") }
            catch(error:IllegalStateException) { failed(error.message ?: "Bluetooth name transition failed; stop and retry") }
        }
        step()
    }
    companion object { const val COMPATIBLE="ILCE-6400" }
}
