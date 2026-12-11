package io.nekohasekai.sfa.secure

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.Build
import android.service.quicksettings.TileService
import io.nekohasekai.sfa.database.ProfileManager
import org.json.JSONObject
import java.io.File
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.nekohasekai.libbox.Libbox
import io.nekohasekai.sfa.aidl.IService
import io.nekohasekai.sfa.bg.VPNService
import io.nekohasekai.sfa.constant.Action
import io.nekohasekai.sfa.constant.Status
import io.nekohasekai.sfa.database.Settings
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.resume

object QuickRouting {
    const val CHROME="com.android.chrome"
    internal val lock=Mutex()
    private fun prefs(c:Context)=c.getSharedPreferences("quick_routing",Context.MODE_PRIVATE)
    fun favorites(c:Context):Set<String> = prefs(c).getStringSet("favorites",setOf(CHROME))?.toSet()?:setOf(CHROME)
    fun saveFavorites(c:Context,values:Set<String>){prefs(c).edit().putStringSet("favorites",values.toSet()).apply()}
    fun tileEnabled(c:Context)=prefs(c).getBoolean("tile_enabled",false)
    fun enableTile(c:Context,value:Boolean){prefs(c).edit().putBoolean("tile_enabled",value).apply()}
    fun label(c:Context,pkg:String)=runCatching{
        @Suppress("DEPRECATION")
        c.packageManager.getApplicationLabel(c.packageManager.getApplicationInfo(pkg,0)).toString()
    }.getOrDefault(pkg)
    fun configuredVpn(pkg:String):Boolean {
        if(PrivacyGuard.isGuarded(io.nekohasekai.sfa.Application.application,pkg))return true
        if(!Settings.perAppProxyEnabled)return true
        val listed=pkg in Settings.getEffectivePerAppProxyList()
        return if(Settings.getEffectivePerAppProxyMode()==Settings.PER_APP_PROXY_INCLUDE)listed else !listed
    }
    // The stored profile stays intact. The manual Android policy replaces, not
    // appends to, package lists in the first/only TUN at runtime.
    fun runtimeProfile(content:String):String {
        if(!Settings.perAppProxyEnabled)return content
        val root=JSONObject(content)
        val inbounds=root.optJSONArray("inbounds")?:return content
        val tuns=(0 until inbounds.length()).mapNotNull{inbounds.optJSONObject(it)}.filter{it.optString("type")=="tun"}
        if(tuns.isEmpty())return content
        require(tuns.size==1){"Manual app routing requires exactly one TUN"}
        val tun=tuns.single()
        tun.remove("include_package")
        tun.remove("exclude_package")
        return root.toString()
    }
    data class ProfileAppPolicy(val include:Boolean,val packages:Set<String>){
        fun route(pkg:String):Int = if(include){if(pkg in packages)1 else 0}else{if(pkg in packages)0 else 1}
        val hasBypass:Boolean get()=include||packages.isNotEmpty()
    }
    // When manual routing is off, imported profile rules remain authoritative.
    // Unknown or ambiguous profile rules must not be silently overwritten.
    suspend fun profileAppPolicy(id:Long):ProfileAppPolicy?=withContext(Dispatchers.IO){
        runCatching {
            val p=ProfileManager.get(id)?:return@runCatching null
            val ins=JSONObject(File(p.typed.path).readText()).optJSONArray("inbounds")?:return@runCatching null
            val tuns=(0 until ins.length()).mapNotNull{ins.optJSONObject(it)}.filter{it.optString("type")=="tun"}
            val tun=tuns.singleOrNull()?:return@runCatching null
            if(!tun.optBoolean("auto_route",false))return@runCatching null
            fun packages(key:String):Set<String>{
                val raw=tun.opt(key)?:return emptySet()
                if(raw is String)return setOf(raw).filter{it.isNotBlank()}.toSet()
                val arr=tun.getJSONArray(key)
                return (0 until arr.length()).map{arr.getString(it)}.filter{it.isNotBlank()}.toSet()
            }
            val inc=packages("include_package")
            val exc=packages("exclude_package")
            require(inc.isEmpty()||exc.isEmpty())
            ProfileAppPolicy(inc.isNotEmpty(),if(inc.isNotEmpty())inc else exc)
        }.getOrNull()
    }
    fun refreshTile(c:Context){
        if(Build.VERSION.SDK_INT>=24)runCatching{
            TileService.requestListeningState(c,ComponentName(c,ChromeRouteTile::class.java))
        }
    }
    // Bind only to an existing VPN service, not a newly created stopped instance.
    private suspend fun <T> service(c:Context,serviceClass:Class<*> = VPNService::class.java,work:(IService)->T):T? {
        var bound=false
        var connection:ServiceConnection?=null
        try {
            val binder=withContext(Dispatchers.Main){
                withTimeoutOrNull(2000L){
                    suspendCancellableCoroutine<IService?>{continuation->
                        val conn=object:ServiceConnection{
                            override fun onServiceConnected(n:ComponentName,b:IBinder){
                                if(continuation.isActive)continuation.resume(IService.Stub.asInterface(b))
                            }
                            override fun onServiceDisconnected(n:ComponentName){if(continuation.isActive)continuation.resume(null)}
                        }
                        connection=conn
                        bound=runCatching{c.bindService(Intent(c,serviceClass).setAction(Action.SERVICE),conn,0)}.getOrDefault(false)
                        if(!bound&&continuation.isActive)continuation.resume(null)
                    }
                }
            }?:return null
            // A same-process Binder call runs on the caller's thread.
            // Engine reload must never block the UI or its own Main callbacks.
            return withContext(Dispatchers.IO){runCatching{work(binder)}.getOrNull()}
        } finally {
            withContext(NonCancellable+Dispatchers.Main){if(bound)connection?.let{runCatching{c.unbindService(it)}}}
        }
    }
    suspend fun reload(c:Context,expectedProfile:Long=Settings.selectedProfile):Boolean =
        service(c){it.reloadSelectedProfile(expectedProfile)}==true
    suspend fun actual(c:Context,pkg:String):Int=actualRoutes(c,setOf(pkg))[pkg]?:-1
    suspend fun actualRoutes(c:Context,packages:Set<String>):Map<String,Int> =
        service(c){b->
            if(b.status==Status.Started.ordinal&&b.activeProfileId>=0L)
                packages.associateWith{b.getAppliedAppRoute(it)} else emptyMap()
        }?:emptyMap()
    suspend fun savePausedPrivacyRules(c:Context,rules:List<PrivacyRule>):String? =
        service(c){it.savePausedPrivacyRules(PrivacyGuard.encodeRules(rules))}
    suspend fun saveActivePrivacyRules(c:Context,profile:Long,rules:List<PrivacyRule>):String? =
        service(c){it.saveActivePrivacyRules(profile,PrivacyGuard.encodeRules(rules))}
    suspend fun protection(c:Context):Int=service(c){it.protectionFlags}?:-1
    suspend fun serverRunning(c:Context):Boolean=service(c){it.status==Status.Started.ordinal}==true
    suspend fun serviceStatus(c:Context):Int?=service(c){it.status}
    suspend fun activeProfile(c:Context):Long=service(c){it.activeProfileId}?:-1L
    // Use the configured service class, including non-VPN sing-box profiles.
    suspend fun profileUse(c:Context):Pair<Int,Long>? =
        service(c,Settings.serviceClass()){it.status to it.activeProfileId}
    suspend fun amneziaHealth(c:Context):String=service(c){it.amneziaHealth}?:"{}"
    // Auxiliary sing-box RPCs must not be started solely because Android
    // reports Started: Native Direct has no sing-box instance.
    suspend fun compatibleEngineGeneration(c:Context):Long? {
        val raw=service(c,Settings.serviceClass()){b->
            if(b.status==Status.Started.ordinal&&b.activeProfileId>=0L)b.amneziaHealth else "{}"
        }?:return null
        val engine=runCatching{org.json.JSONObject(raw).optJSONObject("_engine")}.getOrNull()?:return null
        if(!engine.has("direct")||engine.optBoolean("direct",true))return null
        return engine.optLong("generation",0L).takeIf{it>0L}
    }
    suspend fun matchesAuxiliaryEngine(expectedGeneration:Long?):Boolean =
        expectedGeneration==null || compatibleEngineGeneration(io.nekohasekai.sfa.Application.application)==expectedGeneration
    suspend fun verifyProfile(c:Context,id:Long):Boolean {
        repeat(12){
            if(service(c){it.status==Status.Started.ordinal&&it.activeProfileId==id}==true)return true
            delay(300)
        }
        return false
    }
    suspend fun verifyRoutes(c:Context,expected:Map<String,Int>):Boolean {
        repeat(8) {
            if(service(c){b->b.status==Status.Started.ordinal && expected.all{(pkg,route)->b.getAppliedAppRoute(pkg)==route}}==true)return true
            delay(350)
        }
        return false
    }
    suspend fun set(c:Context,pkg:String,vpn:Boolean):String=lock.withLock {
        if(pkg==c.packageName)return@withLock "Cannot change SecureTunnel's own route."
        if(!vpn&&PrivacyGuard.isGuarded(c,pkg))return@withLock "App Privacy Guard requires this UID to use VPN."
        Settings.dataStore.initialize()
        if(Settings.perAppProxyEnabled&&Settings.perAppProxyManagedMode)return@withLock "Disable managed routing in Split Tunneling first."
        val active=activeProfile(c)
        if(active<0L||active!=Settings.selectedProfile)return@withLock "VPN profile not confirmed. Reconnect and retry."
        val current=actual(c,pkg)
        if(!vpn){
            val flags=protection(c)
            if(flags<0 || flags and 2!=0)return@withLock "Direct routing blocked: Android lockdown on or unknown. Review system VPN settings first."
        }
        if(current<0)return@withLock "Connect the VPN first. Quick routing is unavailable while disconnected or Smart guard is paused."
        if(current==(if(vpn)1 else 0)&&configuredVpn(pkg)==vpn)return@withLock "Route already applied."
        val beforeEnabled=Settings.perAppProxyEnabled
        val beforeMode=Settings.perAppProxyMode
        val beforeList=Settings.perAppProxyList.toSet()
        val beforeManaged=Settings.perAppProxyManagedMode
        // Preserve the imported profile's restrictions until the user explicitly
        // replaces them in the full Split Tunneling screen.
        if(!beforeEnabled){
            val original=profileAppPolicy(active)
            if(original==null||original.hasBypass)return@withLock "Profile has custom or unknown app routing. Apply an explicit list in Split Tunneling first."
        }
        val mode=if(beforeEnabled&&beforeMode==Settings.PER_APP_PROXY_INCLUDE)Settings.PER_APP_PROXY_INCLUDE else Settings.PER_APP_PROXY_EXCLUDE
        val selected=if(beforeEnabled)beforeList else emptySet()
        @Suppress("DEPRECATION")
        val info=runCatching{c.packageManager.getApplicationInfo(pkg,0)}.getOrNull()?:return@withLock "App not installed in this Android profile."
        // Android routes by UID, including all packages that share that UID.
        val related=(c.packageManager.getPackagesForUid(info.uid)?.toSet()?:setOf(pkg))-c.packageName
        val add=if(mode==Settings.PER_APP_PROXY_INCLUDE)vpn else !vpn
        val next=if(add)selected+related else selected-related
        if(mode==Settings.PER_APP_PROXY_INCLUDE&&next.isEmpty())return@withLock "Keep at least one VPN app selected in Include mode."
        withContext(NonCancellable) {
            val success=runCatching {
                withContext(Dispatchers.IO){
                    Settings.perAppProxyMode=mode;Settings.perAppProxyList=next
                    Settings.perAppProxyManagedMode=false
                    Settings.perAppProxyEnabled=true;Settings.dataStore.flush()
                    check(reload(c,active))
                }
                verifyRoutes(c,related.associateWith{if(vpn)1 else 0})
            }.getOrDefault(false)
            if(success) {
                refreshTile(c)
                if(!vpn && protection(c).let{it<0||it and 2!=0})
                    "Direct route configured, but lockdown is on or unknown. Internet not verified."
                else "Route confirmed: "+if(vpn)"VPN (exit IP not tested)" else "Direct (real IP may be exposed)"
            } else {
                val restored=runCatching{
                    withContext(Dispatchers.IO){
                        Settings.perAppProxyMode=beforeMode;Settings.perAppProxyList=beforeList
                        Settings.perAppProxyManagedMode=beforeManaged
                        Settings.perAppProxyEnabled=beforeEnabled;Settings.dataStore.flush()
                        if(serverRunning(c)&&Settings.selectedProfile==active)check(reload(c,active))
                    }
                    verifyRoutes(c,related.associateWith{current})
                }.getOrDefault(false)
                refreshTile(c)
                if(restored)"Route change failed; previous active route confirmed."
                else "Active route unconfirmed. Stop sensitive traffic and reconnect to verify."
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QuickRoutingCard(status:Status,visible:Boolean){
    val c=LocalContext.current
    val scope=rememberCoroutineScope()
    var favorites by remember{mutableStateOf(QuickRouting.favorites(c))}
    var applied by remember{mutableStateOf<Map<String,Int>>(emptyMap())}
    var editing by remember{mutableStateOf(false)}
    var busy by remember{mutableStateOf(false)}
    var message by remember{mutableStateOf("")}
    var directTarget by remember{mutableStateOf<String?>(null)}
    var tile by remember{mutableStateOf(QuickRouting.tileEnabled(c))}
    var tileConfirm by remember{mutableStateOf(false)}
    var revision by remember{mutableIntStateOf(0)}
    LaunchedEffect(status,visible,favorites,revision){
        if(!visible)return@LaunchedEffect
        Settings.dataStore.initialize()
        tile=QuickRouting.tileEnabled(c)
        applied=emptyMap()
        if(status!=Status.Started)return@LaunchedEffect
        while(currentCoroutineContext().isActive){
            if(!busy)applied=QuickRouting.actualRoutes(c,favorites)
            delay(1800)
        }
    }
    fun change(pkg:String,vpn:Boolean){
        if(busy)return
        busy=true;message=""
        scope.launch{
            try{message=QuickRouting.set(c,pkg,vpn);revision++}
            finally{busy=false}
        }
    }
    ElevatedCard(Modifier.fillMaxWidth()){
        Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
            Row(verticalAlignment=Alignment.CenterVertically){
                Text("Quick App Routing",fontWeight=FontWeight.Bold,modifier=Modifier.weight(1f))
                TextButton(onClick={editing=true},enabled=!busy){Text("Favorites")}
            }
            for(pkg in favorites.sortedBy{QuickRouting.label(c,it).lowercase()}){
                val route=applied[pkg]?:-1
                Row(verticalAlignment=Alignment.CenterVertically){
                    Column(Modifier.weight(1f)){
                        Text(QuickRouting.label(c,pkg),fontWeight=FontWeight.Medium)
                        Text(when(route){1->"VPN route applied";0->"Direct route applied";else->"Not confirmed"},style=MaterialTheme.typography.bodySmall)
                    }
                    TextButton(onClick={directTarget=pkg},enabled=!busy&&status==Status.Started&&route==1){Text("Direct")}
                    TextButton(onClick={change(pkg,true)},enabled=!busy&&status==Status.Started&&route==0){Text("VPN")}
                }
            }
            if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
            if(message.isNotBlank())Text(message,style=MaterialTheme.typography.bodySmall)
            Row(verticalAlignment=Alignment.CenterVertically){
                Text("Chrome Quick Settings tile",Modifier.weight(1f))
                Switch(checked=tile,onCheckedChange={v->if(v)tileConfirm=true else{QuickRouting.enableTile(c,false);tile=false}})
            }
            Text("Add Chrome route from Android Quick Settings → Edit buttons. Direct exposes your real IP. Route changes can interrupt connections; Android lockdown may block direct apps. Close sensitive tabs before switching.",style=MaterialTheme.typography.bodySmall)
            TextButton(onClick={revision++},enabled=!busy){Text("Refresh routes")}
        }
    }
    directTarget?.let{pkg->AlertDialog(onDismissRequest={directTarget=null},title={Text("Use direct internet?")},text={Text(QuickRouting.label(c,pkg)+" may use your real IP, including existing connections. Close sensitive tabs before switching.")},confirmButton={TextButton(onClick={directTarget=null;change(pkg,false)}){Text("Direct")}},dismissButton={TextButton(onClick={directTarget=null}){Text("Cancel")}})}
    if(tileConfirm)AlertDialog(onDismissRequest={tileConfirm=false},title={Text("Enable one-tap Chrome routing?")},text={Text("The tile switches Chrome between VPN and direct Internet without a confirmation for each tap. Direct can expose your real IP. Tile only works while the VPN server is connected.")},confirmButton={TextButton(onClick={QuickRouting.enableTile(c,true);tile=true;tileConfirm=false}){Text("Enable")}},dismissButton={TextButton(onClick={tileConfirm=false}){Text("Cancel")}})
    if(editing){
        var query by remember{mutableStateOf("")}
        var list by remember{mutableStateOf<List<String>>(emptyList())}
        LaunchedEffect(Unit){
            list=withContext(Dispatchers.IO){
                @Suppress("DEPRECATION")
                c.packageManager.getInstalledApplications(0).filter{it.packageName!=c.packageName&&it.enabled&&c.packageManager.getLaunchIntentForPackage(it.packageName)!=null}.map{it.packageName}.distinct().sortedBy{QuickRouting.label(c,it).lowercase()}
            }
        }
        ModalBottomSheet(onDismissRequest={editing=false}){
            Column(Modifier.padding(horizontal=18.dp)){
                Text("Favorite apps",fontWeight=FontWeight.Bold)
                OutlinedTextField(query,{query=it},singleLine=true,label={Text("Search")},modifier=Modifier.fillMaxWidth())
                LazyColumn(Modifier.heightIn(max=400.dp)){
                    items(list.filter{QuickRouting.label(c,it).contains(query,true)||it.contains(query,true)},key={it}){pkg->
                        Row(verticalAlignment=Alignment.CenterVertically){
                            Checkbox(checked=pkg in favorites,onCheckedChange={on->
                                if(on&&favorites.size>=8)return@Checkbox
                                favorites=if(on)favorites+pkg else favorites-pkg
                                QuickRouting.saveFavorites(c,favorites)
                            })
                            Column{Text(QuickRouting.label(c,pkg));Text(pkg,style=MaterialTheme.typography.bodySmall)}
                        }
                    }
                }
                Text("Up to 8 favorites",style=MaterialTheme.typography.bodySmall)
                Button(onClick={editing=false},modifier=Modifier.fillMaxWidth()){Text("Done")}
            }
        }
    }
}
