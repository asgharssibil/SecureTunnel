package io.nekohasekai.sfa.secure

import android.Manifest
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import io.nekohasekai.libbox.Libbox
import io.nekohasekai.sfa.compose.topbar.LocalScaffoldPadding
import io.nekohasekai.sfa.compose.topbar.OverrideTopBar
import io.nekohasekai.sfa.constant.Status
import io.nekohasekai.sfa.database.Settings
import io.nekohasekai.sfa.vendor.PackageQueryManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.withLock

private data class RoutingApp(val name:String,val pkg:String,val uid:Int,val system:Boolean,val launchable:Boolean,val internet:Boolean,val enabled:Boolean)

private fun searchKey(s:String)=s.lowercase(java.util.Locale.ROOT).replace('ي','ی').replace('ى','ی').replace('ك','ک').replace(Regex("[\\s\\p{M}\\u200C\\u200D_-]+"),"")
private data class RoutingDraft(val enabled:Boolean,val mode:Int,val packages:Set<String>,val managed:Boolean)

private fun currentRouting()=RoutingDraft(
    Settings.perAppProxyEnabled,
    Settings.getEffectivePerAppProxyMode().let{if(it==Settings.PER_APP_PROXY_INCLUDE)it else Settings.PER_APP_PROXY_EXCLUDE},
    Settings.getEffectivePerAppProxyList().toSet(),
    Settings.perAppProxyManagedMode,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SplitTunnelingScreen(onBack:()->Unit,serviceStatus:Status) {
    val context=LocalContext.current
    val pm=context.packageManager
    val scope=rememberCoroutineScope()
    var original by remember{mutableStateOf(currentRouting())}
    var enabled by remember{mutableStateOf(original.enabled)}
    var mode by remember{mutableIntStateOf(original.mode)}
    var selected by remember{mutableStateOf(original.packages-context.packageName)}
    var apps by remember{mutableStateOf<List<RoutingApp>>(emptyList())}
    var query by remember{mutableStateOf("")}
    var showSystem by remember{mutableStateOf(false)}
    var loading by remember{mutableStateOf(true)}
    var failed by remember{mutableStateOf(false)}
    var reload by remember{mutableIntStateOf(0)}
    var saving by remember{mutableStateOf(false)}
    var message by remember{mutableStateOf("")}
    var confirmExit by remember{mutableStateOf(false)}
    var confirmInclude by remember{mutableStateOf(false)}
    var confirmOverride by remember{mutableStateOf(false)}
    val include=mode==Settings.PER_APP_PROXY_INCLUDE
    val transition=serviceStatus==Status.Starting||serviceStatus==Status.Stopping
    val changed=original.enabled!=enabled||original.mode!=mode||(original.packages-context.packageName)!=selected||(enabled&&original.managed)
    val canSave=(changed||enabled)&&!saving&&!transition&&(!enabled||!loading&&!failed)&&(!enabled||!include||selected.any{p->apps.any{it.pkg==p}})
    LaunchedEffect(reload){
        loading=true;failed=false
        try {
            Settings.dataStore.initialize()
            if(reload==0){
                original=currentRouting()
                enabled=original.enabled;mode=original.mode;selected=original.packages-context.packageName
            }
            apps=withContext(Dispatchers.IO){
                PackageQueryManager.getInstalledPackages(PackageManager.GET_PERMISSIONS).mapNotNull{p->
                    val ai=p.applicationInfo?:return@mapNotNull null
                    if(p.packageName==context.packageName)return@mapNotNull null
                    val system=(ai.flags and ApplicationInfo.FLAG_SYSTEM)!=0
                    val launcher=runCatching{pm.getLaunchIntentForPackage(p.packageName)!=null}.getOrDefault(false)
                    RoutingApp(runCatching{pm.getApplicationLabel(ai).toString()}.getOrDefault(p.packageName),p.packageName,ai.uid,system,launcher,p.requestedPermissions?.contains(Manifest.permission.INTERNET)==true,ai.enabled)
                }.distinctBy{it.pkg}.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER){it.name})
            }
        } catch(e:CancellationException){throw e}
        catch(e:Exception){failed=true}
        finally{loading=false}
    }
    val visible=remember(apps,showSystem,query,selected){
        apps.filter{(showSystem||!it.system||it.launchable||it.pkg in selected||query.isNotBlank())&&(query.isBlank()||searchKey(it.name).contains(searchKey(query))||searchKey(it.pkg).contains(searchKey(query)))}
            .sortedWith(compareByDescending<RoutingApp>{it.pkg in selected}.thenBy(String.CASE_INSENSITIVE_ORDER){it.name})
    }
    fun leave(){
        if(saving)return
        if(changed)confirmExit=true else onBack()
    }
    fun applyChanges(){
        if(!canSave)return
        saving=true;message=""
        val draft=RoutingDraft(enabled,mode,selected-context.packageName,false)
        scope.launch {
            try {
                QuickRouting.lock.withLock {
                    withContext(NonCancellable) {
                        val liveStatus=QuickRouting.serviceStatus(context)
                        val running=liveStatus==Status.Started.ordinal
                        if((liveStatus!=null&&liveStatus!=Status.Started.ordinal&&liveStatus!=Status.Stopped.ordinal)||
                            (liveStatus==null&&serviceStatus!=Status.Stopped)){
                            message="VPN is changing state or cannot be reached. Retry after reconnecting."
                            return@withContext
                        }
                        val active=if(running)QuickRouting.activeProfile(context)else Settings.selectedProfile
                        if(running&&(active<0L||active!=Settings.selectedProfile)){
                            message="Active VPN profile is not confirmed. Reconnect first."
                            return@withContext
                        }
                        val profilePolicy=QuickRouting.profileAppPolicy(active)
                        if(running&&profilePolicy==null){
                            message="Cannot confirm a single auto-route TUN for this profile."
                            return@withContext
                        }
                        val bypass=if(draft.enabled)draft.mode==Settings.PER_APP_PROXY_INCLUDE||draft.packages.isNotEmpty() else profilePolicy?.hasBypass==true
                        val flags=if(running)QuickRouting.protection(context) else -1
                        if(running&&bypass&&(flags<0||flags and 2!=0)){
                            message="Direct apps cannot be confirmed with lockdown on or unknown. Review system VPN settings; no change made."
                            return@withContext
                        }
                        val oldEnabled=Settings.perAppProxyEnabled
                        val oldMode=Settings.perAppProxyMode
                        val oldList=Settings.perAppProxyList.toSet()
                        val oldManaged=Settings.perAppProxyManagedMode
                        val oldEffective=currentRouting()
                        fun expected(d:RoutingDraft,p:String)=if(PrivacyGuard.isGuarded(context,p))1 else if(!d.enabled)profilePolicy?.route(p)?:1 else if(d.mode==Settings.PER_APP_PROXY_INCLUDE){if(p in d.packages)1 else 0}else{if(p in d.packages)0 else 1}
                        val candidates=(draft.packages+oldEffective.packages+profilePolicy?.packages.orEmpty()+setOf(QuickRouting.CHROME)+apps.take(1).map{it.pkg}).filter{pkg->apps.any{it.pkg==pkg}}.toSet()
                        if(running&&candidates.isEmpty()){
                            message="No installed app routes available to verify."
                            return@withContext
                        }
                        val applied=runCatching {
                            withContext(Dispatchers.IO){
                                Settings.perAppProxyMode=draft.mode;Settings.perAppProxyList=draft.packages
                                if(draft.enabled)Settings.perAppProxyManagedMode=false
                                Settings.perAppProxyEnabled=draft.enabled;Settings.dataStore.flush()
                                if(running)check(QuickRouting.reload(context,active))
                            }
                            !running||QuickRouting.verifyRoutes(context,candidates.associateWith{expected(draft,it)})
                        }.getOrDefault(false)
                        if(applied){QuickRouting.refreshTile(context);original=currentRouting();onBack()}
                        else{
                            val restored=runCatching{
                                withContext(Dispatchers.IO){
                                    Settings.perAppProxyMode=oldMode;Settings.perAppProxyList=oldList
                                    Settings.perAppProxyManagedMode=oldManaged;Settings.perAppProxyEnabled=oldEnabled
                                    Settings.dataStore.flush()
                                    if(QuickRouting.serverRunning(context)&&Settings.selectedProfile==active)check(QuickRouting.reload(context,active))
                                }
                                !running||QuickRouting.verifyRoutes(context,candidates.associateWith{expected(oldEffective,it)})
                            }.getOrDefault(false)
                            QuickRouting.refreshTile(context)
                            original=currentRouting()
                            message=if(restored)"Change failed; previous route restored." else "Active route unconfirmed. Stop sensitive traffic and reconnect."
                        }
                    }
                }
            }catch(e:CancellationException){throw e}
            catch(e:Exception){message="Could not save routing settings. Reopen this screen and retry."}
            finally{saving=false}
        }
    }
    BackHandler { leave() }
    OverrideTopBar {
        TopAppBar(title={Text("Split Tunneling",maxLines=1,overflow=TextOverflow.Ellipsis)},navigationIcon={IconButton(onClick=::leave,enabled=!saving){Icon(Icons.AutoMirrored.Filled.ArrowBack,"Back")}})
    }
    Column(Modifier.fillMaxSize().padding(LocalScaffoldPadding.current).padding(horizontal=16.dp)) {
        ElevatedCard(Modifier.fillMaxWidth(),shape=RoundedCornerShape(20.dp)){
            Row(Modifier.fillMaxWidth().padding(14.dp),verticalAlignment=Alignment.CenterVertically){
                Column(Modifier.weight(1f)){
                    Text("Split Tunneling",fontWeight=FontWeight.Bold,style=MaterialTheme.typography.titleMedium)
                    Text(if(enabled)"Custom app routing" else "Off · imported profile routing applies",style=MaterialTheme.typography.bodySmall)
                }
                Switch(checked=enabled,onCheckedChange={enabled=it},enabled=!saving)
            }
        }
        AnimatedVisibility(enabled){
            Column(Modifier.fillMaxWidth().padding(top=8.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
                Card(onClick={mode=Settings.PER_APP_PROXY_EXCLUDE},enabled=!saving,colors=CardDefaults.cardColors(containerColor=if(!include)MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow)){
                    Row(Modifier.fillMaxWidth().padding(8.dp),verticalAlignment=Alignment.CenterVertically){
                        RadioButton(selected=!include,onClick={mode=Settings.PER_APP_PROXY_EXCLUDE},enabled=!saving)
                        Column(Modifier.weight(1f)){Text("Bypass VPN",fontWeight=FontWeight.SemiBold);Text("Selected apps use direct internet",style=MaterialTheme.typography.bodySmall)}
                    }
                }
                Card(onClick={mode=Settings.PER_APP_PROXY_INCLUDE},enabled=!saving,colors=CardDefaults.cardColors(containerColor=if(include)MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow)){
                    Row(Modifier.fillMaxWidth().padding(8.dp),verticalAlignment=Alignment.CenterVertically){
                        RadioButton(selected=include,onClick={mode=Settings.PER_APP_PROXY_INCLUDE},enabled=!saving)
                        Column(Modifier.weight(1f)){Text("VPN only for selected apps",fontWeight=FontWeight.SemiBold);Text("Other apps use direct internet",style=MaterialTheme.typography.bodySmall)}
                    }
                }
                Text("Apply replaces imported profile app rules and automatic app selection with this manual list. Turning Split Tunneling off restores imported profile rules.",style=MaterialTheme.typography.bodySmall)
                OutlinedTextField(query,{query=it},modifier=Modifier.fillMaxWidth(),placeholder={Text("Search apps")},leadingIcon={Icon(Icons.Default.Search,"Search")},singleLine=true,enabled=!saving)
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                    Text("${selected.size} selected · ${apps.size} apps",fontWeight=FontWeight.Medium,modifier=Modifier.weight(1f),style=MaterialTheme.typography.bodySmall)
                    TextButton(onClick={reload++},enabled=!saving&&!loading){Text("Refresh")}
                    TextButton(onClick={showSystem=!showSystem},enabled=!saving){Text(if(showSystem)"Hide system" else "Show all")}
                    TextButton(onClick={selected=emptySet()},enabled=!saving&&selected.isNotEmpty()){Text("Clear")}
                }
            }
        }
        if(enabled){
            if(loading)LinearProgressIndicator(Modifier.fillMaxWidth())
            if(failed)Row(verticalAlignment=Alignment.CenterVertically){Text("Cannot load apps",Modifier.weight(1f));TextButton(onClick={reload++}){Text("Retry")}}
            LazyColumn(Modifier.weight(1f),contentPadding=PaddingValues(vertical=4.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
                items(visible,key={it.pkg}){app->
                    val guarded=PrivacyGuard.isGuarded(context,app.pkg)
                    val checked=if(guarded)include else app.pkg in selected
                    val sameUid=apps.filter{it.uid==app.uid}.map{it.pkg}.toSet()
                    fun toggle(){selected=if(checked)selected-sameUid else selected+sameUid}
                    val icon by produceState<Bitmap?>(null,app.pkg){
                        value=withContext(Dispatchers.IO){runCatching{pm.getApplicationIcon(app.pkg).toBitmap(72,72)}.getOrNull()}
                    }
                    Surface(color=if(checked)MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,shape=RoundedCornerShape(14.dp),modifier=Modifier.fillMaxWidth().clickable(enabled=!saving&&!guarded,onClick=::toggle)){
                        Row(Modifier.fillMaxWidth().padding(horizontal=10.dp,vertical=6.dp),verticalAlignment=Alignment.CenterVertically){
                            val bitmap=icon
                            if(bitmap!=null)Image(bitmap.asImageBitmap(),null,Modifier.size(36.dp))else Box(Modifier.size(36.dp))
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)){Text(app.name,maxLines=1,overflow=TextOverflow.Ellipsis,fontWeight=FontWeight.Medium);Text(app.pkg,maxLines=1,overflow=TextOverflow.Ellipsis,style=MaterialTheme.typography.bodySmall);if(guarded)Text("App Privacy Guard · VPN required",style=MaterialTheme.typography.labelSmall);if(!app.enabled||!app.internet)Text(if(!app.enabled)"Disabled app" else "No Internet permission reported",style=MaterialTheme.typography.labelSmall)}
                            Checkbox(checked=checked,onCheckedChange={toggle()},enabled=!saving&&!guarded)
                        }
                    }
                }
                if(!loading&&!failed&&visible.isEmpty())item{Text("No matching apps. Try Show all or the package name. Secure Folder / work-profile apps may not be visible.",Modifier.padding(12.dp))}
            }
        }else Spacer(Modifier.weight(1f))
        if(enabled&&include&&selected.none{p->apps.any{it.pkg==p}}&&!loading&&!failed)Text("Select at least one app before applying this mode.",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.error)
        Text("If bypassed apps lose Internet after reconnect, check Android lockdown. Disabling lockdown allows direct traffic when VPN stops; do not disable it if you need full protection.",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        TextButton(onClick={context.startActivity(Intent(android.provider.Settings.ACTION_VPN_SETTINGS))},enabled=!saving){Text("Check Android Kill Switch")}
        if(message.isNotBlank())Text(message,color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall)
        Button(onClick={if(enabled&&include)confirmInclude=true else confirmOverride=true},enabled=canSave,modifier=Modifier.fillMaxWidth().padding(vertical=10.dp)){
            if(saving)CircularProgressIndicator(Modifier.size(20.dp),strokeWidth=2.dp)else Text(if(changed)"Apply" else "Reapply routing")
        }
    }
    if(confirmExit)AlertDialog(onDismissRequest={confirmExit=false},title={Text("Discard changes?")},text={Text("Your unsaved routing choices will not be applied.")},confirmButton={TextButton(onClick={confirmExit=false;onBack()}){Text("Discard")}},dismissButton={TextButton(onClick={confirmExit=false}){Text("Keep editing")}})
    if(confirmOverride)AlertDialog(onDismissRequest={confirmOverride=false},title={Text("Apply app routing?")},text={Text(if(enabled)"This replaces imported profile app restrictions with the displayed list. Selected bypass apps may expose your real IP." else "This restores the imported profile's app restrictions, which may allow direct Internet access.")},confirmButton={TextButton(onClick={confirmOverride=false;applyChanges()}){Text("Apply")}},dismissButton={TextButton(onClick={confirmOverride=false}){Text("Cancel")}})
    if(confirmInclude)AlertDialog(onDismissRequest={confirmInclude=false},title={Text("Only selected apps use VPN?")},text={Text("All other apps may connect directly using your real IP address.")},confirmButton={TextButton(onClick={confirmInclude=false;applyChanges()}){Text("Apply")}},dismissButton={TextButton(onClick={confirmInclude=false}){Text("Cancel")}})
}
