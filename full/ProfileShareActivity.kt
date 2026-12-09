package io.nekohasekai.sfa.secure

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.PersistableBundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import io.nekohasekai.libbox.Libbox
import io.nekohasekai.sfa.compose.theme.Theme
import io.nekohasekai.sfa.database.ProfileManager
import io.nekohasekai.sfa.database.TypedProfile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

private const val MAX_CONFIG=8_000_000
private const val MAX_COPY=128_000
private data class SharePayload(val title:String,val url:String,val config:String)
class ProfileShareActivity:ComponentActivity(){
    companion object {
        private const val PROFILE_ID="share_profile_id"
        private const val SERVER_TAG="share_server_tag"
        fun open(context:Context,id:Long,serverTag:String?=null){
            if(id<0)return
            context.startActivity(Intent(context,ProfileShareActivity::class.java).putExtra(PROFILE_ID,id).apply{
                if(serverTag!=null)putExtra(SERVER_TAG,serverTag)
            })
        }
    }
    private var payload by mutableStateOf<SharePayload?>(null)
    private var message by mutableStateOf("")
    private var loading by mutableStateOf(true)
    private var exporting by mutableStateOf(false)
    private var showQr by mutableStateOf(false)
    private val export=registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")){uri->
        val text=payload?.config
        if(uri!=null){
            if(text.isNullOrBlank()){message="Profile no longer available. Reopen Share.";return@registerForActivityResult}
            exporting=true
            lifecycleScope.launch{
                try{
                    withContext(Dispatchers.IO){
                        contentResolver.openOutputStream(uri,"wt")?.use{it.write(text.toByteArray(Charsets.UTF_8))}?:error("No output")
                    }
                    message="Configuration saved. Keep this file private."
                }catch(e:CancellationException){throw e}
                catch(_:Exception){message="Could not save configuration."}
                finally{exporting=false}
            }
        }
    }
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setContent{Theme(dynamicColor=false){Screen()}}
        lifecycleScope.launch{
            try{
                val id=intent.getLongExtra(PROFILE_ID,-1L)
                val tag=intent.getStringExtra(SERVER_TAG)
                payload=withContext(Dispatchers.IO){load(id,tag)}
            }catch(e:CancellationException){throw e}
            catch(_:Exception){message="Cannot read or export this profile. It may have been deleted or updated."}
            finally{loading=false}
        }
    }
    private suspend fun load(id:Long,tag:String?):SharePayload{
        val p=ProfileManager.get(id)?:error("Missing profile")
        val sub=SubscriptionStore(this).list().firstOrNull{it.profileId==id}
        val url=(sub?.url?.takeIf{it.isNotBlank()}?:p.typed.remoteURL.takeIf{p.typed.type==TypedProfile.Type.Remote}.orEmpty()).takeIf{it.startsWith("https://")} .orEmpty()
        val file=File(p.typed.path)
        // The URL remains shareable even if a cached remote configuration is absent.
        val raw=if(file.isFile&&file.length() in 1L..MAX_CONFIG.toLong())file.inputStream().use{stream->
            val out=java.io.ByteArrayOutputStream()
            val buffer=ByteArray(8192)
            while(true){val n=stream.read(buffer);if(n<0)break;require(out.size()+n<=MAX_CONFIG);out.write(buffer,0,n)}
            out.toString("UTF-8")
        }else ""
        if(tag!=null){
            require(sub?.generated==true&&raw.isNotBlank())
            val isolated=singleServer(raw,tag)
            Libbox.checkConfig(isolated)
            return SharePayload(tag,url,isolated)
        }
        require(raw.isNotBlank()||url.isNotBlank())
        return SharePayload(p.name,url,raw)
    }
    // Only our generated group shape can be safely narrowed. Keep all original
    // DNS/routing/transport settings, including native WireGuard peer fields.
    private fun singleServer(raw:String,tag:String):String{
        val root=JSONObject(raw)
        val out=root.getJSONArray("outbounds")
        val endpoints=root.optJSONArray("endpoints")?:JSONArray()
        fun objects(a:JSONArray)=(0 until a.length()).map{a.getJSONObject(it)}
        val outList=objects(out)
        val epList=objects(endpoints)
        val groupTags=setOf("Select server","Auto • Best server","Balance • Round robin")
        require(tag !in groupTags)
        val selected=(outList+epList).single{it.optString("tag")==tag}
        require(selected.optString("type") in setOf("vless","vmess","trojan","shadowsocks","hysteria2","wireguard"))
        val selector=outList.single{it.optString("tag")=="Select server"&&it.optString("type")=="selector"}
        val members=selector.getJSONArray("outbounds")
        require((0 until members.length()).any{members.optString(it)==tag})
        val next=JSONArray()
        for(o in outList){
            val name=o.optString("tag")
            if(name in groupTags){
                require(o.optString("type") in setOf("selector","urltest"))
                o.put("outbounds",JSONArray().put(tag))
                if(o.optString("type")=="selector")o.put("default",tag)
                next.put(o)
            }else if(name==tag)next.put(o)
        }
        root.put("outbounds",next)
        val chosenEndpoints=JSONArray()
        epList.filter{it.optString("tag")==tag}.forEach{chosenEndpoints.put(it)}
        if(chosenEndpoints.length()==0)root.remove("endpoints")else root.put("endpoints",chosenEndpoints)
        return root.toString()
    }
    private fun copy(text:String,label:String){
        if(text.toByteArray(Charsets.UTF_8).size>MAX_COPY){message="Too large for safe clipboard copying. Save the JSON file instead.";return}
        try{
            val clip=ClipData.newPlainText(label,text)
            if(Build.VERSION.SDK_INT>=24)clip.description.extras=PersistableBundle().apply{
                putBoolean("android.content.extra.IS_SENSITIVE",true)
            }
            (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(clip)
            message="Copied. This may contain private credentials."
        }catch(_:Exception){message="Could not copy. Try saving the configuration instead."}
    }
    private fun makeQr(text:String):Bitmap?{
        if(text.isBlank()||text.toByteArray(Charsets.UTF_8).size>2953)return null
        return runCatching{
            val matrix=QRCodeWriter().encode(text,BarcodeFormat.QR_CODE,768,768,mapOf(
                EncodeHintType.CHARACTER_SET to "UTF-8",
                EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.L,
                EncodeHintType.MARGIN to 4
            ))
            val pixels=IntArray(matrix.width*matrix.height){i->if(matrix[i%matrix.width,i/matrix.width])Color.BLACK else Color.WHITE}
            Bitmap.createBitmap(matrix.width,matrix.height,Bitmap.Config.ARGB_8888).apply{
                setPixels(pixels,0,matrix.width,0,0,matrix.width,matrix.height)
            }
        }.getOrNull()
    }
    @OptIn(ExperimentalMaterial3Api::class)
    @Composable private fun Screen(){
        val p=payload
        val individual=intent.hasExtra(SERVER_TAG)
        var useLink by remember{mutableStateOf(!individual)}
        val link=useLink&&p?.url?.isNotEmpty()==true
        val content=if(link)p?.url.orEmpty() else p?.config.orEmpty()
        val qr by produceState<Bitmap?>(null,content,showQr){
            value=null
            if(showQr)value=withContext(Dispatchers.Default){makeQr(content)}
        }
        Scaffold(topBar={TopAppBar(title={Text("Share profile")},navigationIcon={TextButton(onClick={finish()}){Text("Back")}})}){pad->
            Column(Modifier.fillMaxSize().padding(pad).safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement=Arrangement.spacedBy(12.dp)){
                if(loading)LinearProgressIndicator(Modifier.fillMaxWidth())
                if(p!=null){
                    Text(p.title,style=MaterialTheme.typography.titleLarge)
                    Text("Only share with someone you trust. Links and configurations can give access to your VPN account and private keys.",color=MaterialTheme.colorScheme.onSurfaceVariant)
                    if(p.url.isNotBlank()){
                        Button(onClick={copy(p.url,"VPN subscription")},modifier=Modifier.fillMaxWidth()){Text("Copy subscription link")}
                        OutlinedButton(onClick={useLink=true;showQr=true},modifier=Modifier.fillMaxWidth()){Text("Subscription QR code")}
                        if(individual)Text("The subscription link includes the entire subscription, not just this server.",style=MaterialTheme.typography.bodySmall)
                    }else Text("No subscription URL is stored for this local configuration.",style=MaterialTheme.typography.bodySmall)
                    if(p.config.isNotBlank()){
                        OutlinedButton(onClick={copy(p.config,"VPN configuration")},modifier=Modifier.fillMaxWidth()){Text("Copy configuration (JSON)")}
                        OutlinedButton(onClick={useLink=false;showQr=true},modifier=Modifier.fillMaxWidth()){Text("Configuration QR code")}
                        OutlinedButton(enabled=!exporting,onClick={export.launch("SecureTunnel-profile.json")},modifier=Modifier.fillMaxWidth()){Text("Save JSON file")}
                    }
                    if(showQr){
                        Text(if(link)"Subscription QR code" else "Configuration QR code",style=MaterialTheme.typography.titleMedium)
                        val bitmap=qr
                        if(bitmap!=null){
                            Box(Modifier.fillMaxWidth(),contentAlignment=Alignment.Center){
                                Image(bitmap.asImageBitmap(),contentDescription="Private VPN QR code",modifier=Modifier.widthIn(max=340.dp).fillMaxWidth().aspectRatio(1f),filterQuality=FilterQuality.None)
                            }
                            Text("Scan with another device. JSON QR requires a compatible importer.",style=MaterialTheme.typography.bodySmall)
                        }else Text("QR is preparing or the configuration is too large for one QR. Use Copy or Save JSON instead.",style=MaterialTheme.typography.bodySmall)
                        TextButton(onClick={showQr=false}){Text("Hide QR")}
                    }
                }
                if(message.isNotBlank())Text(message,color=MaterialTheme.colorScheme.primary)
            }
        }
    }
}
