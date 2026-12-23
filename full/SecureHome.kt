package io.nekohasekai.sfa.secure

import androidx.activity.compose.BackHandler
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.AltRoute
import androidx.compose.material.icons.automirrored.filled.FactCheck
import androidx.compose.material.icons.filled.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.saveable.rememberSaveable
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.BroadcastReceiver
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import io.nekohasekai.libbox.Libbox
import io.nekohasekai.sfa.compose.screen.dashboard.DashboardViewModel
import io.nekohasekai.sfa.compose.screen.dashboard.groups.GroupsViewModel
import io.nekohasekai.sfa.compose.topbar.LocalScaffoldPadding
import io.nekohasekai.sfa.compose.topbar.OverrideTopBar
import io.nekohasekai.sfa.constant.Status
import io.nekohasekai.sfa.database.ProfileManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.json.JSONArray
import java.io.File
import android.util.AtomicFile

private data class ProxyRow(val tag:String,val protocol:String,val delay:Int=0)
private data class LocalProxies(val group:String="",val selected:String="",val rows:List<ProxyRow> = emptyList())

private fun displayTag(tag:String):String = when(tag) {
    "Auto • Best server" -> "Lowest"
    "Balance • Round robin" -> "Balance"
    else -> tag
}

private fun protocol(o:JSONObject):String {
    val type=if(o.optString("type")=="wireguard"&&o.has("amnezia"))"AMNEZIAWG" else o.optString("type").uppercase()
    val transport=o.optJSONObject("transport")?.optString("type")?.uppercase().orEmpty()
    val tls=o.optJSONObject("tls")
    val sec=if(tls?.optJSONObject("reality")?.optBoolean("enabled")==true) "REALITY" else if(tls?.optBoolean("enabled")==true) "TLS" else ""
    return listOf(type,transport,sec).filter{it.isNotBlank()}.joinToString(" · ")
}

private suspend fun localProxies(id:Long, upgrade:Boolean):LocalProxies=withContext(Dispatchers.IO) {
    if(id<0) return@withContext LocalProxies()
    val p=ProfileManager.get(id) ?: return@withContext LocalProxies()
    val file=File(p.typed.path)
    if(!file.isFile) return@withContext LocalProxies()
    val config=JSONObject(file.readText())
    val arr=config.optJSONArray("outbounds") ?: return@withContext LocalProxies()
    val all=(0 until arr.length()).mapNotNull{arr.optJSONObject(it)}
    val byTag=all.associateBy{it.optString("tag")}
    val selector=byTag["Select server"]?.takeIf{it.optString("type")=="selector"} ?: all.firstOrNull{it.optString("type")=="selector"} ?: return@withContext LocalProxies()
    val lowest=byTag["Auto • Best server"]
    if(upgrade && selector.optString("tag")=="Select server" && lowest?.optString("type")=="urltest" && !byTag.containsKey("Balance • Round robin")) {
        val members=lowest.optJSONArray("outbounds")
        if(members!=null && members.length()>0) {
            val balance=JSONObject(lowest.toString()).put("tag","Balance • Round robin").put("strategy","round-robin")
            arr.put(balance)
            val old=selector.getJSONArray("outbounds")
            val updated=JSONArray().put(old.getString(0)).put("Balance • Round robin")
            for(i in 1 until old.length()) updated.put(old.getString(i))
            selector.put("outbounds",updated)
            val text=config.toString(2)
            Libbox.checkConfig(text)
            val atomic=AtomicFile(file);val stream=atomic.startWrite()
            try {stream.write(text.toByteArray(Charsets.UTF_8));atomic.finishWrite(stream)} catch(e:Exception){atomic.failWrite(stream);throw e}
        }
    }
    val eps=config.optJSONArray("endpoints")?:JSONArray()
    val finalMap=((0 until arr.length()).mapNotNull{arr.optJSONObject(it)}+(0 until eps.length()).mapNotNull{eps.optJSONObject(it)}).associateBy{it.optString("tag")}
    val members=selector.optJSONArray("outbounds") ?: return@withContext LocalProxies()
    val rows=(0 until members.length()).map{ i ->
        val tag=members.getString(i)
        ProxyRow(tag,when(tag) {
            "Auto • Best server" -> "Lowest latency · automatic"
            "Balance • Round robin" -> "Healthy servers · round robin"
            else -> finalMap[tag]?.let(::protocol).orEmpty()
        })
    }
    LocalProxies(selector.optString("tag"),selector.optString("default").ifBlank{rows.firstOrNull()?.tag.orEmpty()},rows)
}

private suspend fun selectOffline(id:Long,group:String,tag:String)=withContext(Dispatchers.IO) {
    val p=ProfileManager.get(id) ?: error("No profile")
    val file=File(p.typed.path); val j=JSONObject(file.readText());val a=j.getJSONArray("outbounds")
    val o=(0 until a.length()).map{a.getJSONObject(it)}.first{it.optString("tag")==group&&it.optString("type")=="selector"}
    val members=o.getJSONArray("outbounds")
    require((0 until members.length()).any{members.getString(it)==tag})
    o.put("default",tag)
    val raw=j.toString(2); Libbox.checkConfig(raw)
    val atomic=AtomicFile(file); val stream=atomic.startWrite()
    try {stream.write(raw.toByteArray(Charsets.UTF_8));atomic.finishWrite(stream)}catch(e:Exception){atomic.failWrite(stream);throw e}
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SecureHome(status:Status, dashboard:DashboardViewModel) {
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    val ui by dashboard.uiState.collectAsState()
    val groupsVm:GroupsViewModel=viewModel(key="secureHomeGroups",factory=object:ViewModelProvider.Factory {
        override fun <T:ViewModel> create(modelClass:Class<T>):T {
            @Suppress("UNCHECKED_CAST")
            return GroupsViewModel(dashboard.commandClient) as T
        }
    })
    val groupUi by groupsVm.uiState.collectAsState()
    val running=status==Status.Started
    val transition=status==Status.Starting||status==Status.Stopping
    val store=remember(ctx){SubscriptionStore(ctx)}
    var subs by remember{mutableStateOf(store.list())}
    var local by remember(ui.selectedProfileId){mutableStateOf(LocalProxies())}
    var showProfiles by rememberSaveable{mutableStateOf(false)}
    var pendingProfileDelete by remember{mutableStateOf<Pair<Long,String>?>(null)}
    var showAdd by rememberSaveable{mutableStateOf(false)}
    var showProxies by rememberSaveable{mutableStateOf(false)}
    var showEnergy by remember{mutableStateOf(false)}
    var page by rememberSaveable { mutableStateOf(HomePage.HOME) }
    BackHandler(enabled = page != HomePage.HOME) { page = page.back() }
    var guardRules by remember { mutableStateOf(PrivacyGuard.rules(ctx)) }
    val guardCount = guardRules.size
    val detectorOnline by PrivacyGuard.detectorState.collectAsState()
    val needsForeground = guardRules.any { it.foreground }
    fun openGuard() { ctx.startActivity(Intent(ctx,PrivacyGuardActivity::class.java)) }
    var energyMode by remember{mutableStateOf(EnergyPolicy.mode(ctx))}
    var busy by remember{mutableStateOf(false)}
    var message by rememberSaveable { mutableStateOf("") }
    var revision by remember{mutableIntStateOf(0)}
    var sort by remember(ui.selectedProfileId){mutableStateOf(false)}
    var loadedProfile by remember{mutableStateOf(-1L)}
    var amneziaHealth by remember{mutableStateOf(JSONObject())}
    var nativeRxRate by remember{mutableStateOf(0L)}
    var nativeTxRate by remember{mutableStateOf(0L)}
    var nativeTestRequest by remember(ui.selectedProfileId,status){mutableLongStateOf(0L)}
    var showHandoff by remember{mutableStateOf(false)}
    var localProfile by remember(ui.selectedProfileId){mutableStateOf(-1L)}
    val profileConfirmed=running&&!busy&&loadedProfile==ui.selectedProfileId&&loadedProfile>=0&&localProfile==loadedProfile
    val nativeTag=if(profileConfirmed)amneziaHealth.keys().asSequence().firstOrNull{amneziaHealth.optJSONObject(it)?.optBoolean("direct")==true&&local.rows.any{r->r.tag==it}} else null
    val liveGroup=if(profileConfirmed&&nativeTag==null) groupUi.groups.firstOrNull{g->
        g.tag==local.group&&g.selectable&&g.items.map{it.tag}.toSet()==local.rows.map{it.tag}.toSet()
    } else null
    val chosen=nativeTag ?: liveGroup?.selected ?: if (running) "" else local.selected
    val autoGroup=if(liveGroup!=null)groupUi.groups.firstOrNull{it.tag==chosen} else null
    val oneServer=local.rows.filter{it.tag !in listOf("Auto • Best server","Balance • Round robin")}.singleOrNull()
    val actual=nativeTag ?: if(profileConfirmed&&oneServer!=null)oneServer.tag else if(chosen=="Balance • Round robin") "" else autoGroup?.selected ?: chosen
    val actualAmnezia=profileConfirmed&&(nativeTag!=null||local.rows.any{it.tag==actual&&it.protocol.startsWith("AMNEZIAWG")}&&(liveGroup!=null||amneziaHealth.optJSONObject(actual)!=null))
    val directReason=amneziaHealth.optJSONObject("_engine")?.optString("reason").orEmpty()
    val singleNative=actualAmnezia&&oneServer?.tag==actual
    var nativeLatency by remember(ui.selectedProfileId,status,actual,nativeTag,revision){mutableStateOf<Int?>(null)}
    var nativeTesting by remember(ui.selectedProfileId,status,actual,nativeTag,revision){mutableStateOf(false)}
    var nativeTestStatus by remember(ui.selectedProfileId,status,actual,nativeTag,revision){mutableStateOf("Preparing VPN URL test")}
    val awgStats=if(actualAmnezia)amneziaHealth.optJSONObject(actual) else null
    val handshake=awgStats?.optLong("handshake",0L)?:0L
    val handshakeAge=if(handshake>0)(System.currentTimeMillis()/1000L-handshake).coerceAtLeast(0) else Long.MAX_VALUE
    val awgVerified=actualAmnezia&&handshakeAge<=180
    val actualDelay=if(singleNative)nativeLatency else if(profileConfirmed && liveGroup!=null && (!actualAmnezia||awgVerified) && actual.isNotBlank()) groupUi.groups.flatMap{it.items}.firstOrNull{it.tag==actual&&it.urlTestDelay>0}?.urlTestDelay else null
    val selectedSub=subs.firstOrNull{it.profileId==ui.selectedProfileId}
    LaunchedEffect(status) {
        groupsVm.updateServiceStatus(status)
        guardRules=PrivacyGuard.rules(ctx)
    }
    LaunchedEffect(ui.selectedProfileId,status,revision) {
        subs=store.list()
        localProfile=-1L
        val id=ui.selectedProfileId
        val generated = subs.firstOrNull { it.profileId == id }?.generated == true
        local = try {
            localProxies(id, status == Status.Stopped && generated)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            message = "Could not read the server list. Check the saved profile."
            LocalProxies()
        }
        localProfile=id
    }
    val owner=androidx.lifecycle.compose.LocalLifecycleOwner.current
    val foreground by io.nekohasekai.sfa.utils.AppLifecycleObserver.isForeground.collectAsState()
    val power=remember(ctx){EnergyPolicy.power(ctx)}
    var resumed by remember(owner){mutableStateOf(owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))}
    var interactive by remember{mutableStateOf(power.isInteractive)}

    DisposableEffect(owner,ctx,power){
        fun refreshPower(){ interactive=power.isInteractive }
        val observer=androidx.lifecycle.LifecycleEventObserver{_,event->
            when(event){
                Lifecycle.Event.ON_RESUME->{resumed=true;refreshPower()}
                Lifecycle.Event.ON_PAUSE,Lifecycle.Event.ON_STOP,Lifecycle.Event.ON_DESTROY->resumed=false
                else->Unit
            }
        }
        val receiver=object:BroadcastReceiver(){
            override fun onReceive(context:Context,intent:Intent){refreshPower()}
        }
        val filter=IntentFilter().apply{
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)

        }
        owner.lifecycle.addObserver(observer)
        ContextCompat.registerReceiver(ctx,receiver,filter,ContextCompat.RECEIVER_NOT_EXPORTED)
        onDispose{
            owner.lifecycle.removeObserver(observer)
            ctx.unregisterReceiver(receiver)
        }
    }
    val visible = foreground && resumed && interactive
    LaunchedEffect(status,ui.selectedProfileId,revision,busy,visible,energyMode){
        loadedProfile=-1L;amneziaHealth=JSONObject();nativeRxRate=0L;nativeTxRate=0L
        var lastTag="";var lastRx=0L;var lastTx=0L;var lastAt=0L
        if(visible&&running&&!busy)while(isActive){
            loadedProfile=QuickRouting.activeProfile(ctx)
            amneziaHealth=if(loadedProfile==ui.selectedProfileId)runCatching{JSONObject(QuickRouting.amneziaHealth(ctx))}.getOrDefault(JSONObject()) else JSONObject()
            val engine=amneziaHealth.optJSONObject("_engine")
            if(loadedProfile==ui.selectedProfileId&&loadedProfile>=0&&engine!=null){
                val generation=engine.optLong("generation",0L)
                if(generation>0L)dashboard.updateSecureEngine(generation,engine.optBoolean("direct"))
            }
            val tag=amneziaHealth.keys().asSequence().firstOrNull{amneziaHealth.optJSONObject(it)?.optBoolean("direct")==true}.orEmpty()
            val sample=amneziaHealth.optJSONObject(tag)
            val now=SystemClock.elapsedRealtime();val rx=sample?.optLong("rx")?:0L;val tx=sample?.optLong("tx")?:0L
            val elapsed=now-lastAt
            if(tag.isNotEmpty()&&tag==lastTag&&lastAt>0&&elapsed>0){
                nativeRxRate=(rx-lastRx).coerceAtLeast(0)*1000/elapsed
                nativeTxRate=(tx-lastTx).coerceAtLeast(0)*1000/elapsed
            }else{nativeRxRate=0;nativeTxRate=0}
            lastTag=tag;lastRx=rx;lastTx=tx;lastAt=now
            delay(when (energyMode) { EnergyMode.SAVER -> 8000L; EnergyMode.SMART -> 4000L; else -> 2000L })
        }
    }
    // Returning from subscription management must reload selection and metadata.
    DisposableEffect(owner) {
        val observer=androidx.lifecycle.LifecycleEventObserver { _,event ->
            if(event==androidx.lifecycle.Lifecycle.Event.ON_RESUME) { dashboard.reloadSecureProfiles(); subs=store.list(); guardRules=PrivacyGuard.rules(ctx); revision++ }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    fun task(block:suspend ()->Unit) {
        if(busy)return
        busy=true;message=""
        scope.launch {
            try {block()}
            catch(e:kotlinx.coroutines.CancellationException){throw e}
            catch(e:Exception){message="Unable to complete the action. Check the selected profile and connection, then retry."}
            finally{busy=false; revision++}
        }
    }
    fun selectVpnProfile(id:Long){
        showProfiles=false
        task{
            message=store.selectProfile(id)
            dashboard.reloadSecureProfiles()
        }
    }
    fun nativeTest(){
        if(!nativeTesting&&singleNative)nativeTestRequest=SystemClock.elapsedRealtimeNanos()
    }
    fun manager() { ctx.startActivity(Intent(ctx,SubscriptionActivity::class.java)) }
    fun openImport(mode:String) {
        showAdd=false
        ctx.startActivity(Intent(ctx,SubscriptionActivity::class.java).putExtra(SubscriptionActivity.EXTRA_IMPORT_MODE,mode))
    }
    fun pick(tag:String) {
        if (busy || transition || localProfile != ui.selectedProfileId) return
        message = ""
        if(running) {
            val g=liveGroup ?: return
            groupsVm.selectGroupItem(g.tag,tag)
        } else if(!transition) task {
            selectOffline(ui.selectedProfileId,local.group,tag)
            message = "Server saved for the next connection."
        }
    }
    OverrideTopBar {
        TopAppBar(
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (page == HomePage.HOME) {
                        Surface(shape=RoundedCornerShape(12.dp), color=Color(0xFF102650)) {
                            Icon(androidx.compose.ui.res.painterResource(io.nekohasekai.sfa.R.drawable.tunnel_mark),
                                null, tint=Color.Unspecified,modifier=Modifier.size(36.dp))
                        }
                        Spacer(Modifier.width(10.dp))
                    }
                    Text(page.title, maxLines=1,overflow=TextOverflow.Ellipsis,fontWeight=FontWeight.Bold)
                }
            },
            navigationIcon = {
                if (page != HomePage.HOME) IconButton(onClick = { page = page.back() }) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back")
                }
            },
            actions = {
                if (page == HomePage.HOME) {
                    IconButton(onClick = ::openGuard) {
                        Icon(Icons.Default.Shield, "App Privacy Guard")
                    }
                    IconButton(onClick = { showAdd = true }, enabled = !busy && !transition) {
                        Icon(Icons.Default.Add, "Add VPN profile")
                    }
                }
            }
        )
    }
    val padding = LocalScaffoldPadding.current
    val accent = MaterialTheme.colorScheme.primary
    val privacy=rememberHomePrivacy(if(running&&!profileConfirmed)Status.Starting else status,visible,ui.selectedProfileId,chosen+"|"+actual+"|"+revision)
    // A one-server native profile does not need to wait for the periodic
    // Lowest/Balance group scheduler. The first request also triggers handshake.
    LaunchedEffect(singleNative,ui.selectedProfileId,actual,nativeTag,nativeTestRequest,visible){
        if(!singleNative||!visible)return@LaunchedEffect
        val id=ui.selectedProfileId
        nativeLatency=null;nativeTesting=true;nativeTestStatus="Testing VPN Internet access…"
        try{
            delay(700)
            val result=SecureConnectionProbe.measure(ctx,id,nativeTestRequest)
            nativeLatency=result.ms;nativeTestStatus=result.status
        }finally{nativeTesting=false}
    }
    val hasSelection = ui.selectedProfileId >= 0 && ui.profiles.any { it.id == ui.selectedProfileId }
    val action = homeAction(status, busy || ui.serviceStatus != status, hasSelection, ui.profiles.isNotEmpty())
    val title = connectionTitle(status, busy, privacy.guarded, profileConfirmed,
        actualAmnezia && !awgVerified, nativeTag == null && liveGroup == null && local.rows.isNotEmpty())
    val detail = when {
        transition || busy -> ""
        running && !profileConfirmed -> "Checking the active profile…"
        singleNative -> nativeLatency?.let { "$it ms · VPN test" } ?: nativeTestStatus
        actualAmnezia && !awgVerified -> "No recent handshake"
        running -> actualDelay?.let { "$it ms · URL test" }.orEmpty()
        privacy.guarded -> "VPN server off · local blocking is on"
        privacy.physicalOnline == true -> "Direct Internet access may be available"
        else -> ""
    }
    val flags = privacy.protection
    val lockdown = if (flags < 0) privacy.lastProtection else flags
    val mismatch = running && privacy.audit?.timezone?.let {
        it.isNotBlank() && privacy.deviceZone.isNotBlank() && it != privacy.deviceZone
    } == true
    val warnings = listOfNotNull(
        "Lockdown may block bypass apps.".takeIf { privacy.splitBypass && lockdown >= 0 && lockdown and 2 != 0 },
        "Restore your saved timezone.".takeIf { !running && privacy.restoreNeeded },
        "Timezone mismatch.".takeIf { mismatch }
    )
    Column(Modifier.fillMaxSize().padding(padding), horizontalAlignment = Alignment.CenterHorizontally) {
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        key(page) {
            LazyColumn(
                Modifier.weight(1f).widthIn(max = 600.dp).fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                when (page) {
                    HomePage.HOME -> {
                        item {
                            ConnectionControl(action, title, detail, running) {
                                when (action) {
                                    HomeAction.ADD -> showAdd = true
                                    HomeAction.CHOOSE -> showProfiles = true
                                    HomeAction.CONNECT -> dashboard.toggleService()
                                    HomeAction.DISCONNECT -> ctx.startActivity(DisconnectActivity.intent(ctx))
                                    HomeAction.WAIT -> Unit
                                }
                            }
                        }
                        if (needsForeground && !detectorOnline) item {
                            Surface(onClick = ::openGuard, shape = MaterialTheme.shapes.medium,
                                color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(14.dp)) {
                                    Text("App Privacy Guard needs attention", fontWeight = FontWeight.Bold)
                                    Text(if (running) "Foreground-only apps are blocked even when open. Tap to check Accessibility."
                                        else "Foreground detection is offline. Tap to check Accessibility.",
                                        style = MaterialTheme.typography.bodyMedium)
                                }
                            }
                        }
                        if (privacy.guarded) item {
                            OutlinedButton(onClick = { privacy.releaseDialog=true }, modifier = Modifier.fillMaxWidth()) {
                                Text("Release local guard")
                            }
                        }
                        if (warnings.isNotEmpty()) item {
                            Surface(onClick = { page = HomePage.PROTECTION }, shape = MaterialTheme.shapes.medium,
                                color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth()) {
                                Text(warnings.joinToString(" ") + " View protection settings",
                                    Modifier.padding(14.dp), style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                        if (ui.profiles.isNotEmpty()) item {
                            Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp), colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surfaceContainerLow)) {
                                HomeRow(Icons.Default.FolderOpen, "Profile",
                                    ui.selectedProfileName ?: "Choose a profile", !busy && !transition) {
                                    showProfiles = true
                                }
                                if (hasSelection) {
                                    HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                                    val server = when {
                                        localProfile != ui.selectedProfileId -> "Loading…"
                                        local.rows.isEmpty() -> "Managed by profile"
                                        running && !profileConfirmed -> "Checking active profile…"
                                        running && nativeTag == null && liveGroup == null -> "Waiting for server list…"
                                        actual.isNotBlank() && actual != chosen -> displayTag(chosen) + " · " + displayTag(actual)
                                        else -> displayTag(chosen).ifBlank { "Choose server" }
                                    }
                                    HomeRow(Icons.Default.Public, "Server", server, !busy && !transition) {
                                        showProxies = true
                                    }
                                }
                            }
                        }
                        if (profileConfirmed) item {
                            TrafficRates(
                                if (nativeTag != null) Libbox.formatBytes(nativeRxRate) + "/s" else ui.downlink,
                                if (nativeTag != null) Libbox.formatBytes(nativeTxRate) + "/s" else ui.uplink
                            )
                        }
                        item {
                            OutlinedButton(onClick = { page = HomePage.TOOLS }, modifier = Modifier.fillMaxWidth()) {
                                Icon(Icons.Default.Tune, null)
                                Spacer(Modifier.width(8.dp))
                                Text("Connection tools")
                            }
                        }
                    }
                    HomePage.TOOLS -> {
                        item {
                            Card(Modifier.fillMaxWidth()) {
                                HomeRow(Icons.Default.Shield, "Privacy & Kill Switch", "Mode: " + privacy.mode.name) {
                                    page = HomePage.PROTECTION
                                }
                                HomeRow(Icons.Default.Security, "App Privacy Guard", "$guardCount apps selected") {
                                    openGuard()
                                }
                                HomeRow(Icons.AutoMirrored.Filled.AltRoute, "Split Tunneling",
                                    if (privacy.splitEnabled) "Enabled" else "Off") {
                                    scope.launch {
                                        io.nekohasekai.sfa.compose.base.GlobalEventBus.emit(
                                            io.nekohasekai.sfa.compose.base.UiEvent.Navigate("settings/split_tunneling"))
                                    }
                                }
                                HomeRow(Icons.Default.Public, "Chrome VPN / Direct") { page = HomePage.CHROME }
                            }
                        }
                        item {
                            Card(Modifier.fillMaxWidth()) {
                                HomeRow(Icons.Default.Info, "Connection details", "Traffic totals and VPN handoff") {
                                    page = HomePage.DETAILS
                                }
                                HomeRow(Icons.AutoMirrored.Filled.FactCheck, "Security tests & monitoring") {
                                    ctx.startActivity(Intent(ctx,LeakMonitorActivity::class.java))
                                }
                                HomeRow(Icons.Default.BatteryFull, "Battery & Performance", energyMode.label) {
                                    showEnergy = true
                                }
                                if (hasSelection) HomeRow(Icons.Default.Share, "Share selected profile", enabled = !busy) {
                                    ProfileShareActivity.open(ctx,ui.selectedProfileId)
                                }
                                HomeRow(Icons.Default.FolderOpen, "Manage subscriptions", onClick = ::manager)
                                HomeRow(Icons.Default.Lock, "Privacy center") {
                                    ctx.startActivity(Intent(ctx,PrivacyActivity::class.java))
                                }
                            }
                        }
                    }
                    HomePage.PROTECTION -> item { HomePrivacyCard(privacy,running,chosen=="Balance • Round robin") }
                    HomePage.CHROME -> item { QuickRoutingCard(status,visible) }
                    HomePage.DETAILS -> item {
                        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(title, style = MaterialTheme.typography.titleLarge)
                            if (profileConfirmed) {
                                Text(ui.selectedProfileName.orEmpty(), fontWeight = FontWeight.Bold)
                                val protocol = local.rows.firstOrNull { it.tag == actual }?.protocol.orEmpty()
                                Text(listOf(protocol, displayTag(actual)).filter { it.isNotBlank() }.joinToString(" · "))
                                Text("Downloaded: " + if (nativeTag != null) Libbox.formatBytes(awgStats?.optLong("rx") ?: 0L) else ui.downlinkTotal)
                                Text("Uploaded: " + if (nativeTag != null) Libbox.formatBytes(awgStats?.optLong("tx") ?: 0L) else ui.uplinkTotal)
                            }
                            if (actualAmnezia) {
                                Text(if (nativeTag != null) "Native Direct" else "AmneziaWG · compatibility path")
                                Text(if (awgVerified) "Authenticated handshake · $handshakeAge s ago"
                                    else "No recent authenticated handshake")
                                if (nativeTag == null && directReason.isNotBlank()) Text(directReason)
                                if (singleNative) {
                                    Text(nativeTestStatus)
                                    TextButton(onClick = { nativeTest() }, enabled = !nativeTesting) { Text("Test VPN connection") }
                                }
                            }
                            OutlinedButton(onClick={showHandoff=true}, enabled=!transition&&!busy) {
                                Text("Switch to another VPN")
                            }
                        }
                    }
                }
            }
        }
        if (!showProxies) ActionNotice(message) { message = "" }
    }
    if(showHandoff)AlertDialog(onDismissRequest={showHandoff=false},title={Text("Switch to another VPN?")},text={Text("SecureTunnel will release its tunnel and local Smart Guard. Your real IP may be exposed until another VPN connects. If Android Always-on or Block connections without VPN is enabled for SecureTunnel, change it in the Android VPN settings. These system protections are never turned off automatically.")},
        confirmButton={TextButton(onClick={
            showHandoff=false
            SmartGuardPolicy.handoff(ctx)
            ctx.startActivity(Intent(android.provider.Settings.ACTION_VPN_SETTINGS))
        }){Text("Release & open VPN settings")}},dismissButton={TextButton(onClick={showHandoff=false}){Text("Keep protection")}})
    if(showEnergy) EnergySheet(status,ui){energyMode=EnergyPolicy.mode(ctx);showEnergy=false}
    if(showProfiles) ModalBottomSheet(onDismissRequest={showProfiles=false},
        sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true)) {
        LazyColumn(Modifier.fillMaxWidth(), contentPadding=PaddingValues(16.dp)) {
            item {
                Text("Profiles", style=MaterialTheme.typography.headlineSmall, fontWeight=FontWeight.Bold)
                Button(onClick={showProfiles=false;showAdd=true}, enabled=!busy&&!transition,
                    modifier=Modifier.fillMaxWidth()){Text("Add VPN profile")}
                TextButton(onClick={showProfiles=false;manager()}){Text("Manage subscriptions")}
            }
            items(ui.profiles,key={it.id}) { p ->
                val subscription = subs.firstOrNull { it.profileId == p.id }
                val selected = p.id == ui.selectedProfileId
                HorizontalDivider()
                ListItem(
                    headlineContent={Text(p.name,maxLines=2,overflow=TextOverflow.Ellipsis)},
                    supportingContent={Text(subscription?.let{"${it.count} servers · ${it.skipped} skipped"}?:"Local profile")},
                    leadingContent={RadioButton(selected=selected,onClick=null)},
                    modifier=Modifier.clickable(enabled=!busy&&!transition){selectVpnProfile(p.id)}
                )
                FlowRow {
                    TextButton(enabled=!busy,onClick={
                        showProfiles=false
                        ProfileShareActivity.open(ctx,p.id)
                    }){Text("Share")}
                    if (subscription != null && subscription.url.isNotBlank()) {
                        TextButton(enabled=!busy&&!transition,onClick={
                            showProfiles=false
                            task {
                                val updated = store.refresh(subscription.id)
                                message = "Updated ${updated.count} servers · ${updated.skipped} skipped"
                            }
                        }) { Text("Refresh") }
                    }
                    TextButton(enabled=!busy&&!transition,onClick={pendingProfileDelete=p.id to p.name}){
                        Text("Delete",color=MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }
    pendingProfileDelete?.let{target->
        AlertDialog(onDismissRequest={pendingProfileDelete=null},
            title={Text("Delete VPN profile?")},
            text={Text("Delete "+target.second+" and its saved configuration? If it is connected, select another profile or disconnect first.")},
            confirmButton={TextButton(onClick={
                pendingProfileDelete=null;showProfiles=false
                task{
                    message=store.removeProfile(target.first)
                    subs=store.list()
                    dashboard.reloadSecureProfiles()
                }
            }){Text("Delete")}},
            dismissButton={TextButton(onClick={pendingProfileDelete=null}){Text("Cancel")}})
    }
    if(showAdd) ModalBottomSheet(onDismissRequest={showAdd=false}) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal=20.dp).padding(bottom=24.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
            Text("Add VPN profile",style=MaterialTheme.typography.headlineSmall,fontWeight=FontWeight.Bold)
            Text("Choose how to import a connection.",style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
            val choices=listOf(
                Triple("link","Subscription link","HTTPS URL • automatic updates"),
                Triple("paste","Paste configuration","VLESS, vmess, vpn://, WireGuard, AmneziaWG or JSON"),
                Triple("qr","Scan QR code","Open camera and scan a connection"),
                Triple("file","Import file","Choose a .conf, .vpn, .json or compatible file")
            )
            for((mode,title,detail) in choices){
                ElevatedCard(onClick={openImport(mode)},modifier=Modifier.fillMaxWidth()){
                    ListItem(headlineContent={Text(title,fontWeight=FontWeight.SemiBold)},
                        supportingContent={Text(detail)},
                        trailingContent={Text("›",style=MaterialTheme.typography.headlineSmall)},
                        colors=ListItemDefaults.colors(containerColor=Color.Transparent))
                }
            }
            TextButton(onClick={showAdd=false},modifier=Modifier.fillMaxWidth()){Text("Cancel")}
        }
    }
    // A non-draggable dialog avoids the sheet's nested-scroll drag offsets.
    if(showProxies) Dialog(
        onDismissRequest={showProxies=false},
        properties=DialogProperties(
            usePlatformDefaultWidth=false,
            decorFitsSystemWindows=false,
            dismissOnClickOutside=false
        )
    ) {
        val rows=if(transition || localProfile != ui.selectedProfileId) emptyList() else if(singleNative)local.rows.filter{it.tag==actual}.map{it.copy(delay=nativeLatency?:0)} else if(running&&liveGroup==null) emptyList() else if(running&&liveGroup!=null) liveGroup.items.map{ item ->
            val meta=local.rows.firstOrNull{it.tag==item.tag}
            ProxyRow(item.tag,meta?.protocol?:item.displayType,item.urlTestDelay)
        } else local.rows
        val modes=rows.filter{it.tag in listOf("Auto • Best server","Balance • Round robin")}
        val servers=rows.filterNot{it in modes}.let{ if(sort)it.sortedBy{r->if(r.delay>0)r.delay else Int.MAX_VALUE} else it }
        Surface(modifier=Modifier.fillMaxSize(),color=MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal=16.dp)) {
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                    Text("Proxies",modifier=Modifier.weight(1f),style=MaterialTheme.typography.headlineMedium,fontWeight=FontWeight.Bold)
                    TextButton(onClick={showProxies=false}){Text("Close")}
                }
                ActionNotice(message) { message = "" }
                if (singleNative) Text(nativeTestStatus, style=MaterialTheme.typography.bodyMedium)
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                Text("${servers.size} servers · ${servers.count{it.delay>0}} measured",style=MaterialTheme.typography.bodySmall)
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    Button(onClick={if(singleNative)nativeTest() else if(liveGroup!=null)groupsVm.urlTestGroup(liveGroup.tag)},enabled=running&&!busy&&(if(singleNative)!nativeTesting else liveGroup!=null&&groupUi.testingGroups.isEmpty()),modifier=Modifier.weight(1f)){Text("Test all")}
                    OutlinedButton(onClick={sort=!sort},enabled=sort || servers.count { it.delay>0 } > 0 && servers.size>1,modifier=Modifier.weight(1f)){Text(if(sort)"Original order" else "Sort by delay")}
                }
                if(!running && rows.isNotEmpty()) Text("Select a server now. Connect to measure real tunnel latency.",style=MaterialTheme.typography.bodySmall)
                if(running&&(if(singleNative)nativeTesting else groupUi.testingGroups.isNotEmpty())) LinearProgressIndicator(Modifier.fillMaxWidth())
                LazyColumn(Modifier.fillMaxWidth().weight(1f),contentPadding=PaddingValues(top=8.dp,bottom=12.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
                    items(modes+servers,key={it.tag}){r->
                        val active=chosen==r.tag
                        Card(onClick={pick(r.tag)},enabled=!busy&&!transition&&(!running||liveGroup!=null),colors=CardDefaults.cardColors(containerColor=if(active)MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow)){
                            Row(Modifier.fillMaxWidth().padding(13.dp),verticalAlignment=Alignment.CenterVertically){
                                RadioButton(selected=active,onClick={pick(r.tag)},enabled=!busy&&!transition&&(!running||liveGroup!=null))
                                Column(Modifier.weight(1f)){
                                    Text(displayTag(r.tag),fontWeight=FontWeight.SemiBold,maxLines=2,overflow=TextOverflow.Ellipsis)
                                    Text(r.protocol,style=MaterialTheme.typography.bodySmall,maxLines=1,overflow=TextOverflow.Ellipsis)
                                }
                                if(running || (selectedSub?.generated==true && r in servers)) {
                                    Column(horizontalAlignment=Alignment.End){
                                        if(running){
                                            Text(if(r.delay>0)"${r.delay} ms" else "—",color=if(r.delay>0)accent else MaterialTheme.colorScheme.onSurfaceVariant,style=MaterialTheme.typography.labelLarge)
                                            TextButton(onClick={if(singleNative)nativeTest() else groupsVm.urlTest(r.tag)},enabled=running&&!nativeTesting&&!busy&&groupUi.testingGroups.isEmpty()){Text("Test")}
                                        }
                                        if(selectedSub?.generated==true && r in servers && (!running||profileConfirmed)){
                                            TextButton(enabled=!busy&&!transition,onClick={ProfileShareActivity.open(ctx,ui.selectedProfileId,r.tag)}){Text("Share")}
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if(rows.isEmpty()) item {
                        Text(when {
                            transition || localProfile != ui.selectedProfileId -> "Loading servers…"
                            local.rows.isEmpty() -> "This profile has no selectable server group."
                            else -> "Waiting for the active server list. Check the connection or choose a different profile."
                        })
                        TextButton(enabled=!busy&&!transition,onClick={showProxies=false;showProfiles=true}) {
                            Text("Choose profile")
                        }
                    }
                }
            }
        }
    }
}
