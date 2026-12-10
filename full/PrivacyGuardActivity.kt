package io.nekohasekai.sfa.secure

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.Uri
import android.os.Bundle
import android.os.Build
import androidx.core.location.LocationManagerCompat
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.nekohasekai.sfa.compose.theme.Theme
import io.nekohasekai.sfa.constant.Status
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private data class GuardApp(val pkg:String,val label:String,val uid:Int)
class PrivacyGuardActivity:ComponentActivity(){
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        setContent{Theme(dynamicColor=false){Screen()}}
    }
    private fun permission(pkg:String,permission:String)=runCatching{
        packageManager.checkPermission(permission,pkg)==PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)
    private fun granted(on:Boolean)=if(on)"Granted" else "Not granted"
    private fun locationRows(pkg:String):List<Pair<String,String>>{
        val fine=permission(pkg,Manifest.permission.ACCESS_FINE_LOCATION)
        val coarse=permission(pkg,Manifest.permission.ACCESS_COARSE_LOCATION)
        return listOf(
            "Precise location" to granted(fine),
            "Approximate / coarse location" to granted(coarse),
            "Background location" to granted(permission(pkg,Manifest.permission.ACCESS_BACKGROUND_LOCATION)),
            "GPS / location services" to (if(LocationManagerCompat.isLocationEnabled(getSystemService(LocationManager::class.java)))"Device enabled" else "Device disabled"),
            "Nearby Wi-Fi devices" to granted(permission(pkg,"android.permission.NEARBY_WIFI_DEVICES")),
            "Bluetooth scan" to granted(permission(pkg,"android.permission.BLUETOOTH_SCAN")),
            "IP location" to "VPN exit IP may reveal approximate location",
        )
    }
    private fun appSettings(pkg:String)=startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:"+pkg)))
    @OptIn(ExperimentalMaterial3Api::class)
    @Composable private fun Screen(){
        val scope=rememberCoroutineScope()
        var saved by remember{mutableStateOf(PrivacyGuard.rules(this@PrivacyGuardActivity))}
        var draft by remember{mutableStateOf(saved)}
        var apps by remember{mutableStateOf<List<GuardApp>>(emptyList())}
        var query by remember{mutableStateOf("")}
        var onlySelected by remember{mutableStateOf(false)}
        var busy by remember{mutableStateOf(false)}
        var loading by remember{mutableStateOf(true)}
        var confirm by remember{mutableStateOf(false)}
        var message by remember{mutableStateOf("")}
        var vpnStatus by remember{mutableStateOf<Int?>(null)}
        var flags by remember{mutableIntStateOf(-1)}
        var routes by remember{mutableStateOf<Map<String,Int>>(emptyMap())}
        var detector by remember{mutableStateOf(false)}
        var tick by remember{mutableIntStateOf(0)}
        var diagnostics by remember{mutableStateOf(false)}
        var showGuide by remember{mutableStateOf(saved.isEmpty())}
        LaunchedEffect(Unit){
            apps=withContext(Dispatchers.IO){
                @Suppress("DEPRECATION")
                packageManager.getInstalledApplications(0).map{a->GuardApp(a.packageName,runCatching{packageManager.getApplicationLabel(a).toString()}.getOrDefault(a.packageName),a.uid)}.distinctBy{it.pkg}.sortedBy{it.label.lowercase()}
            }
            loading=false
        }
        LaunchedEffect(saved){
            while(true){
                vpnStatus=QuickRouting.serviceStatus(this@PrivacyGuardActivity)
                flags=QuickRouting.protection(this@PrivacyGuardActivity)
                routes=if(vpnStatus==Status.Started.ordinal)QuickRouting.actualRoutes(this@PrivacyGuardActivity,saved.map{it.pkg}.toSet()) else emptyMap()
                detector=PrivacyGuard.detectorConnected()
                tick++;delay(1000)
            }
        }
        val vpn=vpnStatus==Status.Started.ordinal
        val stopped=(vpnStatus==null||vpnStatus==Status.Stopped.ordinal)&&!(flags>=0&&flags and 4!=0)
        val changed=saved!=draft
        val shown=apps.filter{(!onlySelected||draft.any{r->r.pkg==it.pkg})&&(query.isBlank()||it.label.contains(query,true)||it.pkg.contains(query,true))}
        fun change(rule:PrivacyRule){draft=(draft.filterNot{it.pkg==rule.pkg}+rule).sortedBy{it.pkg}}
        fun apply(){
            busy=true;message=""
            scope.launch{
                try{
                    QuickRouting.lock.withLock{
                        val status=QuickRouting.serviceStatus(this@PrivacyGuardActivity)
                        val protection=QuickRouting.protection(this@PrivacyGuardActivity)
                        if((status!=null&&status!=Status.Stopped.ordinal)||(protection>=0&&protection and 4!=0)){
                            message="Disconnect and release the local guard before changing selected apps."
                            return@withLock
                        }
                        val ok=withContext(Dispatchers.IO){PrivacyGuard.save(this@PrivacyGuardActivity,draft)}
                        if(ok){saved=draft;message="Saved. Connect SecureTunnel to activate the packet gate."}
                        else message="Could not save settings."
                    }
                }finally{busy=false}
            }
        }
        Scaffold(topBar={TopAppBar(title={Text("App Privacy Guard")},navigationIcon={TextButton(onClick={finish()}){Text("Back")}})}){pad->
            Column(Modifier.fillMaxSize().padding(pad).padding(horizontal=14.dp)){
                LazyColumn(Modifier.weight(1f),contentPadding=PaddingValues(vertical=12.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
                    item{
                        ElevatedCard(Modifier.fillMaxWidth()){
                            Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                                Text("Foreground-only Internet",style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.Bold)
                                Text("Selected apps are forced into the current VPN. Only the focused application can send and receive attributable traffic; Recents, the notification shade and unknown windows block access. Guarded UID packets are dropped in both directions. No root.")
                                Text(if(detector)"Foreground detector connected" else "Permission Required · foreground detector unavailable",fontWeight=FontWeight.Medium)
                                OutlinedButton(onClick={startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))},modifier=Modifier.fillMaxWidth()){Text("Enable foreground detection")}
                                Text("Enable SecureTunnel Privacy Guard in Accessibility. Only focused package identity is read; no text, typing, notifications, UI actions or remote reporting.",style=MaterialTheme.typography.bodySmall)
                                Text(if(flags>=0&&flags and 2!=0)"Android Lockdown enabled · Bypass may be blocked" else "System Lockdown not confirmed. If VPN stops, per-app protection cannot be guaranteed.",color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall)
                                OutlinedButton(onClick={startActivity(Intent(Settings.ACTION_VPN_SETTINGS))},modifier=Modifier.fillMaxWidth()){Text("Always-on VPN / Lockdown")}
                                Text("Strict filtering can also interrupt unidentifiable traffic, shared system DNS, fragments and other non-TCP/UDP packets. Android cannot attribute all delegated requests or guarantee selective lockdown. Only supported full-tunnel profiles can be used in Guard mode. Device security tests are still required.",style=MaterialTheme.typography.bodySmall)
                                if(Build.VERSION.SDK_INT<29)Text("Protection Unavailable · requires Android 10 or later",color=MaterialTheme.colorScheme.error)
                                if(!stopped)Text("Selection changes require a disconnected VPN and released local guard.",color=MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                    item{
                        ElevatedCard(Modifier.fillMaxWidth()){
                            Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                                Row(verticalAlignment=Alignment.CenterVertically){
                                    Text("Setup & test guide",Modifier.weight(1f),style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Bold)
                                    TextButton(onClick={showGuide=!showGuide}){Text(if(showGuide)"Hide" else "Show")}
                                }
                                if(showGuide){
                                    Text("1. Enable foreground detection",fontWeight=FontWeight.SemiBold)
                                    Text("Open Accessibility, then Installed apps (or Downloaded apps), then SecureTunnel Privacy Guard. Turn the main switch On. Confirm the system prompt. The shortcut switch is optional and can remain Off.")
                                    OutlinedButton(onClick={startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))},modifier=Modifier.fillMaxWidth()){Text("Open Accessibility")}
                                    Text("2. If Android denies access",fontWeight=FontWeight.SemiBold)
                                    Text("On Android 13 and later, sideloaded APKs can have Restricted Settings. On Samsung, open Settings > Apps > SecureTunnel, tap the three-dot menu in App info, choose Allow restricted settings if available, and confirm with your device credentials. Then return to Accessibility and enable the main switch.")
                                    Text("If the menu is missing or your device administrator blocks access, do not disable device security or uninstall the app. Foreground-only Internet cannot operate until the detector is available.",style=MaterialTheme.typography.bodySmall)
                                    OutlinedButton(onClick={appSettings(packageName)},modifier=Modifier.fillMaxWidth()){Text("Open SecureTunnel app info")}
                                    Text("3. Choose apps and save",fontWeight=FontWeight.SemiBold)
                                    Text("Uninstalled apps are removed from the saved list when a new VPN session is prepared, after Android confirms they are absent. If you reinstall an app, select it again before using it. Other selected apps are retained.",style=MaterialTheme.typography.bodySmall)
                                    Text("Close sensitive apps first. Disconnect VPN and release the local Smart Kill Switch guard if it is still active. Search for an installed app, enable its selection switch, and keep Foreground-only Internet and Block Internet When Screen Is Off enabled. Location Permission Check reports grants; Require VPN Connection is mandatory. Tap Save guard settings, confirm, then connect a supported full-tunnel profile.")
                                    Text("4. Check location and VPN lockdown",fontWeight=FontWeight.SemiBold)
                                    Text("Use Open app permission settings to deny Location manually if desired. SecureTunnel cannot revoke another app's location grants. In Android VPN settings, enable Always-on VPN and Block connections without VPN for protection when the VPN service stops. System lockdown may block bypass apps; do not turn it off merely to make a test pass.")
                                    OutlinedButton(onClick={startActivity(Intent(Settings.ACTION_VPN_SETTINGS))},modifier=Modifier.fillMaxWidth()){Text("Open VPN settings")}
                                    HorizontalDivider()
                                    Text("5. Test without a sensitive account",fontWeight=FontWeight.SemiBold)
                                    Text("Use a separate ordinary app, for example Samsung Internet or Firefox, not your banking app, messaging account or primary AI app. Initially select only the test app. Keep an unselected browser as a control. Connect VPN and confirm Packet gate: Attached in Diagnostics. In the selected browser, start a long download of a non-sensitive test file from a trusted source, with no login.")
                                    Text("Press Home while the transfer is active, wait briefly, and open the unselected browser to check it still loads pages. Repeat with Recents, the notification shade, another app and screen lock. Reopen the selected browser and check that a fresh request can succeed. Downloads handled by Android's system Download Manager or another UID do not prove the selected app's network path.")
                                    Text("Repeat on Wi-Fi and mobile data, including switching between them, and with both supported VPN engines. Do not assume a cached page, paused download or continued server-side operation proves blocking or leakage.")
                                    Text("6. Read Diagnostics",fontWeight=FontWeight.SemiBold)
                                    Text("Expand Privacy Guard Diagnostics below. Compare Known selected-UID deny decisions, Blocked packets, Last observed foreground exit and Observed exit → first denied packet before and after the test. An attached gate and positive counters support the test but do not certify zero leaks. If counters stay at zero, no attributable packets may have been attempted. Reliable validation requires a controlled endpoint and real device traffic observations.",style=MaterialTheme.typography.bodySmall)
                                    Text("Experimental protection: do not rely on this build for sensitive applications until validated. Unknown traffic may affect other apps. No full-stop guarantee without Android Lockdown.",color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall)
                                    TextButton(onClick={diagnostics=true}){Text("Enable diagnostics below")}
                                }
                            }
                        }
                    }
                    item{
                        OutlinedTextField(query,{query=it},label={Text("Search installed apps")},singleLine=true,modifier=Modifier.fillMaxWidth())
                        Row(verticalAlignment=Alignment.CenterVertically){Text("${draft.size} selected",Modifier.weight(1f));Text("Selected only");Switch(onlySelected,{onlySelected=it})}
                        if(loading)LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    items(shown,key={it.pkg}){a->
                        val rule=draft.firstOrNull{it.pkg==a.pkg}
                        val old=saved.firstOrNull{it.pkg==a.pkg}
                        val editable=Build.VERSION.SDK_INT>=29&&stopped&&!busy&&PrivacyGuard.selectable(this@PrivacyGuardActivity,a.pkg,a.uid)
                        ElevatedCard(Modifier.fillMaxWidth()){
                            Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
                                Row(verticalAlignment=Alignment.CenterVertically){
                                    Column(Modifier.weight(1f)){Text(a.label,fontWeight=FontWeight.SemiBold);Text(a.pkg,style=MaterialTheme.typography.bodySmall)}
                                    Switch(rule!=null,{on->if(on)change(PrivacyRule(a.pkg))else draft=draft.filterNot{it.pkg==a.pkg}},enabled=editable)
                                }
                                if(!PrivacyGuard.selectable(this@PrivacyGuardActivity,a.pkg,a.uid))Text("System or SecureTunnel UID cannot be selected.",style=MaterialTheme.typography.bodySmall)
                                if(rule!=null){
                                    Row(verticalAlignment=Alignment.CenterVertically){Text("Foreground-only Internet",Modifier.weight(1f));Switch(rule.foreground,{change(rule.copy(foreground=it))},enabled=editable)}
                                    Row(verticalAlignment=Alignment.CenterVertically){Text("Block Internet When Screen Is Off",Modifier.weight(1f));Switch(rule.screenOff||rule.foreground,{change(rule.copy(screenOff=it))},enabled=editable&&!rule.foreground)}
                                    Row(verticalAlignment=Alignment.CenterVertically){Text("Require VPN Connection",Modifier.weight(1f));Switch(true,{},enabled=false)}
                                    Row(verticalAlignment=Alignment.CenterVertically){Text("Location Permission Check",Modifier.weight(1f));Switch(rule.location,{change(rule.copy(location=it))},enabled=editable)}
                                    Text("Live Protection Status",fontWeight=FontWeight.SemiBold)
                                    val live=remember(tick,old,rule,vpn,routes){if(old!=rule)"Pending save" else PrivacyGuard.appStatus(this@PrivacyGuardActivity,rule,routes[a.pkg]?:-1,vpn)}
                                    Text(live,color=MaterialTheme.colorScheme.primary)
                                    if(rule.location){
                                        for((k,v) in locationRows(a.pkg))Text("$k: $v",style=MaterialTheme.typography.bodySmall)
                                        if(permission(a.pkg,Manifest.permission.ACCESS_FINE_LOCATION)||permission(a.pkg,Manifest.permission.ACCESS_COARSE_LOCATION)||permission(a.pkg,Manifest.permission.ACCESS_BACKGROUND_LOCATION))Text("Warning: location permission granted",color=MaterialTheme.colorScheme.error)
                                        Text("Android does not let a normal VPN revoke another app's permissions or prevent all Wi-Fi/Bluetooth location inference. Review the app permissions manually.",style=MaterialTheme.typography.bodySmall)
                                        OutlinedButton(onClick={appSettings(a.pkg)},modifier=Modifier.fillMaxWidth()){Text("Open app permission settings")}
                                    }
                                }
                            }
                        }
                    }
                    val missing=draft.filter{r->apps.none{it.pkg==r.pkg}}
                    if(!loading)items(missing,key={ "missing:"+it.pkg }){r->
                        ElevatedCard(Modifier.fillMaxWidth()){
                            Row(Modifier.padding(12.dp),verticalAlignment=Alignment.CenterVertically){Text(r.pkg+" · unavailable",Modifier.weight(1f));TextButton(enabled=stopped&&!busy,onClick={draft=draft.filterNot{it.pkg==r.pkg}}){Text("Remove")}}
                        }
                    }
                    item{
                        OutlinedButton(onClick={diagnostics=!diagnostics},modifier=Modifier.fillMaxWidth()){Text(if(diagnostics)"Hide Privacy Guard Diagnostics" else "Privacy Guard Diagnostics")}
                        if(diagnostics){
                            val stats=remember(tick){PrivacyGuard.stats()}
                            Text("VPN: "+if(vpn)"Connected" else "Disconnected")
                            Text("Packet gate: "+if(PrivacyGuard.isReady())"Attached" else "Unavailable")
                            Text("Passed packets: ${stats.optLong("passed_packets")}")
                            Text("Blocked packets: ${stats.optLong("blocked_packets")}")
                            Text("Unknown / malformed: ${stats.optLong("unknown_packets")}")
                            Text("Closed compatible associations: ${stats.optLong("closed_associations")}")
                            Text("Native WireGuard blocks packet data; Android sockets can remain open until timeout. Counters do not include traffic outside the VPN or delegated app requests.",style=MaterialTheme.typography.bodySmall)
                            for(r in saved){
                                HorizontalDivider(Modifier.padding(vertical=8.dp))
                                Text(apps.firstOrNull{it.pkg==r.pkg}?.label?:r.pkg,fontWeight=FontWeight.Bold)
                                for((k,v) in PrivacyGuard.diagnostics(this@PrivacyGuardActivity,r.pkg))Text("$k: $v",style=MaterialTheme.typography.bodySmall)
                            }
                            Text("Delay is measured from an observed focus change to a denied packet, not from the actual physical gesture. No network probes are sent by this diagnostics view.",style=MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                if(message.isNotBlank())Text(message,color=MaterialTheme.colorScheme.primary,style=MaterialTheme.typography.bodySmall)
                Button(onClick={confirm=true},enabled=changed&&stopped&&!busy&&!loading,modifier=Modifier.fillMaxWidth().padding(vertical=8.dp)){Text("Save guard settings")}
            }
        }
        if(confirm)AlertDialog(onDismissRequest={confirm=false},title={Text("Apply App Privacy Guard?")},text={Text("Selected apps and shared UIDs are forced into VPN. Unknown packets and ambiguous system traffic are denied when necessary, which may affect unrelated apps. Android Lockdown is required for protection if SecureTunnel stops. Save and connect to activate.")},confirmButton={TextButton(onClick={confirm=false;apply()}){Text("Save")}},dismissButton={TextButton(onClick={confirm=false}){Text("Cancel")}})
    }
}
