package io.nekohasekai.sfa.secure

import android.content.Context
import android.content.Intent
import android.util.AtomicFile
import java.io.File

enum class GuardMode { OFF, SMART, STRICT }

object SmartGuardPolicy {
    const val RELEASE = "com.securetunnel.vpn.RELEASE_SMART_GUARD"
    const val HANDOFF = "com.securetunnel.vpn.HANDOFF_VPN"
    private fun file(context:Context)=AtomicFile(File(context.filesDir,"secure-guard-mode"))
    fun mode(context:Context):GuardMode=runCatching{
        GuardMode.valueOf(String(file(context).readFully(),Charsets.UTF_8).trim())
    }.getOrDefault(GuardMode.OFF)
    fun save(context:Context,mode:GuardMode){
        val f=file(context);val s=f.startWrite()
        try{s.write(mode.name.toByteArray(Charsets.UTF_8));f.finishWrite(s)}
        catch(e:Exception){f.failWrite(s);throw e}
    }
    fun handoff(context:Context){
        context.sendBroadcast(Intent(HANDOFF).setPackage(context.packageName))
    }
    fun release(context:Context){
        context.sendBroadcast(Intent(RELEASE).setPackage(context.packageName))
    }
}

// Snapshot of Android's actual per-app routes, shared by the prompt and
// replacement tunnel. Never infer an app's country from its package name.
internal data class StopRoutes(val include: Boolean, val apps: Set<String>) {
    val hasDirect get() = include || apps.isNotEmpty()
    val description get() = when {
        include -> "Only VPN-listed and guarded apps stay blocked. All other apps can use the local network and real IP."
        apps.isNotEmpty() -> "Keep ${apps.size} bypass apps on your local connection (real IP). A local VPN blocks the rest."
        else -> "Keep a local VPN blocking all apps. To keep Iranian apps online, first exclude them in Split Tunneling."
    }
    fun protect(guarded: Set<String>) = copy(apps = if (include) apps + guarded else apps - guarded)
}

internal class StopOptions(val routes: StopRoutes?, val lockdown: Boolean, val submit: (Boolean) -> Boolean)
