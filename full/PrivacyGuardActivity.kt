package io.nekohasekai.sfa.secure

import androidx.compose.foundation.verticalScroll

import android.Manifest
import android.content.Intent
import android.content.ComponentName
import android.content.pm.PackageManager
import android.content.pm.ApplicationInfo
import io.nekohasekai.sfa.vendor.PackageQueryManager
import kotlinx.coroutines.CancellationException
import android.location.LocationManager
import android.net.Uri
import android.os.Bundle
import android.os.Build
import androidx.core.location.LocationManagerCompat
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import kotlinx.coroutines.NonCancellable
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

private data class GuardApp(val pkg:String,val label:String,val uid:Int,val ordinary:Boolean,val internet:Boolean,val enabled:Boolean)
private fun guardSearchKey(s:String)=s.lowercase(java.util.Locale.ROOT).replace('ي','ی').replace('ى','ی').replace('ك','ک').replace(Regex("[\\s\\p{M}\\u200C\\u200D_-]+"),"")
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
    // A configured switch is not proof of a bound service. Only the callback
    // maintained by PrivacyFocusService can authorize foreground traffic.
    private fun detectorConfigured(): Boolean? = runCatching {
        val expected = ComponentName(this, PrivacyFocusService::class.java)
        Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            ?.splitToSequence(':')?.any { ComponentName.unflattenFromString(it) == expected }
    }.getOrNull()
    private fun appSettings(pkg:String)=startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:"+pkg)))
    @OptIn(ExperimentalMaterial3Api::class)
    @Composable private fun Screen(){
        val scope=rememberCoroutineScope()
        var saved by remember{mutableStateOf(PrivacyGuard.rules(this@PrivacyGuardActivity))}
        val draftSaver = remember {
            androidx.compose.runtime.saveable.Saver<List<PrivacyRule>, String>(
                save = { PrivacyGuard.encodeRules(it) },
                restore = { raw -> runCatching { PrivacyGuard.decodeInstalledRules(this@PrivacyGuardActivity,raw) }.getOrNull() }
            )
        }
        var draft by androidx.compose.runtime.saveable.rememberSaveable(stateSaver=draftSaver){mutableStateOf(saved)}
        var apps by remember{mutableStateOf<List<GuardApp>>(emptyList())}
        var query by remember{mutableStateOf("")}
        var onlySelected by remember{mutableStateOf(false)}
        var busy by remember{mutableStateOf(false)}
        var loading by remember{mutableStateOf(true)}
        var failed by remember{mutableStateOf(false)}
        var refreshApps by remember{mutableIntStateOf(0)}
        var showAll by remember{mutableStateOf(false)}
        var showSetup by remember{mutableStateOf(false)}
        var confirm by remember{mutableStateOf(false)}
        var setupNeeded by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
        var returned by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
        var message by remember{mutableStateOf("")}
        var vpnStatus by remember{mutableStateOf<Int?>(null)}
        var flags by remember{mutableIntStateOf(-1)}
        var routes by remember{mutableStateOf<Map<String,Int>>(emptyMap())}
        var observing by remember { mutableStateOf(false) }
        val detector by PrivacyGuard.detectorState.collectAsState()
        var configured by remember { mutableStateOf(detectorConfigured()) }
        val detectorStatus = when {
            detector -> "Foreground detector connected"
            configured == true -> "Accessibility enabled · detector disconnected"
            configured == false -> "SecureTunnel Accessibility is off"
            else -> "Foreground detector disconnected"
        }
        fun refreshDetector() {
            configured = detectorConfigured()
        }
        fun openAccessibility() {
            returned = true
            runCatching { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                .onFailure { message = "Open Android Settings → Accessibility → Installed apps." }
        }
        var tick by remember{mutableIntStateOf(0)}
        var diagnostics by remember{mutableStateOf(false)}
        var showGuide by remember{mutableStateOf(false)}
        val owner=androidx.lifecycle.compose.LocalLifecycleOwner.current
        DisposableEffect(owner){
            val observer=androidx.lifecycle.LifecycleEventObserver{_,event->
                when (event) {
                    androidx.lifecycle.Lifecycle.Event.ON_RESUME -> { observing=true; refreshDetector(); refreshApps++ }
                    androidx.lifecycle.Lifecycle.Event.ON_PAUSE -> observing=false
                    else -> Unit
                }
            }
            owner.lifecycle.addObserver(observer)
            onDispose{owner.lifecycle.removeObserver(observer)}
        }
        LaunchedEffect(refreshApps){
            loading=true;failed=false
            try{
                apps=withContext(Dispatchers.IO){
                    // Match Split Tunneling's package enumeration, not only
                    // getInstalledApplications. Include direct PM results too.
                    val pm=packageManager
                    val packages=PackageQueryManager.getInstalledPackages(PackageManager.GET_PERMISSIONS)
                    val infos=packages.mapNotNull{it.applicationInfo}.associateBy{it.packageName}.toMutableMap()
                    @Suppress("DEPRECATION")
                    // Prefer the current user's direct PackageManager metadata over cached/vendor records.
                    pm.getInstalledApplications(0).forEach{infos[it.packageName]=it}
                    infos.values.filter{it.packageName!=packageName}.map{a->
                        val launchable=runCatching{pm.getLaunchIntentForPackage(a.packageName)!=null}.getOrDefault(false)
                        val ordinary=a.flags and ApplicationInfo.FLAG_SYSTEM==0||launchable
                        GuardApp(a.packageName,runCatching{pm.getApplicationLabel(a).toString()}.getOrDefault(a.packageName),a.uid,ordinary,
                            pm.checkPermission(Manifest.permission.INTERNET,a.packageName)==PackageManager.PERMISSION_GRANTED,a.enabled)
                    }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER){it.label})
                }
            }catch(e:CancellationException){throw e}
            catch(e:Exception){failed=true}
            finally{loading=false}
        }
        LaunchedEffect(detector) { refreshDetector() }
        LaunchedEffect(saved,observing,diagnostics){
            while(observing){
                vpnStatus=QuickRouting.serviceStatus(this@PrivacyGuardActivity)
                flags=QuickRouting.protection(this@PrivacyGuardActivity)
                routes=if(vpnStatus==Status.Started.ordinal)QuickRouting.actualRoutes(this@PrivacyGuardActivity,saved.map{it.pkg}.toSet()) else emptyMap()
                tick++;delay(if (diagnostics) 1000L else 3000L)
            }
        }
        val vpn=vpnStatus==Status.Started.ordinal
        val paused=vpnStatus==Status.Stopped.ordinal&&flags>=0&&flags and 4!=0
        val stopped=vpnStatus==null||vpnStatus==Status.Stopped.ordinal
        val canEdit=(stopped||vpn)&&!busy&&!loading&&!failed
        BackHandler(enabled=busy){ /* The service owns the in-flight transaction. */ }
        val changed=saved!=draft
        val selected=draft.map{it.pkg}.toSet()
        val shown=remember(apps,query,showAll,onlySelected,selected){
            val key=guardSearchKey(query)
            apps.filter{a->
                val chosen=a.pkg in selected
                val eligible=PrivacyGuard.selectable(this@PrivacyGuardActivity,a.pkg,a.uid)
                (!onlySelected||chosen)&&(chosen||showAll||(eligible&&(a.ordinary||key.isNotBlank())))&&
                    (key.isBlank()||guardSearchKey(a.label).contains(key)||guardSearchKey(a.pkg).contains(key))
            }.sortedWith(compareByDescending<GuardApp>{it.pkg in selected}.thenByDescending{it.ordinary}.thenBy(String.CASE_INSENSITIVE_ORDER){it.label})
        }
        fun change(rule: PrivacyRule) {
            val adding = rule.foreground && draft.none { it.pkg == rule.pkg && it.foreground }
            draft=(draft.filterNot{it.pkg==rule.pkg}+rule).sortedBy{it.pkg}
            if (adding && !PrivacyGuard.detectorConnected()) setupNeeded = true
        }
        fun needsDetectorForNewRules() = draft.any { next ->
            next.foreground && saved.none { it.pkg == next.pkg && it.foreground }
        } && !PrivacyGuard.detectorConnected()
        fun apply(){
            if (needsDetectorForNewRules()) {
                setupNeeded = true
                message = "Foreground detector unavailable. Enable it before adding foreground-only rules."
                return
            }
            busy=true;message=""
            scope.launch{
                try{
                    QuickRouting.lock.withLock{
                      withContext(NonCancellable){
                        val status=QuickRouting.serviceStatus(this@PrivacyGuardActivity)
                        val protection=QuickRouting.protection(this@PrivacyGuardActivity)
                        if(status==Status.Started.ordinal){
                            val profile=QuickRouting.activeProfile(this@PrivacyGuardActivity)
                            if(profile<0L){
                                message="Active VPN profile could not be confirmed. Retry."
                                return@withContext
                            }
                            val requested=draft
                            val result=QuickRouting.saveActivePrivacyRules(this@PrivacyGuardActivity,profile,requested)
                            // A failed reload can leave the requested rules saved
                            // while the network is safely paused. Never claim active.
                            saved=PrivacyGuard.rules(this@PrivacyGuardActivity)
                            if(saved==requested)draft=saved
                            message=if(result=="OK"&&saved==requested)
                                "Saved and applied to the active VPN."
                            else if(result=="OK")"Saved rules changed; review the list and retry."
                            else result?:"VPN service did not confirm the change. Review the saved rules and connection."
                            return@withContext
                        }
                        if(status!=null&&status!=Status.Stopped.ordinal){
                            message="VPN is changing state. Retry when connected or disconnected."
                            return@withContext
                        }
                        if(protection>=0&&protection and 4!=0){
                            val result=QuickRouting.savePausedPrivacyRules(this@PrivacyGuardActivity,draft)
                            if(result=="OK"){
                                saved=draft
                                message="Saved with local guard active. Reconnect to activate foreground filtering. Removed apps may remain blocked until reconnect."
                            }else message=result?:"Local guard could not be reached. No protection change confirmed."
                            return@withContext
                        }
                        if(status!=null&&protection<0){
                            message="VPN protection state is unknown. Refresh and retry."
                            return@withContext
                        }
                        val ok=withContext(Dispatchers.IO){PrivacyGuard.save(this@PrivacyGuardActivity,draft)}
                        if(ok){saved=draft;message="Saved. Connect SecureTunnel to activate the packet gate."}
                        else message="Could not save settings."
                      }
                    }
                }finally{busy=false}
            }
        }
        Scaffold(topBar={TopAppBar(title={Text("App Privacy Guard")},navigationIcon={TextButton(enabled=!busy,onClick={finish()}){Text("Back")}})}){pad->
            Column(Modifier.fillMaxSize().padding(pad).padding(horizontal=14.dp)){
                // Keep search and result controls visible above the scrolling app list.
                OutlinedTextField(query,{query=it},label={Text("Search installed apps")},singleLine=true,modifier=Modifier.fillMaxWidth())
                Row(verticalAlignment=Alignment.CenterVertically){
                    Text("${draft.size} selected · ${shown.size} shown",Modifier.weight(1f),style=MaterialTheme.typography.bodySmall)
                    TextButton(onClick={refreshDetector();refreshApps++},enabled=!loading){Text("Rescan")}
                    TextButton(onClick={showAll=!showAll}){Text(if(showAll)"Hide system" else "Show all")}
                }
                Row(verticalAlignment=Alignment.CenterVertically){
                    Text(if(onlySelected)"Selected apps" else "Installed apps",Modifier.weight(1f),fontWeight=FontWeight.Medium)
                    Text("Selected only",style=MaterialTheme.typography.bodySmall);Switch(onlySelected,{onlySelected=it})
                }
                if(paused){
                    Text("Local guard active · selections can be saved without releasing protection.",color=MaterialTheme.colorScheme.primary,style=MaterialTheme.typography.bodySmall)
                }else if(vpn){
                    Text("VPN connected · Save applies changes with a protected tunnel reload.",color=MaterialTheme.colorScheme.primary,style=MaterialTheme.typography.bodySmall)
                }else if(!stopped){
                    Text("VPN is changing state. Wait for a stable connection.",color=MaterialTheme.colorScheme.onSurfaceVariant,style=MaterialTheme.typography.bodySmall)
                }
                if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
                if(loading)LinearProgressIndicator(Modifier.fillMaxWidth())
                if(failed)Text("App list could not be refreshed. Tap Rescan.",color=MaterialTheme.colorScheme.error)
                LazyColumn(Modifier.weight(1f),contentPadding=PaddingValues(vertical=8.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                    item{
                        ElevatedCard(Modifier.fillMaxWidth()){
                            Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
                                Row(verticalAlignment=Alignment.CenterVertically){
                                    Text(detectorStatus,Modifier.weight(1f),style=MaterialTheme.typography.bodyMedium,
                                        color=if(!detector && saved.any { it.foreground }) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                                        fontWeight=FontWeight.Medium)
                                    TextButton(onClick={showSetup=!showSetup}){Text(if(showSetup)"Hide" else "Setup")}
                                }
                                if (!detector && saved.any { it.foreground }) {
                                    Text("Foreground-only apps stay blocked even when open until detection reconnects.", color=MaterialTheme.colorScheme.error)
                                    TextButton(onClick={setupNeeded=true}) { Text("Fix foreground access") }
                                }
                                if(flags<0||flags and 2==0)Text("System lockdown not confirmed",color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall)
                                if(showSetup){
                                Text("Foreground-only Internet",style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.Bold)
                                Text("Selected apps are forced into the current VPN. Only the focused application can send and receive attributable traffic; Recents, the notification shade and unknown windows block access. Guarded UID packets are dropped in both directions. No root.")
                                Text(detectorStatus,fontWeight=FontWeight.Medium)
                                OutlinedButton(onClick={openAccessibility()},modifier=Modifier.fillMaxWidth()){Text("Enable foreground detection")}
                                Text("Enable SecureTunnel Privacy Guard in Accessibility. Only focused package identity is read; no text, typing, notifications, UI actions or remote reporting.",style=MaterialTheme.typography.bodySmall)
                                Text(if(flags>=0&&flags and 2!=0)"Android Lockdown enabled · Bypass may be blocked" else "System Lockdown not confirmed. If VPN stops, per-app protection cannot be guaranteed.",color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall)
                                OutlinedButton(onClick={startActivity(Intent(Settings.ACTION_VPN_SETTINGS))},modifier=Modifier.fillMaxWidth()){Text("Always-on VPN / Lockdown")}
                                Text("Strict filtering can also interrupt unidentifiable traffic, shared system DNS, fragments and other non-TCP/UDP packets. Android cannot attribute all delegated requests or guarantee selective lockdown. Only supported full-tunnel profiles can be used in Guard mode. Device security tests are still required.",style=MaterialTheme.typography.bodySmall)
                                if(Build.VERSION.SDK_INT<29)Text("Protection Unavailable · requires Android 10 or later",color=MaterialTheme.colorScheme.error)
                                if(!stopped&&!vpn)Text("VPN state is changing. Wait before saving.",color=MaterialTheme.colorScheme.error)
                                }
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
                                    OutlinedButton(onClick={openAccessibility()},modifier=Modifier.fillMaxWidth()){Text("Open Accessibility")}
                                    Text("2. If Android denies access",fontWeight=FontWeight.SemiBold)
                                    Text("On Android 13 and later, sideloaded APKs can have Restricted Settings. On Samsung, open Settings > Apps > SecureTunnel, tap the three-dot menu in App info, choose Allow restricted settings if available, and confirm with your device credentials. Then return to Accessibility and enable the main switch.")
                                    Text("If the menu is missing or your device administrator blocks access, do not disable device security or uninstall the app. Foreground-only Internet cannot operate until the detector is available.",style=MaterialTheme.typography.bodySmall)
                                    OutlinedButton(onClick={appSettings(packageName)},modifier=Modifier.fillMaxWidth()){Text("Open SecureTunnel app info")}
                                    Text("3. Choose apps and save",fontWeight=FontWeight.SemiBold)
                                    Text("Uninstalled apps are removed from the saved list when a new VPN session is prepared, after Android confirms they are absent. If you reinstall an app, select it again before using it. Other selected apps are retained.",style=MaterialTheme.typography.bodySmall)
                                    Text("Keep Smart Kill Switch enabled. You can edit selections while connected, disconnected, or locally guarded. During a connected save, a temporary drop-only VPN may briefly interrupt other apps, including bypass apps. Do not rely on any app until the save and VPN state are confirmed. Search for an installed app, enable its selection switch, and keep Foreground-only Internet and Block Internet When Screen Is Off enabled. Location Permission Check reports grants; Require VPN Connection is mandatory. Tap Save guard settings and confirm. If connected, the active profile reloads automatically; otherwise connect a supported full-tunnel profile.")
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
                    if(!loading&&!failed&&shown.isEmpty())item{
                        Text("No matching apps. Clear search, turn off Selected only, or tap Show all.",style=MaterialTheme.typography.bodyMedium,modifier=Modifier.padding(12.dp))
                    }
                    items(shown,key={it.pkg}){a->
                        val rule=draft.firstOrNull{it.pkg==a.pkg}
                        val old=saved.firstOrNull{it.pkg==a.pkg}
                        // INTERNET and enabled status are informational. A valid installed UID can
                        // be guarded before the app is enabled or starts a network connection.
                        val eligible=PrivacyGuard.selectable(this@PrivacyGuardActivity,a.pkg,a.uid)
                        val editable=Build.VERSION.SDK_INT>=29&&canEdit&&(eligible||rule!=null)
                        ElevatedCard(Modifier.fillMaxWidth()){
                            Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
                                Row(verticalAlignment=Alignment.CenterVertically){
                                    Column(Modifier.weight(1f)){Text(a.label,fontWeight=FontWeight.SemiBold);Text(a.pkg,style=MaterialTheme.typography.bodySmall)}
                                    Switch(rule!=null,{on->if(on)change(PrivacyRule(a.pkg))else draft=draft.filterNot{it.pkg==a.pkg}},enabled=editable)
                                }
                                if(!eligible)Text("Cannot select: system, invalid or SecureTunnel UID (${a.uid}).",color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall)
                                else{
                                    if(!a.enabled)Text("Android reports this app disabled. You can still save its protection rule.",style=MaterialTheme.typography.bodySmall)
                                    if(!a.internet)Text("Internet permission not reported as granted. Selection is still allowed; network traffic is checked by UID.",style=MaterialTheme.typography.bodySmall)
                                }
                                if(!eligible||!a.enabled||!a.internet)TextButton(onClick={appSettings(a.pkg)}){Text("App info")}
                                if(rule!=null){
                                    Row(verticalAlignment=Alignment.CenterVertically){Text("Foreground-only Internet",Modifier.weight(1f));Switch(rule.foreground,{change(rule.copy(foreground=it))},enabled=editable)}
                                    Row(verticalAlignment=Alignment.CenterVertically){Text("Block Internet When Screen Is Off",Modifier.weight(1f));Switch(rule.screenOff||rule.foreground,{change(rule.copy(screenOff=it))},enabled=editable&&!rule.foreground)}
                                    Row(verticalAlignment=Alignment.CenterVertically){Text("Require VPN Connection",Modifier.weight(1f));Switch(true,{},enabled=false)}
                                    Row(verticalAlignment=Alignment.CenterVertically){Text("Location Permission Check",Modifier.weight(1f));Switch(rule.location,{change(rule.copy(location=it))},enabled=editable)}
                                    Text("Live Protection Status",fontWeight=FontWeight.SemiBold)
                                    val live=remember(tick,old,rule,vpn,routes,detector){if(old!=rule)"Pending save" else PrivacyGuard.appStatus(this@PrivacyGuardActivity,rule,routes[a.pkg]?:-1,vpn)}
                                    val offline = rule.foreground && !detector
                                    Text(live, color = if (live.startsWith("Internet Allowed")) MaterialTheme.colorScheme.primary
                                        else if (offline || live.contains("Unavailable")) MaterialTheme.colorScheme.error
                                        else MaterialTheme.colorScheme.onSurfaceVariant)
                                    if (offline) {
                                        Surface(shape=MaterialTheme.shapes.medium,color=MaterialTheme.colorScheme.errorContainer) {
                                            Column(Modifier.fillMaxWidth().padding(12.dp)) {
                                                Text(detectorStatus, fontWeight=FontWeight.SemiBold)
                                                Text(if (configured == true)
                                                    "Turn SecureTunnel Privacy Guard off and back on in Android Accessibility, then return here."
                                                else "In Android Accessibility → Installed apps, turn on SecureTunnel Privacy Guard. Use the main switch. The shortcut alone is insufficient.",
                                                    style=MaterialTheme.typography.bodyMedium)
                                                Text("Location permission is unrelated. Switching off foreground-only access and saving allows background traffic while unlocked.",
                                                    style=MaterialTheme.typography.bodySmall)
                                                Button(onClick={setupNeeded=true},modifier=Modifier.fillMaxWidth()){Text("Fix foreground access")}
                                                TextButton(onClick={refreshDetector(); message = if(detector) "Foreground detector connected" else "Still disconnected. Check the main Accessibility switch."}) { Text("Check again") }
                                            }
                                        }
                                    }
                                    if (old == rule && vpn && rule.foreground) {
                                        Text("Opening this screen moves the other app to the background. Check the last session below.", style=MaterialTheme.typography.bodySmall)
                                        val evidence = remember(tick, a.pkg) { PrivacyGuard.diagnostics(this@PrivacyGuardActivity, a.pkg) }
                                        for ((label, value) in evidence.take(5)) Text("$label: $value", style=MaterialTheme.typography.bodySmall)
                                    }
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
                    if(!loading&&!failed)items(missing,key={ "missing:"+it.pkg }){r->
                        ElevatedCard(Modifier.fillMaxWidth()){
                            Row(Modifier.padding(12.dp),verticalAlignment=Alignment.CenterVertically){Text(r.pkg+" · unavailable",Modifier.weight(1f));TextButton(enabled=canEdit,onClick={draft=draft.filterNot{it.pkg==r.pkg}}){Text("Remove")}}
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
                            Text("Session totals across all apps",fontWeight=FontWeight.Bold)
                            for ((label, count) in PrivacyGuard.sessionCounters()) Text("$label: $count")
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
                Button(onClick={confirm=true},enabled=changed&&canEdit,modifier=Modifier.fillMaxWidth().padding(vertical=8.dp)){Text(if(busy)"Applying…" else "Save guard settings")}
            }
        }
        if (setupNeeded || (confirm && needsDetectorForNewRules())) AlertDialog(
            onDismissRequest = { setupNeeded=false; confirm=false },
            title = { Text(if (detector) "Foreground detection ready" else "Enable foreground detection first") },
            text = {
                Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (detector) {
                        Text(if (changed) "Connected. Review your selection and save to apply it." else "Connected. Open the protected app to test it.")
                    } else {
                        Text(detectorStatus, color=MaterialTheme.colorScheme.error)
                        Text("Existing foreground-only apps stay blocked until connected. New rules are pending. Location access is unrelated.")
                        Text("1. In Accessibility → Installed apps, open SecureTunnel Privacy Guard and turn on the main switch. The shortcut is optional.")
                        if (configured == true) Text("Already on? Check the main switch and reconnect the service if necessary.")
                        if (returned || android.os.Build.VERSION.SDK_INT >= 33) {
                            Text("2. Greyed out or access denied?", fontWeight=FontWeight.Bold)
                            Text("Tap the disabled entry once. Open App info → ⋮ → Allow restricted settings if available. Then repeat step 1. Only grant Accessibility to a trusted build. It can access screen content.")
                            OutlinedButton(onClick={appSettings(packageName)},modifier=Modifier.fillMaxWidth()){Text("Open App info")}
                        }
                        Text("You can cancel and turn off Foreground-only Internet. Saving that change permits background traffic while unlocked.",style=MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                if (detector) TextButton(onClick={setupNeeded=false;confirm=false}) { Text("Continue") }
                else TextButton(onClick={setupNeeded=true;confirm=false;openAccessibility()}){Text("Open Accessibility")}
            },
            dismissButton = { if (!detector) TextButton(onClick = { setupNeeded=false;confirm=false }) { Text("Cancel") } }
        )
        else if(confirm)AlertDialog(onDismissRequest={confirm=false},title={Text("Apply App Privacy Guard?")},text={Text("Selected apps and shared UIDs are forced into VPN. Unknown packets and ambiguous system traffic are denied when necessary, which may affect unrelated apps. Android Lockdown is required for protection if SecureTunnel stops. A connected save briefly blocks all network apps while rebuilding the VPN, including bypass apps. If reload fails, review the connection status before use. If a local guard is active, it remains active; removed apps may stay blocked until reconnect.")},confirmButton={TextButton(onClick={confirm=false;apply()}){Text("Save")}},dismissButton={TextButton(onClick={confirm=false}){Text("Cancel")}})
    }
}
