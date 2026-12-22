package io.nekohasekai.sfa.secure

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.compose.viewModel
import io.nekohasekai.sfa.compose.screen.qrscan.QRScanViewModel
import android.view.WindowManager
import io.nekohasekai.sfa.compose.component.qr.QRScanSheet
import io.nekohasekai.sfa.compose.screen.qrscan.QRScanResult
import io.nekohasekai.sfa.compose.theme.Theme
import io.nekohasekai.sfa.database.Profile
import io.nekohasekai.sfa.database.ProfileManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

class SubscriptionActivity:ComponentActivity(){
    companion object { const val EXTRA_IMPORT_MODE="secure_import_mode" }
    private var mode=""
    private var launchImport by mutableStateOf(false)
    private var pendingPaste=false
    private var imported by mutableStateOf(false)
    private fun pasteInput(){
        val cb=getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = try {
            cb.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
        } catch (_: SecurityException) { null }
        when {
            clip.isNullOrBlank() -> message = "No clipboard text available. Paste or enter your configuration."
            clip.length > 8_000_000 -> message = "Configuration exceeds the size limit."
            else -> {
                input = clip
                message = "Configuration loaded. Tap Import & validate."
            }
        }
    }
    override fun onWindowFocusChanged(hasFocus:Boolean){
        super.onWindowFocusChanged(hasFocus)
        if(hasFocus&&pendingPaste){pendingPaste=false;pasteInput()}
    }
    private lateinit var store:SubscriptionStore
    private var data by mutableStateOf<List<Subscription>>(emptyList())
    private var localProfiles by mutableStateOf<List<Profile>>(emptyList())
    private var pendingLocalRemove by mutableStateOf<Profile?>(null)
    private var input by mutableStateOf("")
    private var name by mutableStateOf("")
    private var busy by mutableStateOf(false)
    private var message by mutableStateOf("")
    private var scan by mutableStateOf(false)
    private var pendingRemove by mutableStateOf<Subscription?>(null)
    private val picker=registerForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null) runTask{
            input=withContext(Dispatchers.IO){
                contentResolver.openInputStream(uri)?.use{reader->
                    val out=java.io.ByteArrayOutputStream();val b=ByteArray(8192)
                    while(true){val n=reader.read(b);if(n<0)break;require(out.size()+n<=8_000_000);out.write(b,0,n)}
                    WireConfig.fileText(out.toByteArray())
                }?:error("Empty file")
            }
            message="File loaded. Tap Import."
        }
    }
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        store=SubscriptionStore(this);data=store.list()
        mode=intent.getStringExtra(EXTRA_IMPORT_MODE).orEmpty().takeIf{it in listOf("link","paste","qr","file")}.orEmpty()
        launchImport=savedInstanceState==null&&mode.isNotBlank()
        pendingPaste=launchImport&&mode=="paste"
        setContent { Theme(dynamicColor=false){Screen()} }
    }
    private suspend fun refreshLists(){
        val (subscriptions,locals)=withContext(Dispatchers.IO){
            val subscriptions=store.list()
            val profiles=ProfileManager.list()
            val ids=profiles.map{it.id}.toSet()
            subscriptions.filter{it.profileId in ids} to profiles.filter{p->subscriptions.none{it.profileId==p.id}}
        }
        data=subscriptions;localProfiles=locals
    }
    override fun onResume(){super.onResume();if(::store.isInitialized&&!busy)lifecycleScope.launch{refreshLists()}}
    private fun runTask(errorMessage:String="Import or update failed. For Amnezia, export a native client .conf or a compatible vpn:// key; administrator/API exports and unsupported options are not imported.",block:suspend ()->Unit){
        if(busy)return
        busy=true;message=""
        lifecycleScope.launch{
            try{block()}catch(e:kotlinx.coroutines.CancellationException){throw e}catch(e:Exception){message=errorMessage}
            finally{busy=false;refreshLists()}
        }
    }
    private fun importNow()=runTask{
        val item=store.add(name,input)
        input="";name=""
        imported=true
        val result=store.select(item.id)
        message="Imported ${item.count} servers · ${item.skipped} skipped. "+result
    }
    @OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
    @Composable private fun Screen(){
        LaunchedEffect(Unit){
            if(launchImport){
                launchImport=false
                when(mode){
                    "file"->picker.launch(arrayOf("*/*"))
                    "qr"->scan=true
                }
            }
        }
        val importTitle=when(mode){"link"->"Subscription link";"paste"->"Paste configuration";"qr"->"Scan QR code";"file"->"Import file";else->"VPN profiles"}
        Scaffold(bottomBar = {
            if (busy || message.isNotBlank()) Column(Modifier.navigationBarsPadding().imePadding()) {
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                ActionNotice(message) { message = "" }
            }
        }, topBar={TopAppBar(title={Text(importTitle)},navigationIcon={TextButton(onClick={finish()}){Text("Back")}},actions={TextButton(onClick={startActivity(Intent(this@SubscriptionActivity,PrivacyActivity::class.java))}){Text("Privacy")}})}){pad->
            LazyColumn(Modifier.fillMaxSize().padding(pad),contentPadding=PaddingValues(16.dp),verticalArrangement=Arrangement.spacedBy(14.dp)){
                item{
                    Text("SECURETUNNEL",style=MaterialTheme.typography.labelLarge,color=MaterialTheme.colorScheme.primary)
                    if(mode.isBlank()){
                        Text("Your network, your choice.",style=MaterialTheme.typography.headlineSmall,fontWeight=FontWeight.Bold)
                        Text("${data.size+localProfiles.size} profiles · ${data.sumOf{it.count}} imported servers")
                    }

                }
                item{
                    ElevatedCard(Modifier.fillMaxWidth()){
                        Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
                            Text("Add VPN profile",style=MaterialTheme.typography.titleLarge)
                            OutlinedTextField(name,{name=it},label={Text("Name (optional, detected automatically)")},modifier=Modifier.fillMaxWidth(),singleLine=true,enabled=!busy)
                            OutlinedTextField(input,{input=it},label={Text(if(mode=="link")"HTTPS subscription link" else "VPN configuration / vpn:// / JSON")},modifier=Modifier.fillMaxWidth(),maxLines=5,enabled=!busy)
                            FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                                OutlinedButton(enabled=!busy,onClick={
                                    pasteInput()
                                }){Text("Paste")}
                                OutlinedButton(enabled=!busy,onClick={scan=true}){Text("Scan QR")}
                                OutlinedButton(enabled=!busy,onClick={picker.launch(arrayOf("*/*"))}){Text("Choose file")}
                            }
                            Button(onClick={importNow()},enabled=!busy&&input.isNotBlank(),modifier=Modifier.fillMaxWidth()){Text("Import & validate")}
                            if(imported&&mode.isNotBlank()) OutlinedButton(onClick={finish()},modifier=Modifier.fillMaxWidth()){Text("Return to Home")}
                            Text("Paste a client key, scan a QR, or import .conf / .vpn / JSON. AmneziaWG uses its native engine; client exports only. No administrator provisioning. Private keys remain in app storage.",style=MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                if(mode.isBlank()) item{
                    FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        OutlinedButton(enabled=!busy&&data.any{it.url.isNotEmpty()},onClick={runTask{
                            var ok=0;var bad=0
                            for (s in store.list().filter { it.url.isNotEmpty() }) {
                                try { store.refresh(s.id); ok++ }
                                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                                catch (_: Exception) { bad++ }
                            }
                            message="Updated $ok · failed $bad. Check the active profile on Home."
                        }}){Text("Refresh all")}
                        OutlinedButton(onClick={finish()}){Text("VPN dashboard")}
                    }
                }
                if(mode.isBlank()) items(data,key={it.id}){s->
                    ElevatedCard(Modifier.fillMaxWidth()){
                        Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                            Text(s.name,style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Bold)
                            Text("${s.count} servers · ${s.skipped} skipped")
                            Text("Updated "+DateFormat.getDateTimeInstance().format(Date(s.updated)),style=MaterialTheme.typography.bodySmall)
                            Text(if(s.generated)"Lowest latency + Balance + manual selection • Test servers in Home / Server" else "Native sing-box JSON • original routing preserved",style=MaterialTheme.typography.bodySmall)
                            if(s.url.isNotEmpty()) Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                                Text("Daily auto-update");Switch(s.auto,{value->runTask{store.setAuto(s.id,value)}},enabled=!busy)
                            }
                            FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                                Button(enabled=!busy,onClick={runTask{message=store.select(s.id)}}){Text("Select")}
                                if(s.url.isNotEmpty()) OutlinedButton(enabled=!busy,onClick={runTask("Refresh failed. Check the subscription and active tunnel before retrying."){val t=store.refresh(s.id);message="Updated ${t.count} servers. Check the active profile on Home."}}){Text("Refresh")}
                                TextButton(enabled=!busy,onClick={pendingRemove=s}){Text("Delete")}
                            }
                            OutlinedButton(enabled=!busy,onClick={ProfileShareActivity.open(this@SubscriptionActivity,s.profileId)},modifier=Modifier.fillMaxWidth()){Text("Share")}
                        }
                    }
                }
                if(mode.isBlank()&&localProfiles.isNotEmpty()) item{
                    Text("Local profiles",style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.Bold)
                    Text("Standalone or previously detached profiles. Delete only the profiles you no longer need.",style=MaterialTheme.typography.bodySmall)
                }
                if(mode.isBlank()) items(localProfiles,key={ "local-"+it.id }){p->
                    ElevatedCard(Modifier.fillMaxWidth()){
                        Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                            Text(p.name,style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Bold)
                            Text("Local profile")
                            FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                                Button(enabled=!busy,onClick={runTask{message=store.selectProfile(p.id)}}){Text("Select")}
                                TextButton(enabled=!busy,onClick={pendingLocalRemove=p}){Text("Delete")}
                            }
                            OutlinedButton(enabled=!busy,onClick={ProfileShareActivity.open(this@SubscriptionActivity,p.id)},modifier=Modifier.fillMaxWidth()){Text("Share")}
                        }
                    }
                }
            }
        }
        if(scan) {
        val scanner: QRScanViewModel = viewModel()
        scanner.subscriptionTextMode = true
        DisposableEffect(scanner) { onDispose { scanner.subscriptionTextMode = false } }
        QRScanSheet(onDismiss={scan=false},onScanResult={r->
            scan=false
            when(r){
                is QRScanResult.RemoteProfile->{
                    val u=r.uri
                    input=if(u.scheme=="sing-box")runCatching{io.nekohasekai.libbox.Libbox.parseRemoteProfileImportLink(u.toString()).url}.getOrDefault("") else u.toString()
                    message=if(input.isBlank())"Unsupported QR payload" else "QR loaded. Tap Import."
                }
                is QRScanResult.QRSData->{
                    val raw=String(r.data,Charsets.UTF_8)
                    input=if(raw.startsWith("sing-box://import-remote-profile"))runCatching{io.nekohasekai.libbox.Libbox.parseRemoteProfileImportLink(raw).url}.getOrDefault("") else raw
                    message=if(input.isBlank())"Unsupported QR payload" else "QR loaded. Tap Import."
                }
            }
        },viewModel=scanner)
        }
        pendingRemove?.let{s->AlertDialog(onDismissRequest={pendingRemove=null},title={Text("Delete VPN profile?")},text={Text("Delete this subscription and its saved VPN configuration? If it is connected, select another profile or disconnect first.")},confirmButton={TextButton(onClick={pendingRemove=null;runTask("Could not complete profile deletion. Refresh the list and retry."){message=store.remove(s.id)}}){Text("Delete")}},dismissButton={TextButton(onClick={pendingRemove=null}){Text("Cancel")}})}
        pendingLocalRemove?.let{p->AlertDialog(onDismissRequest={pendingLocalRemove=null},title={Text("Delete local profile?")},text={Text("Delete this saved VPN configuration? If it is connected, select another profile or disconnect first.")},confirmButton={TextButton(onClick={pendingLocalRemove=null;runTask("Could not complete profile deletion. Refresh the list and retry."){message=store.removeProfile(p.id)}}){Text("Delete")}},dismissButton={TextButton(onClick={pendingLocalRemove=null}){Text("Cancel")}})}
    }
}
