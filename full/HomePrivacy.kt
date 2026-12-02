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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.TimeZone

data class ExitAudit(val ip:String,val country:String,val city:String,val timezone:String)
private data class LocalPrivacy(val zone:String,val location:Boolean?)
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
private fun checkExit(cm:ConnectivityManager,network:Network):ExitAudit {
    check(activeTunnel(cm)==network){"VPN network unavailable"}
    val connection=network.openConnection(URL("https://ipinfo.io/json")) as HttpURLConnection
    try {
        connection.connectTimeout=8000;connection.readTimeout=8000
        connection.instanceFollowRedirects=false;connection.useCaches=false
        check(connection.responseCode in 200..299){"IP service unavailable"}
        val raw=connection.inputStream.bufferedReader().use{reader->
            val buffer=CharArray(2048);val output=StringBuilder()
            while(true){val n=reader.read(buffer);if(n<0)break;output.append(buffer,0,n);check(output.length<=16384)}
            output.toString()
        }
        check(activeTunnel(cm)==network){"Network changed during check"}
        val j=JSONObject(raw)
        val ip=j.optString("ip").trim()
        check(ip.isNotBlank()&&ip.length<=64){"Missing exit IP"}
        val zone=j.optString("timezone").takeIf{it in TimeZone.getAvailableIDs()}?: ""
        return ExitAudit(ip,j.optString("country").take(8),j.optString("city").take(80),zone)
    } finally {connection.disconnect()}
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
    var originalZone by mutableStateOf("")
}
@Composable
fun rememberHomePrivacy(status:Status,visible:Boolean,profileId:Long,routeKey:String):HomePrivacyState {
    val context=LocalContext.current
    val prefs=remember(context){context.getSharedPreferences("home_privacy_v1",Context.MODE_PRIVATE)}
    val state=remember{HomePrivacyState().apply{consent=prefs.getBoolean("consent",false);originalZone=prefs.getString("original_zone","").orEmpty()}}
    val cm=remember(context){context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager}
    var network by remember{mutableStateOf<Network?>(null)}
    val running=status==Status.Started
    // Only monitor while the Home screen is visible. No recurring network polling.
    DisposableEffect(context,visible){
        if(!visible)return@DisposableEffect onDispose{}
        val handler=Handler(Looper.getMainLooper())
        var alive=true
        fun refreshLocal(){
            val local=localPrivacy(context)
            state.deviceZone=local.zone;state.location=local.location
            network=activeTunnel(cm)
        }
        refreshLocal()
        val receiver=object:BroadcastReceiver(){
            override fun onReceive(c:Context,i:Intent){refreshLocal()}
        }
        val filter=IntentFilter().apply{addAction(Intent.ACTION_TIMEZONE_CHANGED);addAction(LocationManager.MODE_CHANGED_ACTION);addAction(Intent.ACTION_TIME_CHANGED)}
        ContextCompat.registerReceiver(context,receiver,filter,ContextCompat.RECEIVER_NOT_EXPORTED)
        val callback=object:ConnectivityManager.NetworkCallback(){
            private fun update(){handler.post{if(alive)network=activeTunnel(cm)}}
            override fun onAvailable(n:Network){update()}
            override fun onLost(n:Network){update()}
            override fun onCapabilitiesChanged(n:Network,c:NetworkCapabilities){update()}
        }
        val registered=if(Build.VERSION.SDK_INT>=24)runCatching{cm.registerDefaultNetworkCallback(callback);true}.getOrDefault(false) else false
        onDispose{alive=false;context.unregisterReceiver(receiver);if(registered)runCatching{cm.unregisterNetworkCallback(callback)}}
    }
    LaunchedEffect(status,visible){
        if(visible&&status==Status.Stopped&&state.originalZone.isBlank()){
            state.originalZone=TimeZone.getDefault().id
            prefs.edit().putString("original_zone",state.originalZone).apply()
        }
    }
    LaunchedEffect(running,visible,state.consent,profileId,routeKey,network,state.refresh){
        state.audit=null
        if(!running){state.progress="Connect VPN to check exit";return@LaunchedEffect}
        if(!state.consent){state.progress="Enable automatic exit check";return@LaunchedEffect}
        if(!visible){state.progress="Paused while Home is hidden";return@LaunchedEffect}
        state.progress="Checking VPN exit…"
        // Debounce rapid selector and network changes; never use ordinary direct Internet as fallback.
        delay(1200)
        val n=network?:activeTunnel(cm)
        if(n==null){state.progress="No VPN network detected; check skipped";return@LaunchedEffect}
        try {
            val report=withContext(Dispatchers.IO){checkExit(cm,n)}
            state.audit=report;state.progress="Exit sample verified over VPN network"
        }catch(e:CancellationException){throw e}
        catch(e:Exception){state.progress="Exit check unavailable. Tap Refresh to retry."}
    }
    // Ask the actual local VPN service via its existing private binder.
    // A missing service or unsupported API is Unknown, never guessed Off.
    DisposableEffect(context,visible,status,state.refresh){
        state.protection=-1
        if(!visible||!running||Build.VERSION.SDK_INT<29)return@DisposableEffect onDispose{}
        val connection=object:ServiceConnection{
            override fun onServiceConnected(name:ComponentName,binder:IBinder){
                state.protection=runCatching{IService.Stub.asInterface(binder).protectionFlags}.getOrDefault(-1)
            }
            override fun onServiceDisconnected(name:ComponentName){state.protection=-1}
        }
        val bound=runCatching{context.bindService(Intent(context,VPNService::class.java).setAction(Action.SERVICE),connection,0)}.getOrDefault(false)
        onDispose{if(bound)runCatching{context.unbindService(connection)}}
    }
    if(state.confirm)AlertDialog(onDismissRequest={state.confirm=false},
        title={Text("Automatic exit check?")},
        text={Text("While Home is visible and connected, SecureTunnel requests ipinfo.io after connecting, changing a server or refreshing. The provider sees the request IP. A custom profile may still route directly. No GPS coordinates are collected. You can turn this off at any time.")},
        confirmButton={TextButton(onClick={prefs.edit().putBoolean("consent",true).apply();state.consent=true;state.confirm=false}){Text("Enable")}},
        dismissButton={TextButton(onClick={state.confirm=false}){Text("Cancel")}})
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
                TextButton(onClick={state.refresh++},enabled=running){Text("Refresh")}
            }
            Row(verticalAlignment=Alignment.CenterVertically){
                Text("Automatic exit check",Modifier.weight(1f))
                Switch(checked=state.consent,onCheckedChange={on->
                    if(on)state.confirm=true else {prefs.edit().putBoolean("consent",false).apply();state.consent=false;state.audit=null}
                })
            }
            Text(state.progress,style=MaterialTheme.typography.bodySmall)
            if(audit!=null){
                Text("Exit IP: ${audit.ip}",fontWeight=FontWeight.Medium)
                Text("Exit: ${audit.country} ${audit.city}")
                Text("Exit timezone: ${audit.timezone.ifBlank{"Unknown"}}")
                if(balance)Text("Balance can use different exit IPs per connection; this is one sample.",style=MaterialTheme.typography.bodySmall)
            }
            Text("Device timezone: ${state.deviceZone.ifBlank{"Unknown"}}")
            if(mismatch)Text("Timezone mismatch — device and sampled exit use different timezone IDs.",color=MaterialTheme.colorScheme.error,fontWeight=FontWeight.Bold)
            if(audit!=null&&!mismatch&&audit.timezone.isNotBlank()&&state.deviceZone==audit.timezone)Text("Timezone IDs match",color=MaterialTheme.colorScheme.primary)
            if(state.originalZone.isNotBlank())Text("Saved home timezone: ${state.originalZone}",style=MaterialTheme.typography.bodySmall)
            TextButton(onClick={context.startActivity(Intent(Settings.ACTION_DATE_SETTINGS))}){Text("Change / restore timezone")}
            Text("Location services: "+when(state.location){true->"On";false->"Off";null->"Unknown"})
            TextButton(onClick={context.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))}){Text("Location settings")}
            HorizontalDivider()
            val flags=state.protection
            Text("Always-on VPN: "+if(flags<0)"Unknown" else if(flags and 1!=0)"On" else "Off")
            Text("Kill switch: "+if(flags<0)"Unknown" else if(flags and 2!=0)"On" else "Off",
                color=if(flags>=0&&flags and 2==0)MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
            if(flags<0)Text("Connect this VPN to read the system protection status.",style=MaterialTheme.typography.bodySmall)
            TextButton(onClick={context.startActivity(Intent(Settings.ACTION_VPN_SETTINGS))}){Text("Manage Kill Switch")}
            Text("Android lockdown may block excluded apps. Exit and timezone checks do not prove anonymity.",style=MaterialTheme.typography.bodySmall)
        }
    }
}
