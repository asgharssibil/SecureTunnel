package io.nekohasekai.sfa.secure

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.BroadcastReceiver
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import android.os.Bundle
import android.view.WindowManager
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.ui.res.painterResource
import io.nekohasekai.sfa.R
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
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
import io.nekohasekai.sfa.compose.model.GroupItem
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

@OptIn(ExperimentalMaterial3Api::class)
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
    var local by remember{mutableStateOf(LocalProxies())}
    var showProfiles by remember{mutableStateOf(false)}
    var pendingProfileDelete by remember{mutableStateOf<Pair<Long,String>?>(null)}
    var showAdd by remember{mutableStateOf(false)}
    var showProxies by remember{mutableStateOf(false)}
    var showEnergy by remember{mutableStateOf(false)}
    var showRoutingDetails by androidx.compose.runtime.saveable.rememberSaveable{mutableStateOf(false)}
    var showPrivacyDetails by androidx.compose.runtime.saveable.rememberSaveable{mutableStateOf(false)}
    var showConnectionDetails by androidx.compose.runtime.saveable.rememberSaveable{mutableStateOf(false)}
    var guardCount by remember{mutableIntStateOf(PrivacyGuard.rules(ctx).size)}
    var energyMode by remember{mutableStateOf(EnergyPolicy.mode(ctx))}
    var busy by remember{mutableStateOf(false)}
    var message by remember{mutableStateOf("")}
    var revision by remember{mutableIntStateOf(0)}
    var sort by remember{mutableStateOf(false)}
    var loadedProfile by remember{mutableStateOf(-1L)}
    var amneziaHealth by remember{mutableStateOf(JSONObject())}
    var nativeRxRate by remember{mutableStateOf(0L)}
    var nativeTxRate by remember{mutableStateOf(0L)}
    var nativeTestRequest by remember(ui.selectedProfileId,status){mutableLongStateOf(0L)}
    var showHandoff by remember{mutableStateOf(false)}
    var localProfile by remember{mutableStateOf(-1L)}
    val profileConfirmed=running&&!busy&&loadedProfile==ui.selectedProfileId&&loadedProfile>=0&&localProfile==loadedProfile
    val nativeTag=if(profileConfirmed)amneziaHealth.keys().asSequence().firstOrNull{amneziaHealth.optJSONObject(it)?.optBoolean("direct")==true&&local.rows.any{r->r.tag==it}} else null
    val liveGroup=if(profileConfirmed&&nativeTag==null) groupUi.groups.firstOrNull{g->
        g.tag==local.group&&g.selectable&&g.items.map{it.tag}.toSet()==local.rows.map{it.tag}.toSet()
    } else null
    val chosen=nativeTag ?: liveGroup?.selected ?: local.selected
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
        guardCount=PrivacyGuard.rules(ctx).size
    }
    LaunchedEffect(ui.selectedProfileId,status,revision) {
        subs=store.list()
        localProfile=-1L
        val id=ui.selectedProfileId
        local=runCatching{localProxies(id,status==Status.Stopped)}.getOrDefault(LocalProxies())
        localProfile=id
    }
    LaunchedEffect(status,ui.selectedProfileId,revision,busy){
        loadedProfile=-1L;amneziaHealth=JSONObject();nativeRxRate=0L;nativeTxRate=0L
        var lastTag="";var lastRx=0L;var lastTx=0L;var lastAt=0L
        if(running&&!busy)while(isActive){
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
            delay(2000)
        }
    }
    // Returning from subscription management must reload selection and metadata.
    val owner=androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer=androidx.lifecycle.LifecycleEventObserver { _,event ->
            if(event==androidx.lifecycle.Lifecycle.Event.ON_RESUME) { dashboard.reloadSecureProfiles(); subs=store.list(); guardCount=PrivacyGuard.rules(ctx).size; revision++ }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    fun task(block:suspend ()->Unit) {
        if(busy)return
        busy=true;message=""
        scope.launch {
            try {block(); revision++}
            catch(e:kotlinx.coroutines.CancellationException){throw e}
            catch(e:Exception){message="Unable to complete the action. Existing settings have been retained where possible."}
            finally{busy=false}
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
        if(running) {
            val g=liveGroup ?: return
            groupsVm.selectGroupItem(g.tag,tag)
        } else if(!transition) task{ selectOffline(ui.selectedProfileId,local.group,tag) }
    }
    OverrideTopBar {
        TopAppBar(title={
            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(9.dp)){
                Box(Modifier.size(38.dp).clip(RoundedCornerShape(10.dp)).background(Color(0xFFF1F6FC)),contentAlignment=Alignment.Center){Image(painterResource(R.drawable.ic_launcher_foreground),contentDescription=null,modifier=Modifier.fillMaxSize())}
                Column {Text("SecureTunnel",fontWeight=FontWeight.Bold);Text("PRIVATE NETWORK",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.primary)}
            }
        },actions={TextButton(onClick={ctx.startActivity(Intent(ctx,PrivacyGuardActivity::class.java))}){Text("Guard")};IconButton(onClick={showAdd=true},enabled=!busy){Icon(Icons.Default.Add,"Add VPN profile")}})
    }
    val padding=LocalScaffoldPadding.current
    val accent=MaterialTheme.colorScheme.primary
    val tone=if(running) accent else MaterialTheme.colorScheme.onSurfaceVariant
    val foreground by io.nekohasekai.sfa.utils.AppLifecycleObserver.isForeground.collectAsState()
    val power=remember(ctx){EnergyPolicy.power(ctx)}
    var resumed by remember(owner){mutableStateOf(owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))}
    var interactive by remember{mutableStateOf(power.isInteractive)}
    var systemSaver by remember{mutableStateOf(power.isPowerSaveMode)}
    DisposableEffect(owner,ctx,power){
        fun refreshPower(){
            interactive=power.isInteractive
            systemSaver=power.isPowerSaveMode
        }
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
            addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
        }
        owner.lifecycle.addObserver(observer)
        ContextCompat.registerReceiver(ctx,receiver,filter,ContextCompat.RECEIVER_NOT_EXPORTED)
        onDispose{
            owner.lifecycle.removeObserver(observer)
            ctx.unregisterReceiver(receiver)
        }
    }
    val allowMotion=running&&foreground&&resumed&&interactive&&!systemSaver&&energyMode!=EnergyMode.SAVER&&!showProxies&&!showProfiles&&!showAdd&&!showEnergy
    val frameInterval=if(energyMode==EnergyMode.PERFORMANCE)40L else 80L
    val privacy=rememberHomePrivacy(if(running&&!profileConfirmed)Status.Starting else status,foreground&&resumed&&interactive,ui.selectedProfileId,chosen+"|"+actual+"|"+revision)
    // A one-server native profile does not need to wait for the periodic
    // Lowest/Balance group scheduler. The first request also triggers handshake.
    LaunchedEffect(singleNative,ui.selectedProfileId,actual,nativeTag,nativeTestRequest,foreground&&resumed&&interactive){
        if(!singleNative||!foreground||!resumed||!interactive)return@LaunchedEffect
        val id=ui.selectedProfileId
        nativeLatency=null;nativeTesting=true;nativeTestStatus="Testing VPN Internet access…"
        try{
            delay(700)
            val result=SecureConnectionProbe.measure(ctx,id,nativeTestRequest)
            nativeLatency=result.ms;nativeTestStatus=result.status
        }finally{nativeTesting=false}
    }
    LazyColumn(Modifier.fillMaxSize().padding(padding),contentPadding=PaddingValues(start=14.dp,end=14.dp,top=8.dp,bottom=18.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
        item {
            ElevatedCard(Modifier.fillMaxWidth(),shape=RoundedCornerShape(24.dp)) {
                Row(Modifier.fillMaxWidth().padding(14.dp),verticalAlignment=Alignment.CenterVertically) {
                    FilledTonalButton(onClick={
                        val s=selectedSub
                        if(s!=null && s.url.isNotEmpty()) task {store.refresh(s.id);message="Subscription refreshed"} else manager()
                    },enabled=!busy,contentPadding=PaddingValues(horizontal=12.dp,vertical=10.dp)){Text("↻",style=MaterialTheme.typography.titleLarge)}
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f).clickable{showProfiles=true}) {
                        Text("SUBSCRIPTION",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.primary)
                        Text(ui.selectedProfileName?:"Choose or add a profile",fontWeight=FontWeight.Bold,maxLines=1,overflow=TextOverflow.Ellipsis)
                        Text(selectedSub?.let{"${it.count} servers · ${it.skipped} skipped"}?:if(ui.selectedProfileId>=0)"Local profile" else "No subscription",style=MaterialTheme.typography.bodySmall)
                    }
                    TextButton(enabled=!busy&&ui.selectedProfileId>=0,onClick={ProfileShareActivity.open(ctx,ui.selectedProfileId)}){Text("Share")}
                    TextButton(onClick={showProfiles=true}){Text("⌄")}
                }
                if(busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
        item {
            ElevatedCard(onClick={ctx.startActivity(Intent(ctx,PrivacyGuardActivity::class.java))},modifier=Modifier.fillMaxWidth(),shape=RoundedCornerShape(18.dp)){
                Row(Modifier.fillMaxWidth().padding(12.dp),verticalAlignment=Alignment.CenterVertically){
                    Column(Modifier.weight(1f)){
                        Text("App Privacy Guard",fontWeight=FontWeight.Bold)
                        Text(if(guardCount==0)"No apps selected" else "$guardCount selected · open to verify protection",style=MaterialTheme.typography.bodySmall)
                    }
                    Text("Open ›",color=accent,style=MaterialTheme.typography.labelLarge)
                }
            }
        }
        item {
            Box(Modifier.fillMaxWidth().height(228.dp),contentAlignment=Alignment.Center) {
                val ring=accent.copy(alpha=if(running) .20f else .08f)
                // Frame state is read only in Canvas; no recurring Home recomposition.
                // Lazy item disposal, lifecycle pause, screen off and battery saver cancel the loop.
                val phase=remember{mutableFloatStateOf(0f)}
                LaunchedEffect(allowMotion,frameInterval){
                    if(!allowMotion){phase.floatValue=0f;return@LaunchedEffect}
                    val started=SystemClock.elapsedRealtime()
                    while(isActive&&power.isInteractive&&!power.isPowerSaveMode){
                        phase.floatValue=((SystemClock.elapsedRealtime()-started)%4800L)/4800f
                        delay(frameInterval)
                    }
                }
                Canvas(Modifier.fillMaxSize()) {
                    val r=size.minDimension/2
                    val p=if(allowMotion)phase.floatValue else 0f
                    val breath=(0.5+0.5*kotlin.math.sin(p*2*Math.PI)).toFloat()
                    drawCircle(ring,r*.94f,style=Stroke(1.dp.toPx()))
                    drawCircle(ring,r*.79f,style=Stroke(1.dp.toPx()))
                    if(running){
                        val wave=if(allowMotion) .80f+.13f*breath else .86f
                        drawCircle(accent.copy(alpha=if(allowMotion).09f+.12f*(1-breath) else .14f),r*wave,style=Stroke(3.dp.toPx()))
                        val radius=r*.94f
                        drawArc(accent.copy(alpha=.78f),p*360f-90f,65f,false,
                            topLeft=Offset(center.x-radius,center.y-radius),
                            size=androidx.compose.ui.geometry.Size(radius*2,radius*2),
                            style=Stroke(2.dp.toPx(),cap=androidx.compose.ui.graphics.StrokeCap.Round))
                        drawArc(accent.copy(alpha=.38f),p*360f+90f,42f,false,
                            topLeft=Offset(center.x-radius,center.y-radius),
                            size=androidx.compose.ui.geometry.Size(radius*2,radius*2),
                            style=Stroke(2.dp.toPx(),cap=androidx.compose.ui.graphics.StrokeCap.Round))
                    }
                    for(i in 0..11) {
                        val angle=i*Math.PI/6
                        val dist=r*.88f
                        drawCircle(ring,2.dp.toPx(),Offset(center.x+(kotlin.math.cos(angle)*dist).toFloat(),center.y+(kotlin.math.sin(angle)*dist).toFloat()))
                    }
                }
                Column(horizontalAlignment=Alignment.CenterHorizontally) {
                    Surface(onClick={
                        if(ui.selectedProfileId<0){showAdd=true}
                        else if(!transition&&!busy) dashboard.toggleService()
                    },enabled=!transition&&!busy,modifier=Modifier.size(132.dp).border(2.dp,tone.copy(alpha=.65f),CircleShape),shape=CircleShape,color=if(running) accent else MaterialTheme.colorScheme.surfaceContainerHigh,shadowElevation=12.dp) {
                        Box(contentAlignment=Alignment.Center) {
                            if(transition) CircularProgressIndicator(Modifier.size(56.dp))
                            else Icon(if(running) Icons.Default.Stop else Icons.Default.PlayArrow,if(running)"Disconnect" else "Connect",Modifier.size(65.dp),tint=if(running)MaterialTheme.colorScheme.onPrimary else accent)
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    AnimatedContent(targetState=status,label="VPN status") { st ->
                        Text(when(st){Status.Started->if(busy)"Switching / applying…" else if(!profileConfirmed)"VPN active · profile unconfirmed" else if(nativeTag==null&&liveGroup==null&&local.rows.isNotEmpty())"VPN active · loading proxies" else if(actualAmnezia&&!awgVerified)"Native tunnel · waiting for peer" else if(singleNative&&privacy.audit==null&&nativeLatency==null)"Peer authenticated" else "Connected";Status.Starting->"Connecting…";Status.Stopping->"Disconnecting…";else->if(privacy.guarded)"Protected · disconnected" else "Disconnected"},fontWeight=FontWeight.Bold,style=MaterialTheme.typography.headlineSmall)
                    }
                    if(profileConfirmed&&(liveGroup!=null||nativeTag!=null)){
                        val actualProtocol=local.rows.firstOrNull{it.tag==actual}?.protocol.orEmpty()
                        Text(if(nativeTag!=null)"$actualProtocol · Native Direct" else if(chosen=="Balance • Round robin")"Multiple eligible servers" else listOf(actualProtocol,displayTag(actual)).filter{it.isNotBlank()}.joinToString(" · "),style=MaterialTheme.typography.bodySmall,maxLines=2,overflow=TextOverflow.Ellipsis)
                    }
                    Text(if(running&&!profileConfirmed)"Checking loaded profile…" else if(singleNative) nativeLatency?.let{"$it ms · last VPN URL test"}?:nativeTestStatus else if(actualAmnezia&&!awgVerified)"No recent native handshake" else if(running) actualDelay?.let{"$it ms · URL latency"}?:if(chosen=="Balance • Round robin")"Round-robin active" else "Delay not measured · open Proxies to test" else if(privacy.guarded)"Local guard · tap to reconnect" else "Tap to connect",style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant,textAlign=androidx.compose.ui.text.style.TextAlign.Center)
                }
            }
        }
        item {
            ElevatedCard(onClick={showProxies=true},modifier=Modifier.fillMaxWidth(),shape=RoundedCornerShape(22.dp)) {
                Row(Modifier.fillMaxWidth().padding(16.dp),verticalAlignment=Alignment.CenterVertically) {
                    Box(Modifier.size(46.dp).clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.primaryContainer),contentAlignment=Alignment.Center){Text("⇄",style=MaterialTheme.typography.headlineMedium,color=MaterialTheme.colorScheme.onPrimaryContainer)}
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("PROXIES",style=MaterialTheme.typography.labelSmall,color=accent)
                        Text(displayTag(chosen).ifBlank{"Choose server"},fontWeight=FontWeight.Bold,maxLines=1,overflow=TextOverflow.Ellipsis)
                        Text(if(chosen=="Balance • Round robin")"Round-robin over tested servers" else if(actual!=chosen && actual.isNotBlank())displayTag(actual) else "Lowest · Balance · Manual",style=MaterialTheme.typography.bodySmall,maxLines=1,overflow=TextOverflow.Ellipsis)
                    }
                    Text("›",style=MaterialTheme.typography.headlineMedium)
                }
            }
        }
        item {
            val splitEnabled=io.nekohasekai.sfa.database.Settings.perAppProxyEnabled
            val splitMode=io.nekohasekai.sfa.database.Settings.getEffectivePerAppProxyMode()
            val splitCount=io.nekohasekai.sfa.database.Settings.getEffectivePerAppProxyList().size
            ElevatedCard(onClick={scope.launch{
                io.nekohasekai.sfa.compose.base.GlobalEventBus.emit(io.nekohasekai.sfa.compose.base.UiEvent.Navigate("settings/split_tunneling"))
            }},modifier=Modifier.fillMaxWidth(),shape=RoundedCornerShape(22.dp)) {
                Row(Modifier.fillMaxWidth().padding(16.dp),verticalAlignment=Alignment.CenterVertically) {
                    Box(Modifier.size(46.dp).clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.primaryContainer),contentAlignment=Alignment.Center){Text("⇆",style=MaterialTheme.typography.headlineMedium,color=MaterialTheme.colorScheme.onPrimaryContainer)}
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Split Tunneling",fontWeight=FontWeight.Bold,maxLines=1,overflow=TextOverflow.Ellipsis)
                        Text(if(!splitEnabled)"Manual split off" else if(splitMode==io.nekohasekai.sfa.database.Settings.PER_APP_PROXY_INCLUDE)"$splitCount selected · VPN only" else "$splitCount selected · bypass VPN",style=MaterialTheme.typography.bodySmall)
                    }
                    Text("›",style=MaterialTheme.typography.headlineMedium)
                }
            }
        }
        item {
            ElevatedCard(Modifier.fillMaxWidth()){
                Row(Modifier.fillMaxWidth().padding(horizontal=12.dp),verticalAlignment=Alignment.CenterVertically){
                    Text("Chrome VPN / Direct",fontWeight=FontWeight.Bold,modifier=Modifier.weight(1f))
                    TextButton(onClick={showRoutingDetails=!showRoutingDetails}){Text(if(showRoutingDetails)"Hide" else "Open")}
                }
            }
        }
        if(showRoutingDetails)item { QuickRoutingCard(status,foreground&&resumed&&interactive) }
        item {
            ElevatedCard(Modifier.fillMaxWidth()){
                Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
                    Row(verticalAlignment=Alignment.CenterVertically){
                        Text("Privacy & Kill Switch",fontWeight=FontWeight.Bold,modifier=Modifier.weight(1f))
                        TextButton(onClick={showPrivacyDetails=!showPrivacyDetails}){Text(if(showPrivacyDetails)"Hide" else "Details")}
                    }
                    val flags=privacy.protection
                    Text("Mode: "+privacy.mode.name+" · System lockdown: "+if(flags<0)"Unknown" else if(flags and 2!=0)"On" else "Off",style=MaterialTheme.typography.bodySmall)
                    if(privacy.guarded){
                        Text("Local guard active · no VPN server",color=accent,fontWeight=FontWeight.Medium)
                        TextButton(onClick={privacy.releaseDialog=true}){Text("Release local guard")}
                    }else if(!running&&privacy.physicalOnline==true){
                        Text("VPN disconnected · direct Internet may be available",color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall)
                    }
                    if(privacy.splitBypass&&(flags>=0&&flags and 2!=0||flags<0&&privacy.lastProtection>=0&&privacy.lastProtection and 2!=0))Text("Lockdown may block bypass apps.",color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall)
                    if(!running&&privacy.restoreNeeded)Text("Restore saved timezone in Details.",color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall)
                    if(running&&privacy.audit!=null)Text("Exit: "+privacy.audit?.country.orEmpty()+" · "+privacy.audit?.ip.orEmpty(),style=MaterialTheme.typography.bodySmall)
                    if(running&&privacy.audit?.timezone?.let{it.isNotBlank()&&privacy.deviceZone.isNotBlank()&&it!=privacy.deviceZone}==true)Text("Timezone mismatch · see Details",color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall)
                }
            }
        }
        if(showPrivacyDetails)item { HomePrivacyCard(privacy,running,chosen=="Balance • Round robin") }
        item { ElevatedCard(onClick={ctx.startActivity(Intent(ctx,LeakMonitorActivity::class.java))},modifier=Modifier.fillMaxWidth()){Row(Modifier.padding(12.dp),verticalAlignment=Alignment.CenterVertically){Text("Security tests & monitoring",fontWeight=FontWeight.Bold,modifier=Modifier.weight(1f));Text("›",color=accent)}} }
        item {
            ElevatedCard(Modifier.fillMaxWidth()){
                Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
                    Row(verticalAlignment=Alignment.CenterVertically){Text("Connection details",fontWeight=FontWeight.Bold,modifier=Modifier.weight(1f));TextButton(onClick={showConnectionDetails=!showConnectionDetails}){Text(if(showConnectionDetails)"Hide" else "Show")}}
                    if(showConnectionDetails&&actualAmnezia){
                        Text(if(nativeTag!=null)"Native Direct · status" else "AmneziaWG · compatibility path",fontWeight=FontWeight.Bold)
                        Text(if(awgVerified)"Authenticated peer handshake · ${handshakeAge}s ago" else if(handshake>0)"Last handshake ${handshakeAge}s ago; current connection unverified" else "Waiting for authenticated peer handshake",color=if(awgVerified)accent else MaterialTheme.colorScheme.error)
                        awgStats?.let{Text("Peer RX ${it.optLong("rx")} B · TX ${it.optLong("tx")} B",style=MaterialTheme.typography.bodySmall)}
                        if(nativeTag==null&&directReason.isNotBlank())Text("Why: $directReason",style=MaterialTheme.typography.bodySmall)
                        if(singleNative)TextButton(onClick={nativeTest()},enabled=!nativeTesting){Text(if(nativeTesting)"Testing…" else "Test VPN connection")}
                        Text("Handshake confirms peer authentication, not Internet reachability. Verify exit IP and browser traffic.",style=MaterialTheme.typography.bodySmall)
                    }
                    if(showConnectionDetails)TextButton(onClick={showHandoff=true},enabled=!transition&&!busy,modifier=Modifier.fillMaxWidth()){Text("Switch to another VPN")}
                }
            }
        }
        item {
            ElevatedCard(onClick={showEnergy=true},modifier=Modifier.fillMaxWidth(),shape=RoundedCornerShape(22.dp)) {
                Row(Modifier.fillMaxWidth().padding(16.dp),verticalAlignment=Alignment.CenterVertically) {
                    Box(Modifier.size(46.dp).clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.primaryContainer),contentAlignment=Alignment.Center){Text("⚡",style=MaterialTheme.typography.headlineMedium,color=MaterialTheme.colorScheme.onPrimaryContainer)}
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Battery & Performance",fontWeight=FontWeight.Bold)
                        Text(energyMode.label,style=MaterialTheme.typography.bodySmall)
                    }
                    Text("›",style=MaterialTheme.typography.headlineMedium)
                }
            }
        }
        item {
            Row(horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                OutlinedCard(Modifier.weight(1f)) {Column(Modifier.padding(13.dp)){Text("↑ Upload",style=MaterialTheme.typography.labelMedium);Text(if(nativeTag!=null)Libbox.formatBytes(nativeTxRate)+"/s" else ui.uplink,fontWeight=FontWeight.Bold);Text(if(nativeTag!=null)Libbox.formatBytes(awgStats?.optLong("tx")?:0L) else ui.uplinkTotal,style=MaterialTheme.typography.bodySmall)}}
                OutlinedCard(Modifier.weight(1f)) {Column(Modifier.padding(13.dp)){Text("↓ Download",style=MaterialTheme.typography.labelMedium);Text(if(nativeTag!=null)Libbox.formatBytes(nativeRxRate)+"/s" else ui.downlink,fontWeight=FontWeight.Bold);Text(if(nativeTag!=null)Libbox.formatBytes(awgStats?.optLong("rx")?:0L) else ui.downlinkTotal,style=MaterialTheme.typography.bodySmall)}}
            }
        }
        item {
            if(message.isNotBlank()) Text(message,color=accent,style=MaterialTheme.typography.bodySmall)
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                TextButton(onClick=::manager){Text("Subscriptions")}
                TextButton(onClick={ctx.startActivity(Intent(ctx,PrivacyActivity::class.java))}){Text("Privacy")}
            }
        }
    }
    if(showHandoff)AlertDialog(onDismissRequest={showHandoff=false},title={Text("Switch to another VPN?")},text={Text("SecureTunnel will release its tunnel and local Smart Guard. Your real IP may be exposed until another VPN connects. If Android Always-on or Block connections without VPN is enabled for SecureTunnel, change it in the Android VPN settings. These system protections are never turned off automatically.")},
        confirmButton={TextButton(onClick={
            showHandoff=false
            SmartGuardPolicy.handoff(ctx)
            ctx.startActivity(Intent(android.provider.Settings.ACTION_VPN_SETTINGS))
        }){Text("Release & open VPN settings")}},dismissButton={TextButton(onClick={showHandoff=false}){Text("Keep protection")}})
    if(showEnergy) EnergySheet(status,ui){energyMode=EnergyPolicy.mode(ctx);showEnergy=false}
    if(showProfiles) ModalBottomSheet(onDismissRequest={showProfiles=false}) {
        Column(Modifier.padding(horizontal=18.dp,vertical=8.dp)) {
            Text("Subscriptions",style=MaterialTheme.typography.headlineSmall,fontWeight=FontWeight.Bold)
            LazyColumn(Modifier.heightIn(max=360.dp)) {
                items(ui.profiles,key={it.id}) { p ->
                    ListItem(headlineContent={Text(p.name,maxLines=1,overflow=TextOverflow.Ellipsis)},supportingContent={Text(subs.firstOrNull{it.profileId==p.id}?.let{"${it.count} servers"}?:"Local profile")},trailingContent={Row(verticalAlignment=Alignment.CenterVertically){TextButton(enabled=!busy,onClick={showProfiles=false;ProfileShareActivity.open(ctx,p.id)}){Text("Share")};TextButton(enabled=!busy&&!transition,onClick={pendingProfileDelete=p.id to p.name}){Text("Delete")};RadioButton(selected=p.id==ui.selectedProfileId,onClick={selectVpnProfile(p.id)},enabled=!busy&&!transition)}},modifier=Modifier.clickable(enabled=!busy&&!transition){selectVpnProfile(p.id)})
                }
            }
            Button(onClick={showProfiles=false;showAdd=true},modifier=Modifier.fillMaxWidth()){Text("+ Add VPN profile")}
            TextButton(onClick={showProfiles=false;manager()}){Text("Manage subscriptions")}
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
        Column(Modifier.fillMaxWidth().padding(horizontal=20.dp).padding(bottom=24.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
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
        val rows=if(singleNative)local.rows.filter{it.tag==actual}.map{it.copy(delay=nativeLatency?:0)} else if(running&&liveGroup==null) emptyList() else if(running&&liveGroup!=null) liveGroup.items.map{ item ->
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
                Text("${servers.size} servers · ${servers.count{it.delay>0}} measured",style=MaterialTheme.typography.bodySmall)
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    Button(onClick={if(singleNative)nativeTest() else if(liveGroup!=null)groupsVm.urlTestGroup(liveGroup.tag)},enabled=running&&(if(singleNative)!nativeTesting else liveGroup!=null),modifier=Modifier.weight(1f)){Text("Test all")}
                    OutlinedButton(onClick={sort=!sort},modifier=Modifier.weight(1f)){Text(if(sort)"Original order" else "Sort by delay")}
                }
                if(!running) Text("Select a server now. Connect to measure real tunnel latency.",style=MaterialTheme.typography.bodySmall)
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
                                            TextButton(onClick={if(singleNative)nativeTest() else groupsVm.urlTest(r.tag)},enabled=running&&!nativeTesting){Text("Test")}
                                        }
                                        if(selectedSub?.generated==true && r in servers && (!running||profileConfirmed)){
                                            TextButton(enabled=!busy&&!transition,onClick={ProfileShareActivity.open(ctx,ui.selectedProfileId,r.tag)}){Text("Share")}
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if(rows.isEmpty()) item{Text(if(running)"Waiting for the active engine's proxy list. No old server is shown as active." else "No selectable proxy group. Use + to import a VPN profile or choose one in the profile list.")}
                }
            }
        }
    }
}
