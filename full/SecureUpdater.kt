package io.nekohasekai.sfa.secure

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import java.security.MessageDigest
import java.util.Locale

class UpdateFileProvider : FileProvider()

private const val REPO = "asgharssibil/SecureTunnel"
private const val PIN = "45ee6c085a23f1f95c124074988bc31e13bc9026c5412c119e423a49b6830254"
private const val PREFS = "secure_release_updates"
private const val LIMIT = 200L * 1024L * 1024L
private val HEX = Regex("[0-9a-f]{64}")
private val VERSION = Regex("[0-9]+\\.[0-9]+\\.[0-9]+")

private data class ReleaseUpdate(val name:String,val code:Long,val asset:String,val hash:String,val size:Long) {
    fun json()=JSONObject().put("versionName",name).put("versionCode",code).put("asset",asset).put("sha256",hash).put("size",size).put("signerSha256",PIN).put("packageName","com.securetunnel.vpn")
    fun url()="https://github.com/$REPO/releases/download/v$name/$asset"
    companion object {
        fun parse(j:JSONObject):ReleaseUpdate {
            val name=j.getString("versionName")
            val code=j.getLong("versionCode")
            val asset=j.getString("asset")
            val hash=j.getString("sha256").lowercase(Locale.ROOT)
            val size=j.getLong("size")
            require(VERSION.matches(name) && code>0 && asset=="SecureTunnel-v$name-arm64.apk" && HEX.matches(hash) && size in 1..LIMIT)
            require(j.getString("packageName")=="com.securetunnel.vpn" && j.getString("signerSha256").lowercase(Locale.ROOT)==PIN)
            return ReleaseUpdate(name,code,asset,hash,size)
        }
    }
}

@Suppress("DEPRECATION")
private class SecureUpdater(private val activity:Activity) {
    private val pm=activity.packageManager
    private val flags=if(Build.VERSION.SDK_INT>=28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
    private val installed:PackageInfo get()=pm.getPackageInfo(activity.packageName,flags)
    private fun code(p:PackageInfo)=if(Build.VERSION.SDK_INT>=28)p.longVersionCode else p.versionCode.toLong()
    private fun hex(bytes:ByteArray)=bytes.joinToString(""){ "%02x".format(it.toInt() and 255) }
    private fun signers(p:PackageInfo):Set<String> {
        val sig=if(Build.VERSION.SDK_INT>=28)p.signingInfo?.apkContentsSigners else p.signatures
        return sig.orEmpty().map{hex(MessageDigest.getInstance("SHA-256").digest(it.toByteArray()))}.toSet()
    }
    fun eligible()=signers(installed)==setOf(PIN)
    private val prefs=activity.getSharedPreferences(PREFS,0)
    private fun validNewer(u:ReleaseUpdate)=u.code>code(installed)&&eligible()
    fun remembered():ReleaseUpdate?=runCatching {
        val u=ReleaseUpdate.parse(JSONObject(prefs.getString("required","") ?: ""))
        u.takeIf{validNewer(it)}
    }.getOrNull()
    private fun <T> request(raw:String,accept:String,block:(HttpsURLConnection)->T):T {
        var url=URL(raw)
        repeat(5) {
            require(url.protocol=="https" && url.userInfo==null && url.host in setOf("api.github.com","github.com","release-assets.githubusercontent.com","objects.githubusercontent.com"))
            val c=url.openConnection() as HttpsURLConnection
            try {
                c.connectTimeout=10000;c.readTimeout=20000;c.instanceFollowRedirects=false;c.useCaches=false
                c.setRequestProperty("User-Agent","SecureTunnel-Updater")
                c.setRequestProperty("Accept",accept)
                val response=c.responseCode
                if(response in listOf(301,302,303,307,308)) {
                    url=URL(url,requireNotNull(c.getHeaderField("Location")))
                } else {
                    require(response in 200..299){"HTTP $response"}
                    return block(c)
                }
            } finally {c.disconnect()}
        }
        error("Too many redirects")
    }
    private fun json(raw:String):JSONObject=request(raw,"application/json") { c ->
        c.inputStream.bufferedReader(Charsets.UTF_8).use { r ->
            val b=CharArray(4096);val out=StringBuilder()
            while(true){val n=r.read(b);if(n<0)break;out.append(b,0,n);require(out.length<=512000)}
            JSONObject(out.toString())
        }
    }
    fun latest():ReleaseUpdate? {
        if(!eligible())return null
        val release=json("https://api.github.com/repos/$REPO/releases/latest")
        require(!release.optBoolean("draft")&&!release.optBoolean("prerelease"))
        val tag=release.getString("tag_name")
        val version=tag.removePrefix("v")
        require(tag=="v$version" && VERSION.matches(version))
        val assets=release.getJSONArray("assets")
        val manifestUrl="https://github.com/$REPO/releases/download/$tag/update.json"
        require((0 until assets.length()).any{assets.getJSONObject(it).optString("browser_download_url")==manifestUrl}){"Release manifest missing"}
        val u=ReleaseUpdate.parse(json(manifestUrl))
        require(u.name==version && (0 until assets.length()).any{
            val a=assets.getJSONObject(it)
            a.optString("browser_download_url")==u.url()&&a.optLong("size")==u.size&&
                a.optString("digest").let{it.isBlank()||it.equals("sha256:"+u.hash,true)}
        })
        if(!validNewer(u)) {prefs.edit().remove("required").apply();return null}
        prefs.edit().putString("required",u.json().toString()).apply()
        return u
    }
    private fun dir()=File(activity.cacheDir,"secure-updates").apply{mkdirs()}
    private fun file(u:ReleaseUpdate)=File(dir(),u.asset)
    private fun verify(u:ReleaseUpdate,f:File):Boolean=runCatching {
        require(f.isFile && f.length()==u.size && validNewer(u))
        val digest=MessageDigest.getInstance("SHA-256")
        f.inputStream().use{stream->val b=ByteArray(65536);while(true){val n=stream.read(b);if(n<0)break;digest.update(b,0,n)}}
        require(hex(digest.digest())==u.hash)
        val info=pm.getPackageArchiveInfo(f.absolutePath,flags)?:error("Invalid APK")
        require(info.packageName==activity.packageName && code(info)==u.code && info.versionName==u.name)
        require(signers(info)==setOf(PIN))
        true
    }.getOrDefault(false)
    fun cached(u:ReleaseUpdate):File?=file(u).takeIf{verify(u,it)}
    fun download(u:ReleaseUpdate,progress:(Float)->Unit):File {
        cached(u)?.let{return it}
        require(validNewer(u))
        val output=file(u)
        val temp=File(dir(),u.asset+".part.apk")
        temp.delete()
        try {
            request(u.url(),"application/octet-stream") { c ->
                c.inputStream.use{input->temp.outputStream().use{out->
                    val b=ByteArray(65536);var total=0L
                    while(true){val n=input.read(b);if(n<0)break;total+=n;require(total<=u.size);out.write(b,0,n);progress(total.toFloat()/u.size)}
                    require(total==u.size)
                }}
            }
            require(verify(u,temp)){"APK verification failed"}
            output.delete()
            check(temp.renameTo(output))
            dir().listFiles()?.filter{it!=output}?.forEach{it.delete()}
            return output
        }finally{temp.delete()}
    }
    fun permissionGranted()=Build.VERSION.SDK_INT<26 || pm.canRequestPackageInstalls()
    fun requestPermission() {
        if(Build.VERSION.SDK_INT>=26)activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:"+activity.packageName)))
    }
    fun install(f:File) {
        val uri=FileProvider.getUriForFile(activity,activity.packageName+".updates",f)
        activity.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri,"application/vnd.android.package-archive").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    }
}

@Composable
fun SecureUpdateGate(activity:Activity,content:@Composable ()->Unit) {
    val updater=remember(activity){SecureUpdater(activity)}
    val scope=rememberCoroutineScope()
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    var required by remember{mutableStateOf(updater.remembered())}
    var checking by remember{mutableStateOf(false)}
    var firstCheck by remember{mutableStateOf(true)}
    var downloading by remember{mutableStateOf(false)}
    var ready by remember{mutableStateOf<File?>(null)}
    var progress by remember{mutableFloatStateOf(0f)}
    var note by remember{mutableStateOf("")}
    var resumeInstall by remember{mutableStateOf(false)}
    fun installer(file:File) {
        runCatching {
            if(updater.permissionGranted()) {resumeInstall=false;updater.install(file)}
            else {resumeInstall=true;updater.requestPermission()}
        }.onFailure {note="Unable to open Android installer. Tap Install update to retry."}
    }
    fun download(u:ReleaseUpdate,launchInstaller:Boolean) {
        if(downloading)return
        downloading=true;progress=0f;note=""
        scope.launch {
            try {
                val f=withContext(Dispatchers.IO){
                    var last = -1
                    updater.download(u){p-> val percent=(p*100).toInt(); if(percent!=last){last=percent;scope.launch{progress=p}} }
                }
                ready=f
                if(launchInstaller)installer(f)
            }catch(e:CancellationException){throw e}
            catch(e:Exception){note="Download or verification failed. Check your connection and retry."}
            finally{downloading=false}
        }
    }
    fun check() {
        if(checking||downloading)return
        checking=true
        scope.launch {
            try {
                val u=withContext(Dispatchers.IO){updater.latest()}
                if(u!=null){
                    if(required!=u){ready=null;required=u}
                    if(ready==null){
                        val f=withContext(Dispatchers.IO){updater.cached(u)}
                        if(f!=null)ready=f else download(u,true)
                    }
                } else {required=null;ready=null}
            }catch(e:CancellationException){throw e}
            catch(e:Exception){if(required!=null&&ready==null)note="Update is required. Connect to the internet and retry."}
            finally{checking=false;firstCheck=false}
        }
    }
    LaunchedEffect(Unit){check()}
    DisposableEffect(lifecycle){
        val observer=LifecycleEventObserver{_,event->
            if(event==Lifecycle.Event.ON_RESUME){
                val f=ready
                if(resumeInstall&&f!=null&&updater.permissionGranted())installer(f)
                else if(!firstCheck&&required==null)check()
            }
        }
        lifecycle.addObserver(observer)
        onDispose{lifecycle.removeObserver(observer)}
    }
    val u=required
    if(u==null&&!firstCheck){content();return}
    BackHandler { activity.finish() }
    Surface(Modifier.fillMaxSize(),color=MaterialTheme.colorScheme.background){
        Column(Modifier.fillMaxSize().padding(28.dp),verticalArrangement=Arrangement.Center,horizontalAlignment=Alignment.CenterHorizontally){
            Text("SECURETUNNEL",style=MaterialTheme.typography.labelLarge,color=MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(20.dp))
            Text(if(u==null)"Checking for updates" else "Update required",style=MaterialTheme.typography.headlineMedium,fontWeight=FontWeight.Bold)
            Spacer(Modifier.height(12.dp))
            if(u==null){CircularProgressIndicator();Text("Checking the official release channel…",Modifier.padding(top=16.dp))}
            else {
                Text("Version ${u.name} is available. Install it to continue.")
                Spacer(Modifier.height(18.dp))
                if(downloading){
                    LinearProgressIndicator(progress={progress.coerceIn(0f,1f)},modifier=Modifier.fillMaxWidth())
                    Text("Downloading ${(progress*100).toInt()}%",Modifier.padding(top=8.dp))
                }else if(ready!=null){
                    Button(onClick={val f=ready; if(f!=null)installer(f)},modifier=Modifier.fillMaxWidth()){Text("Install update")}
                    Text("Android will ask you to confirm installation.",style=MaterialTheme.typography.bodySmall)
                }else{
                    Button(onClick={download(u,true)},modifier=Modifier.fillMaxWidth()){Text("Download update")}
                }
                if(note.isNotBlank())Text(note,Modifier.padding(top=12.dp),color=MaterialTheme.colorScheme.error)
                TextButton(onClick={activity.finish()}){Text("Close app")}
            }
        }
    }
}
