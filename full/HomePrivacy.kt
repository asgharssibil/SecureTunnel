package io.nekohasekai.sfa.secure

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.database.ContentObserver
import android.os.Build
import android.os.IBinder
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import io.nekohasekai.sfa.aidl.IService
import io.nekohasekai.sfa.bg.VPNService
import io.nekohasekai.sfa.constant.Action
import io.nekohasekai.sfa.constant.Status
import kotlinx.coroutines.delay
import java.net.HttpURLConnection
import java.util.TimeZone

private data class LocalPrivacy(val zone:String,val location:Boolean?)
private data class Underlying(val wifi:Boolean,val cellular:Boolean,val other:Boolean,val validated:Boolean)
private fun underlying(cm:ConnectivityManager):Underlying?=runCatching{
    @Suppress("DEPRECATION")
    val caps=cm.allNetworks.mapNotNull{cm.getNetworkCapabilities(it)}.filter{!it.hasTransport(NetworkCapabilities.TRANSPORT_VPN)&&it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)}
    Underlying(caps.any{it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)},caps.any{it.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)},caps.any{!it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)&&!it.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)},caps.any{it.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)})
}.getOrNull()
private fun localPrivacy(context:Context):LocalPrivacy {
    val location=runCatching {
        val manager=context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        @Suppress("DEPRECATION")
        if(Build.VERSION.SDK_INT>=28) manager.isLocationEnabled
        else manager.isProviderEnabled(LocationManager.GPS_PROVIDER)||manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
    }.getOrNull()
    return LocalPrivacy(TimeZone.getDefault().id,location)
}
private fun activeTunnel(cm:ConnectivityManager):Network? {
    if(Build.VERSION.SDK_INT<23)return null
    val n=cm.activeNetwork?:return null
    return n.takeIf{cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN)==true}
}
class HomePrivacyState internal constructor() {
    var audit by mutableStateOf<ExitAudit?>(null)
    var progress by mutableStateOf("Connect VPN to check exit")
    var consent by mutableStateOf(false)
    var deviceZone by mutableStateOf("")
    var location by mutableStateOf<Boolean?>(null)
    var protection by mutableIntStateOf(-1)
    var refresh by mutableIntStateOf(0)
    var confirm by mutableStateOf(false)
    var multi by mutableStateOf(false)
    var askMulti by mutableStateOf(false)
    var confirmBackup by mutableStateOf(false)
    var backup by mutableStateOf(false)
    var exitRequest by mutableIntStateOf(0)
    var checking by mutableStateOf(false)
    var failed by mutableStateOf(false)
    var lastAttempt by mutableStateOf("")
    var originalZone by mutableStateOf("")
    var originalAutomatic by mutableStateOf<Int?>(null)
    var restoreNeeded by mutableStateOf(false)
    var restorePrompt by mutableStateOf(false)
    var restoreDismissed by mutableStateOf(false)
    var physicalNetwork by mutableStateOf("Unknown")
    var physicalOnline by mutableStateOf<Boolean?>(null)
    var lastProtection by mutableIntStateOf(-1)
    var mode by mutableStateOf(GuardMode.OFF)
    var modeDialog by mutableStateOf(false)
    var releaseDialog by mutableStateOf(false)
    var guardError by mutableStateOf("")
    val guarded: Boolean get() = protection>=0 && protection and 4 != 0
    var splitEnabled by mutableStateOf(false)
    var splitBypass by mutableStateOf(false)
}
@Composable
fun rememberHomePrivacy(status:Status,visible:Boolean,profileId:Long,routeKey:String):HomePrivacyState {
    val context=LocalContext.current
    val prefs=remember(context){context.getSharedPreferences("home_privacy_v1",Context.MODE_PRIVATE)}
    val state = remember(context) {
        HomePrivacyState().apply {
            consent = prefs.getBoolean("consent", false)
            multi = consent && prefs.getBoolean("multi_exit_ipwhois_v2", false)
            backup = consent && prefs.getBoolean("cloudflare_fallback_v1", false)
            lastProtection = prefs.getInt("last_protection", -1)
            mode = SmartGuardPolicy.mode(context)
        }
    }
    val cm=remember(context){context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager}
    var network by remember{mutableStateOf<Network?>(null)}
    val running=status==Status.Started
    // Only monitor while the Home screen is visible. No recurring network polling.
    DisposableEffect(context,visible,status,state.refresh){
        if(!visible)return@DisposableEffect onDispose{}
        val handler=Handler(Looper.getMainLooper())
        var alive=true
        fun refreshLocal(){
            val local=localPrivacy(context)
            state.deviceZone=local.zone;state.location=local.location
            network=activeTunnel(cm)
            val physical=underlying(cm)
            state.physicalOnline=physical?.let{it.wifi||it.cellular||it.other}
            state.physicalNetwork=if(physical==null)"Unknown" else {
                val names=listOfNotNull("Wi-Fi".takeIf{physical.wifi},"Mobile data".takeIf{physical.cellular},"Other network".takeIf{physical.other})
                if(names.isEmpty())"No physical Internet network detected" else names.joinToString(" + ")+if(physical.validated)" · system validated" else " · Internet not validated"
            }
            val snapshot=TimezoneSession.read(context)
            state.originalZone=snapshot?.zone.orEmpty()
            state.originalAutomatic=snapshot?.automatic
            state.restoreNeeded=snapshot!=null&&!TimezoneSession.restored(context,snapshot)
            if(!state.restoreNeeded){state.restorePrompt=false;state.restoreDismissed=false}
            state.mode=SmartGuardPolicy.mode(context)
            state.splitEnabled=io.nekohasekai.sfa.database.Settings.perAppProxyEnabled
            val mode=io.nekohasekai.sfa.database.Settings.getEffectivePerAppProxyMode()
            state.splitBypass=state.splitEnabled&&(mode==io.nekohasekai.sfa.database.Settings.PER_APP_PROXY_INCLUDE||io.nekohasekai.sfa.database.Settings.getEffectivePerAppProxyList().isNotEmpty())
        }
        refreshLocal()
        val receiver=object:BroadcastReceiver(){
            override fun onReceive(c:Context,i:Intent){refreshLocal()}
        }
        val filter=IntentFilter().apply{addAction(Intent.ACTION_TIMEZONE_CHANGED);addAction(LocationManager.MODE_CHANGED_ACTION);addAction(Intent.ACTION_TIME_CHANGED)}
        ContextCompat.registerReceiver(context,receiver,filter,ContextCompat.RECEIVER_NOT_EXPORTED)
        val callback=object:ConnectivityManager.NetworkCallback(){
            private fun update(){handler.post{if(alive)refreshLocal()}}
            override fun onAvailable(n:Network){update()}
            override fun onLost(n:Network){update()}
            override fun onCapabilitiesChanged(n:Network,c:NetworkCapabilities){update()}
        }
        val registered=if(Build.VERSION.SDK_INT>=24)runCatching{cm.registerDefaultNetworkCallback(callback);true}.getOrDefault(false) else false
        val physicalCallback=object:ConnectivityManager.NetworkCallback(){
            private fun update(){handler.post{if(alive)refreshLocal()}}
            override fun onAvailable(n:Network){update()}
            override fun onLost(n:Network){update()}
            override fun onCapabilitiesChanged(n:Network,c:NetworkCapabilities){update()}
        }
        val physicalRegistered=runCatching{cm.registerNetworkCallback(NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build(),physicalCallback);true}.getOrDefault(false)
        val zoneObserver=object:ContentObserver(handler){override fun onChange(selfChange:Boolean){if(alive)refreshLocal()}}
        val zoneRegistered=runCatching{context.contentResolver.registerContentObserver(Settings.Global.getUriFor(Settings.Global.AUTO_TIME_ZONE),false,zoneObserver);true}.getOrDefault(false)
        onDispose{alive=false;context.unregisterReceiver(receiver);if(registered)runCatching{cm.unregisterNetworkCallback(callback)};if(physicalRegistered)runCatching{cm.unregisterNetworkCallback(physicalCallback)};if(zoneRegistered)runCatching{context.contentResolver.unregisterContentObserver(zoneObserver)}}
    }
    LaunchedEffect(status,visible,state.restoreNeeded){
        if(status==Status.Started)state.restoreDismissed=false
        if(visible&&status==Status.Stopped&&state.restoreNeeded&&!state.restoreDismissed)state.restorePrompt=true
        if(status!=Status.Stopped)state.restorePrompt=false
    }
    LaunchedEffect(running,visible,state.consent,profileId,routeKey,network,state.physicalNetwork,state.exitRequest,state.backup,state.multi){
        state.audit=null
        state.failed=false
        state.checking=false
        state.lastAttempt=""
        if(!running){state.progress="Connect VPN to check exit";return@LaunchedEffect}
        if(!state.consent){state.progress="Enable automatic exit check";return@LaunchedEffect}
        if(!visible){state.progress="Paused while Home is hidden";return@LaunchedEffect}
        state.checking=true
        try {
            state.progress=if(state.multi) "Checking VPN exit with IPWhois…" else "Checking VPN exit with IPinfo…"
            delay(600)
            val n = runCatching { activeTunnel(cm) }.getOrNull()
            if(n==null){
                state.failed=true
                state.progress="No active VPN route for SecureTunnel. Check the tunnel and split tunneling. No request sent."
                return@LaunchedEffect
            }
            fun sameVpn() = runCatching { activeTunnel(cm) == n }.getOrDefault(false)
            suspend fun sample(source: ExitSource) = ExitProbe.check(source, ::sameVpn) { url ->
                n.openConnection(url) as HttpURLConnection
            }
            val before = PrivacyGuard.systemDnsBlocks()
            val primary = sample(if (state.multi) ExitSource.IPWHOIS else ExitSource.IP_INFO)
            val systemDnsBlocked = PrivacyGuard.systemDnsBlocks() > before
            val note = if (primary.report == null && systemDnsBlocked)
                " Guard also blocked system DNS during this check. Counts include other apps." else ""
            val result = if (state.multi && !primary.networkChanged && state.consent && sameVpn()) {
                state.progress = "Comparing exit IP and country with Cloudflare…"
                val geo = sample(ExitSource.CLOUDFLARE)
                val samples = linkedMapOf(ExitSource.IPWHOIS to primary, ExitSource.CLOUDFLARE to geo)
                if (samples.values.any { it.report?.country.isNullOrBlank() } &&
                    !geo.networkChanged && state.multi && state.consent && sameVpn()) {
                    state.progress = "Retrying with IPinfo…"
                    samples[ExitSource.IP_INFO] = sample(ExitSource.IP_INFO)
                }
                ExitProbe.compare(samples)
            } else if (primary.report == null && !primary.networkChanged && state.backup &&
                    state.consent && sameVpn()) {
                state.progress=primary.message+" Trying Cloudflare over VPN…"
                val backup = sample(ExitSource.CLOUDFLARE)
                backup.copy(message=primary.message+" "+backup.message)
            } else primary
            if (!sameVpn() || result.networkChanged) {
                state.failed=true
                state.progress="VPN changed. Refresh after it reconnects."
                return@LaunchedEffect
            }
            state.audit=result.report
            state.failed=result.report == null
            state.progress=(if (!state.multi && result.report != null) "Single source · unconfirmed. " else "")+result.message+note
            state.lastAttempt=java.text.DateFormat.getTimeInstance().format(java.util.Date())
        } finally { state.checking=false }
    }
    // Ask the actual local VPN service via its existing private binder.
    // A missing service or unsupported API is Unknown, never guessed Off.
    DisposableEffect(context,visible,status,state.refresh){
        state.protection=-1
        if(!visible||Build.VERSION.SDK_INT<29||status==Status.Starting||status==Status.Stopping)return@DisposableEffect onDispose{}
        val connection=object:ServiceConnection{
            override fun onServiceConnected(name:ComponentName,binder:IBinder){
                state.protection=runCatching{IService.Stub.asInterface(binder).protectionFlags}.getOrDefault(-1)
                if(state.protection>=0){state.lastProtection=state.protection;prefs.edit().putInt("last_protection",state.protection and 3).apply()}
            }
            override fun onServiceDisconnected(name:ComponentName){state.protection=-1}
        }
        val bound=runCatching{context.bindService(Intent(context,VPNService::class.java).setAction(Action.SERVICE),connection,0)}.getOrDefault(false)
        onDispose{if(bound)runCatching{context.unbindService(connection)}}
    }
    if(state.modeDialog)AlertDialog(onDismissRequest={state.modeDialog=false},title={Text("Kill Switch mode")},text={Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
        GuardMode.values().forEach{m->Row(verticalAlignment=Alignment.CenterVertically){RadioButton(selected=state.mode==m,onClick={
            if(state.guarded){state.guardError="Release the local guard before changing modes."}else{
                runCatching{SmartGuardPolicy.save(context,m)}.onSuccess{state.mode=m;state.modeDialog=false;state.guardError="";if(m==GuardMode.STRICT)context.startActivity(Intent(Settings.ACTION_VPN_SETTINGS))}.onFailure{state.guardError="Could not save mode"}
            }
        });Column{Text(m.name,fontWeight=FontWeight.Bold);Text(when(m){GuardMode.OFF->"Ordinary disconnect; no local protection.";GuardMode.SMART->"Keep a local drop-only VPN on disconnect. System lockdown must be off for bypass apps.";GuardMode.STRICT->"Manage Android always-on and lockdown manually; excluded apps may be blocked."},style=MaterialTheme.typography.bodySmall)}}}
        Text("Smart is not guaranteed after force-stop, process death, revocation, reboot or during tunnel replacement. Use Android lockdown for system-enforced protection.",style=MaterialTheme.typography.bodySmall)
        if(state.guardError.isNotBlank())Text(state.guardError,color=MaterialTheme.colorScheme.error)
    }},confirmButton={TextButton(onClick={state.modeDialog=false}){Text("Close")}})
    if(state.releaseDialog)AlertDialog(onDismissRequest={state.releaseDialog=false},title={Text("Release local guard?")},text={Text("VPN server is disconnected. Releasing the guard can allow all apps to use your real IP. Android lockdown, if enabled, is not changed.")},confirmButton={TextButton(onClick={state.releaseDialog=false;SmartGuardPolicy.release(context);state.refresh++}){Text("Release")}},dismissButton={TextButton(onClick={state.releaseDialog=false}){Text("Keep protection")}})
    if(state.restorePrompt&&visible&&status==Status.Stopped)AlertDialog(onDismissRequest={state.restorePrompt=false;state.restoreDismissed=true},
        title={Text("Restore original timezone")},
        text={Text("Before VPN: ${state.originalZone}\nAutomatic timezone before VPN: ${when(state.originalAutomatic){1->"On";0->"Off";else->"Unknown"}}\nCurrent: ${state.deviceZone}\nOpen Android settings and restore the previous timezone and automatic setting. SecureTunnel will check again when you return.")},
        confirmButton={TextButton(onClick={state.restorePrompt=false;state.restoreDismissed=true;context.startActivity(Intent(Settings.ACTION_DATE_SETTINGS))}){Text("Open Date & time")}},
        dismissButton={TextButton(onClick={state.restorePrompt=false;state.restoreDismissed=true}){Text("Later")}})
    if(state.confirm)AlertDialog(onDismissRequest={state.confirm=false},
        title={Text("Automatic exit check?")},
        text={Text("While Home is visible and connected, SecureTunnel requests ipinfo.io after connecting, changing a server or refreshing. The provider sees the request IP. A custom profile may still route directly. No GPS coordinates are collected. You can turn this off at any time.")},
        confirmButton={TextButton(onClick={prefs.edit().putBoolean("consent",true).apply();state.consent=true;state.confirm=false}){Text("Enable")}},
        dismissButton={TextButton(onClick={state.confirm=false}){Text("Cancel")}})
    if(state.askMulti && state.consent) AlertDialog(
        onDismissRequest={state.askMulti=false},
        title={Text("Compare exit reports?")},
        text={Text("Each check contacts IPWhois and Cloudflare over the VPN. IPinfo is used if a report is missing. Each service sees the request IP. Custom routing may expose a direct IP. Only matching IP and country reports are accepted.")},
        confirmButton={TextButton(onClick={
            prefs.edit().remove("multi_exit_v1").putBoolean("multi_exit_ipwhois_v2",true).apply()
            state.askMulti=false
            state.multi=true
        }){Text("Enable and check")}},
        dismissButton={TextButton(onClick={state.askMulti=false}){Text("Cancel")}}
    )
    if(state.confirmBackup) AlertDialog(
        onDismissRequest={state.confirmBackup=false},
        title={Text("Use Cloudflare if IPinfo fails?")},
        text={Text("This will retry now and after future IPinfo failures using HTTPS to 1.1.1.1 on the active VPN network. Cloudflare sees the request IP and returns IP and country only. Custom routes may expose a direct IP. You can turn this off below.")},
        confirmButton={TextButton(onClick={
            prefs.edit().putBoolean("cloudflare_fallback_v1",true).apply()
            state.confirmBackup=false
            state.backup=true
        }){Text("Enable and retry")}},
        dismissButton={TextButton(onClick={state.confirmBackup=false}){Text("Cancel")}}
    )
    return state
}
@Composable
fun HomePrivacyCard(state:HomePrivacyState,running:Boolean,balance:Boolean){
    val context=LocalContext.current
    val prefs=remember(context){context.getSharedPreferences("home_privacy_v1",Context.MODE_PRIVATE)}
    val audit=state.audit.takeIf{running}
    val mismatch=audit!=null&&audit.timezone.isNotBlank()&&state.deviceZone.isNotBlank()&&audit.timezone!=state.deviceZone
    ElevatedCard(Modifier.fillMaxWidth()){
        Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
            Row(verticalAlignment=Alignment.CenterVertically){
                Text("Privacy & VPN protection",fontWeight=FontWeight.Bold,modifier=Modifier.weight(1f))
                TextButton(onClick={state.exitRequest++},enabled=running && state.consent && !state.checking){
                    Text(if (state.checking) "Checking…" else "Refresh")
                }
            }
            Row(verticalAlignment=Alignment.CenterVertically){
                Text("Automatic exit check",Modifier.weight(1f))
                Switch(checked=state.consent,onCheckedChange={on->
                    if(on)state.confirm=true else {
                        prefs.edit().putBoolean("consent",false).remove("multi_exit_v1").remove("multi_exit_ipwhois_v2").remove("cloudflare_fallback_v1").apply()
                        state.multi=false;state.askMulti=false;state.consent=false;state.backup=false;state.audit=null;state.confirmBackup=false
                    }
                })
            }
            if (state.checking) LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(state.progress,style=MaterialTheme.typography.bodySmall,
                color=if(state.failed)MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
            if (state.lastAttempt.isNotBlank()) Text("Last check · "+state.lastAttempt,style=MaterialTheme.typography.labelSmall)
            if (state.consent && !state.multi && prefs.getBoolean("multi_exit_v1",false))
                Text("Provider changed to IPWhois. Enable two-source verification again to approve it.",style=MaterialTheme.typography.bodyMedium)
            if (state.consent) Row(verticalAlignment=Alignment.CenterVertically) {
                Text("Verify with two sources",Modifier.weight(1f))
                Switch(checked=state.multi,onCheckedChange={on->
                    if (on) state.askMulti=true else {
                        prefs.edit().remove("multi_exit_ipwhois_v2").apply()
                        state.multi=false
                    }
                })
            }
            if (!state.multi && state.consent && (state.backup || state.failed)) {
                if (state.backup) {
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Text("Cloudflare backup",Modifier.weight(1f))
                        Switch(checked=true,onCheckedChange={
                            prefs.edit().remove("cloudflare_fallback_v1").apply();state.backup=false
                        })
                    }
                } else if (running) {
                    OutlinedButton(onClick={state.confirmBackup=true},enabled=!state.checking){
                        Text("Try Cloudflare backup")
                    }
                }
            }
            if(audit!=null){
                Text("Exit IP: ${audit.ip}",fontWeight=FontWeight.Medium)
                Text("Exit: "+listOf(audit.country,audit.city).filter{it.isNotBlank()}.joinToString(" · ").ifBlank{"Unknown"})
                Text("Exit timezone: ${audit.timezone.ifBlank{"Unknown"}}")
                if(balance)Text("Balance can use different exit IPs per connection; this is one sample.",style=MaterialTheme.typography.bodySmall)
            }
            Text("Device timezone: ${state.deviceZone.ifBlank{"Unknown"}}")
            if(mismatch)Text("Timezone mismatch — device and sampled exit use different timezone IDs.",color=MaterialTheme.colorScheme.error,fontWeight=FontWeight.Bold)
            if(audit!=null&&!mismatch&&audit.timezone.isNotBlank()&&state.deviceZone==audit.timezone)Text("Timezone IDs match",color=MaterialTheme.colorScheme.primary)
            if(state.originalZone.isNotBlank())Text("Before VPN: ${state.originalZone} · Automatic: ${when(state.originalAutomatic){1->"On";0->"Off";else->"Unknown"}}",style=MaterialTheme.typography.bodySmall)
            if(!running&&state.restoreNeeded)Text("Restore the saved timezone and automatic setting.",color=MaterialTheme.colorScheme.error,fontWeight=FontWeight.Bold)
            TextButton(onClick={context.startActivity(Intent(Settings.ACTION_DATE_SETTINGS))}){Text(if(!running&&state.restoreNeeded)"Restore saved timezone" else "Open timezone settings")}
            Text("Android requires manual changes; the original timezone is retained until restored.",style=MaterialTheme.typography.bodySmall)
            val locale=java.util.Locale.getDefault()
            Text("Language / region: "+locale.toLanguageTag())
            if(audit!=null&&locale.country.isNotBlank()&&audit.country.isNotBlank()&&!locale.country.equals(audit.country,true))
                Text("Region differs from sampled exit country (not proof of a leak).",style=MaterialTheme.typography.bodySmall)
            Text("Location services: "+when(state.location){true->"On";false->"Off";null->"Unknown"})
            TextButton(onClick={context.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))}){Text("Location settings")}
            HorizontalDivider()
            val flags=state.protection
            Text("Always-on VPN: "+if(flags<0)"Unknown" else if(flags and 1!=0)"On" else "Off")
            Row(verticalAlignment=Alignment.CenterVertically){Text("Mode: ${state.mode.name}",fontWeight=FontWeight.Bold,modifier=Modifier.weight(1f));TextButton(onClick={state.modeDialog=true}){Text("Change")}}
            if(state.guarded){Text("Smart guard active — local blocking, no VPN server",color=MaterialTheme.colorScheme.primary,fontWeight=FontWeight.Bold);TextButton(onClick={state.releaseDialog=true}){Text("Release local guard")}}
            else if(state.mode==GuardMode.SMART&&!running)Text("Smart guard not confirmed. Connect first to arm it.",color=MaterialTheme.colorScheme.error)
            else if(state.mode==GuardMode.SMART&&running)Text("Smart mode armed for disconnect",style=MaterialTheme.typography.bodySmall)
            Text("System Kill Switch: "+if(flags<0)"Unknown" else if(flags and 2!=0)"On" else "Off",
                color=if(flags>=0&&flags and 2==0)MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
            if(flags<0)Text("Current protection not confirmed. Last observed lockdown: ${if(state.lastProtection<0)"Unknown" else if(state.lastProtection and 2!=0)"On" else "Off"}",style=MaterialTheme.typography.bodySmall)
            Text("Underlying network: ${state.physicalNetwork}")
            if(!running&&!state.guarded&&state.physicalOnline==true)Text("VPN disconnected while a network is present. Keep Android lockdown enabled if you require no direct Internet.",color=MaterialTheme.colorScheme.error)
            if(!running&&state.physicalOnline==false)Text("No physical network detected. Lockdown settings remain unchanged for protection when Internet returns.",style=MaterialTheme.typography.bodySmall)
            if(state.splitBypass&&(flags>=0&&flags and 2!=0||flags<0&&state.lastProtection>=0&&state.lastProtection and 2!=0))Text("Split tunneling conflict: Android lockdown can block all excluded apps. Check system VPN settings. Turning lockdown off allows unprotected traffic when the tunnel stops.",color=MaterialTheme.colorScheme.error,fontWeight=FontWeight.Bold)
            TextButton(onClick={context.startActivity(Intent(Settings.ACTION_VPN_SETTINGS))}){Text("Manage Kill Switch")}
            Text("Android lockdown may block excluded apps. Exit and timezone checks do not prove anonymity.",style=MaterialTheme.typography.bodySmall)
        }
    }
}
