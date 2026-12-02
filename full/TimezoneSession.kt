package io.nekohasekai.sfa.secure

import android.content.Context
import android.provider.Settings
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.util.TimeZone

// The service writes a durable snapshot. The Home UI reads it; no cross-process
// SharedPreferences cache and no need for elevated permissions.
object TimezoneSession {
    data class Snapshot(val zone:String,val automatic:Int?,val capturedAt:Long)
    private fun file(context:Context)=AtomicFile(File(context.filesDir,"secure-timezone-session.json"))
    fun automatic(context:Context):Int?=runCatching{
        Settings.Global.getInt(context.contentResolver,Settings.Global.AUTO_TIME_ZONE)
    }.getOrNull()?.takeIf{it==0||it==1}
    fun read(context:Context):Snapshot?=runCatching{
        val j=JSONObject(String(file(context).readFully(),Charsets.UTF_8))
        val zone=j.getString("zone")
        require(zone in TimeZone.getAvailableIDs())
        Snapshot(zone,j.optInt("automatic",-1).takeIf{it==0||it==1},j.getLong("capturedAt"))
    }.getOrNull()
    fun restored(context:Context,snapshot:Snapshot):Boolean {
        return TimeZone.getDefault().id==snapshot.zone &&
            (snapshot.automatic==null||automatic(context)==snapshot.automatic)
    }
    // Preserve an unresolved earlier snapshot across reconnects, service restarts
    // and upgrades. Never overwrite the original with an already changed zone.
    fun capture(context:Context) {
        val previous=read(context)
        if(previous!=null&&!restored(context,previous))return
        val next=JSONObject().put("zone",TimeZone.getDefault().id)
            .put("automatic",automatic(context)?:-1).put("capturedAt",System.currentTimeMillis())
        val atomic=file(context)
        val stream=atomic.startWrite()
        try{stream.write(next.toString().toByteArray(Charsets.UTF_8));atomic.finishWrite(stream)}
        catch(e:Exception){atomic.failWrite(stream);throw e}
    }
}
