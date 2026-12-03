package io.nekohasekai.sfa.secure

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

class SubscriptionActivity:ComponentActivity(){
    private lateinit var store:SubscriptionStore
    private var data by mutableStateOf<List<Subscription>>(emptyList())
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
        setContent { Theme(dynamicColor=false){Screen()} }
    }
    override fun onResume(){super.onResume();if(::store.isInitialized&&!busy)data=store.list()}
    private fun runTask(block:suspend ()->Unit){
        if(busy)return
        busy=true;message=""
        lifecycleScope.launch{
            try{block()}catch(e:kotlinx.coroutines.CancellationException){throw e}catch(e:Exception){message="Import or update failed. For Amnezia, export a native client .conf or a compatible vpn:// key; administrator/API exports and unsupported options are not imported."}
            finally{busy=false;data=store.list()}
        }
    }
    private fun importNow()=runTask{
        val item=store.add(name,input)
        input="";name=""
        message="Imported ${item.count} servers · ${item.skipped} unsupported/invalid entries skipped. Use Select to choose it in the VPN dashboard."
    }
    @OptIn(ExperimentalMaterial3Api::class)
    @Composable private fun Screen(){
        Scaffold(topBar={TopAppBar(title={Text("Subscriptions")},navigationIcon={TextButton(onClick={finish()}){Text("Back")}},actions={TextButton(onClick={startActivity(Intent(this@SubscriptionActivity,PrivacyActivity::class.java))}){Text("Privacy")}})}){pad->
            LazyColumn(Modifier.fillMaxSize().padding(pad),contentPadding=PaddingValues(16.dp),verticalArrangement=Arrangement.spacedBy(14.dp)){
                item{
                    Text("SECURETUNNEL",style=MaterialTheme.typography.labelLarge,color=MaterialTheme.colorScheme.primary)
                    Text("Your network, your choice.",style=MaterialTheme.typography.headlineSmall,fontWeight=FontWeight.Bold)
                    Text("${data.size} subscriptions · ${data.sumOf{it.count}} imported servers")
                    AnimatedVisibility(busy){LinearProgressIndicator(Modifier.fillMaxWidth().padding(top=8.dp))}
                    AnimatedVisibility(message.isNotEmpty()){Text(message,Modifier.padding(top=10.dp),color=MaterialTheme.colorScheme.primary)}
                }
                item{
                    ElevatedCard(Modifier.fillMaxWidth()){
                        Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
                            Text("Add VPN profile",style=MaterialTheme.typography.titleLarge)
                            OutlinedTextField(name,{name=it},label={Text("Name (optional, detected automatically)")},modifier=Modifier.fillMaxWidth(),singleLine=true,enabled=!busy)
                            OutlinedTextField(input,{input=it},label={Text("Subscription / vpn:// / WireGuard / Amnezia / JSON")},modifier=Modifier.fillMaxWidth(),maxLines=5,enabled=!busy)
                            Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                                OutlinedButton(enabled=!busy,onClick={
                                    val cb=getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    input=cb.primaryClip?.getItemAt(0)?.coerceToText(this@SubscriptionActivity)?.toString().orEmpty()
                                }){Text("Paste")}
                                OutlinedButton(enabled=!busy,onClick={scan=true}){Text("QR")}
                                OutlinedButton(enabled=!busy,onClick={picker.launch(arrayOf("*/*"))}){Text("File")}
                            }
                            Button(onClick={importNow()},enabled=!busy&&input.isNotBlank(),modifier=Modifier.fillMaxWidth()){Text("Import & validate")}
                            Text("Paste a client key, scan a QR, or import .conf / .vpn / JSON. AmneziaWG uses its native engine; client exports only. No administrator provisioning. Private keys remain in app storage.",style=MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                item{
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        OutlinedButton(enabled=!busy&&data.any{it.url.isNotEmpty()},onClick={runTask{
                            var ok=0;var bad=0
                            for(s in store.list().filter{it.url.isNotEmpty()}){if(runCatching{store.refresh(s.id)}.isSuccess)ok++ else bad++}
                            message="Updated $ok · failed $bad. Restart active tunnel to apply updates."
                        }}){Text("Refresh all")}
                        OutlinedButton(onClick={finish()}){Text("VPN dashboard")}
                    }
                }
                items(data,key={it.id}){s->
                    ElevatedCard(Modifier.fillMaxWidth()){
                        Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                            Text(s.name,style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Bold)
                            Text("${s.count} servers · ${s.skipped} skipped")
                            Text("Updated "+DateFormat.getDateTimeInstance().format(Date(s.updated)),style=MaterialTheme.typography.bodySmall)
                            Text(if(s.generated)"Lowest latency + Balance + manual selection • Test servers in Home / Proxies" else "Native sing-box JSON • original routing preserved",style=MaterialTheme.typography.bodySmall)
                            if(s.url.isNotEmpty()) Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                                Text("Daily auto-update");Switch(s.auto,{value->runTask{store.setAuto(s.id,value)}},enabled=!busy)
                            }
                            Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                                Button(enabled=!busy,onClick={runTask{store.select(s.id);message="Profile selected. Return to dashboard and connect or restart VPN."}}){Text("Select")}
                                if(s.url.isNotEmpty()) OutlinedButton(enabled=!busy,onClick={runTask{val t=store.refresh(s.id);message="Updated ${t.count} servers. Restart active tunnel to apply."}}){Text("Refresh")}
                                TextButton(enabled=!busy,onClick={pendingRemove=s}){Text("Remove")}
                            }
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
        pendingRemove?.let{s->AlertDialog(onDismissRequest={pendingRemove=null},title={Text("Remove subscription?")},text={Text("The imported VPN profile remains in Profiles. Only subscription tracking and refresh are removed.")},confirmButton={TextButton(onClick={pendingRemove=null;runTask{store.remove(s.id)}}){Text("Remove")}},dismissButton={TextButton(onClick={pendingRemove=null}){Text("Cancel")}})}
    }
}
