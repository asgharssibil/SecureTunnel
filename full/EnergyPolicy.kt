package io.nekohasekai.sfa.secure

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.os.BatteryManager
import android.os.PowerManager
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File

enum class EnergyMode(val label:String,val explanation:String) {
    SAVER("Battery Saver","15-minute automatic server tests; fewer background refresh attempts."),
    SMART("Smart Adaptive","10-minute tests normally; 15 minutes on low battery, power saver, metered network or screen off at connection."),
    PERFORMANCE("High Performance","3-minute tests for faster latency-based selection.")
}

object EnergyPolicy {
    private fun file(context:Context)=AtomicFile(File(context.filesDir,"energy-mode"))
    fun mode(context:Context):EnergyMode=runCatching{
        EnergyMode.valueOf(String(file(context).readFully(),Charsets.UTF_8))
    }.getOrDefault(EnergyMode.SMART)
    fun save(context:Context,mode:EnergyMode) {
        val atomic=file(context)
        val stream=atomic.startWrite()
        try {stream.write(mode.name.toByteArray(Charsets.UTF_8));atomic.finishWrite(stream)}
        catch(e:Exception){atomic.failWrite(stream);throw e}
    }
    fun battery(context:Context):Int? {
        val i=context.registerReceiver(null,IntentFilter(Intent.ACTION_BATTERY_CHANGED))?:return null
        val level=i.getIntExtra(BatteryManager.EXTRA_LEVEL,-1)
        val scale=i.getIntExtra(BatteryManager.EXTRA_SCALE,-1)
        return if(level>=0&&scale>0)level*100/scale else null
    }
    fun power(context:Context)=context.getSystemService(Context.POWER_SERVICE) as PowerManager
    fun interval(context:Context,mode:EnergyMode=mode(context)):Int=when(mode){
        EnergyMode.SAVER->15
        EnergyMode.PERFORMANCE->3
        EnergyMode.SMART->{
            val p=power(context)
            val metered=runCatching{(context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).isActiveNetworkMetered}.getOrDefault(false)
            if(p.isPowerSaveMode||!p.isInteractive||metered||(battery(context)?:100)<=25)15 else 10
        }
    }

    // Only alter the two SecureTunnel-generated groups, never security/routing/DNS.
    // Read a fresh policy at service start/reload, rather than rewriting provider profiles.
    fun tune(context:Context,content:String):String=runCatching {
        val root=JSONObject(content)
        val array=root.optJSONArray("outbounds")?:return content
        val groups=(0 until array.length()).mapNotNull{array.optJSONObject(it)}
        val selector=groups.firstOrNull{it.optString("type")=="selector"&&it.optString("tag")=="Select server"}?:return content
        val members=selector.optJSONArray("outbounds")?:return content
        val tags=(0 until members.length()).map{members.optString(it)}.toSet()
        val interval=interval(context)
        var changed=false
        for(group in groups) {
            val tag=group.optString("tag")
            if(tag !in tags||tag !in setOf("Auto • Best server","Balance • Round robin")||group.optString("type")!="urltest")continue
            if(group.optString("url")!="https://www.gstatic.com/generate_204")continue
            group.put("interval","${interval}m")
            group.put("idle_timeout",if(interval==3)"30m" else "${interval+5}m")
            changed=true
        }
        if(changed)root.toString() else content
    }.getOrDefault(content)
}
