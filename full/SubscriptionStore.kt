package io.nekohasekai.sfa.secure

import android.content.Context
import android.util.AtomicFile
import androidx.work.*
import io.nekohasekai.libbox.Libbox
import io.nekohasekai.sfa.compose.screen.configuration.ProfileImportHandler
import io.nekohasekai.sfa.database.ProfileManager
import io.nekohasekai.sfa.database.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import io.nekohasekai.sfa.constant.Status
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.concurrent.TimeUnit

data class Subscription(val id:String,val name:String,val url:String,val profileId:Long,val count:Int,val skipped:Int,val updated:Long,val auto:Boolean,val generated:Boolean) {
    fun json()=JSONObject().put("id",id).put("name",name).put("url",url).put("profileId",profileId).put("count",count).put("skipped",skipped).put("updated",updated).put("auto",auto).put("generated",generated)
    companion object { fun from(j:JSONObject)=Subscription(j.getString("id"),j.getString("name"),j.getString("url"),j.getLong("profileId"),j.getInt("count"),j.getInt("skipped"),j.getLong("updated"),j.getBoolean("auto"),j.optBoolean("generated",false)) }
}
class SubscriptionStore(private val context:Context) {
    companion object { private val mutex=Mutex() }
    private val prefs=context.getSharedPreferences("secure_subscriptions_v3",Context.MODE_PRIVATE)
    fun list():List<Subscription> {
        val a=JSONArray(prefs.getString("items","[]"))
        return (0 until a.length()).map{Subscription.from(a.getJSONObject(it))}
    }
    private fun save(items:List<Subscription>) { check(prefs.edit().putString("items",JSONArray(items.map{it.json()}).toString()).commit()) }
    private data class Fetched(val body:String,val title:String)
    private fun cleanName(raw:String):String = raw.replace(Regex("[\\p{Cntrl}]"), " ").trim().take(80)
    private fun headerTitle(c:HttpURLConnection):String {
        val raw=c.getHeaderField("profile-title")?.trim().orEmpty()
        if(raw.startsWith("base64:",true)) return runCatching { cleanName(String(android.util.Base64.decode(raw.substringAfter(':'),android.util.Base64.DEFAULT),Charsets.UTF_8)) }.getOrDefault("")
        return cleanName(raw)
    }
    private fun fetch(raw:String):Fetched {
        var url=URL(raw)
        repeat(5) {
            require(url.protocol=="https" && url.userInfo==null){"Only HTTPS subscriptions without URL userinfo"}
            val c=url.openConnection() as HttpURLConnection
            try {
                c.connectTimeout=15000;c.readTimeout=20000;c.instanceFollowRedirects=false;c.useCaches=false
                c.setRequestProperty("User-Agent","SecureTunnel/"+(context.packageManager.getPackageInfo(context.packageName,0).versionName?:"unknown")+" sing-box")
                val code=c.responseCode
                if(code in 300..399) { url=URL(url,c.getHeaderField("Location") ?: error("Missing redirect")); return@repeat }
                require(code in 200..299){"Subscription server returned HTTP $code"}
                val title=headerTitle(c)
                val body=c.inputStream.bufferedReader(Charsets.UTF_8).use{reader->
                    val b=CharArray(8192);val s=StringBuilder()
                    while(true){val n=reader.read(b);if(n<0)break;s.append(b,0,n);require(s.length<=8_000_000){"Subscription too large"}}
                    s.toString()
                }
                return Fetched(body,title)
            } finally {c.disconnect()}
        }
        error("Too many redirects")
    }
    suspend fun add(name:String,input:String):Subscription=withContext(Dispatchers.IO){mutex.withLock{
        val raw=input.trim(); val url=if(raw.startsWith("https://")) raw.substringBefore("#") else ""
        require(!raw.startsWith("http://")){"HTTP subscriptions are not supported; use HTTPS"}
        val fetched=if(url.isNotEmpty()) fetch(url) else Fetched(raw,"")
        val result=SubscriptionCodec.parseBody(fetched.body)
        Libbox.checkConfig(result.config)
        val fragment=if(url.isNotEmpty()) cleanName(android.net.Uri.decode(raw.substringAfter("#",""))) else ""
        val title=cleanName(name).ifBlank { fetched.title.ifBlank { fragment.ifBlank { if(url.isNotEmpty()) URL(url).host else "Imported servers" } } }
        val profile=when(val p=ProfileImportHandler(context).importJsonConfiguration(result.config,title,andSelect=false)){
            is ProfileImportHandler.ImportResult.Success -> p.profile
            is ProfileImportHandler.ImportResult.Error -> error("Core rejected the imported profile")
        }
        val item=Subscription(UUID.randomUUID().toString(),title,url,profile.id,result.count,result.skipped,System.currentTimeMillis(),url.isNotEmpty(),result.generated)
        save(list()+item); schedule(context);item
    }}
    suspend fun refresh(id:String):Subscription=withContext(Dispatchers.IO){mutex.withLock{
        val items=list(); val old=items.first{it.id==id}; require(old.url.isNotEmpty())
        val result=SubscriptionCodec.parseBody(fetch(old.url).body); Libbox.checkConfig(result.config)
        // A truncated or partly unsupported refresh must not silently remove working servers.
        require(result.skipped == 0 || result.skipped <= old.skipped && result.count >= old.count) { "Partial refresh rejected" }
        val profile=ProfileManager.get(old.profileId) ?: error("Profile deleted; import subscription again")
        val profileFile=File(profile.typed.path)
        val contentChanged=!profileFile.exists()||profileFile.readText()!=result.config
        if(contentChanged){
            val f=AtomicFile(profileFile); val stream=f.startWrite()
            try {stream.write(result.config.toByteArray(Charsets.UTF_8));f.finishWrite(stream)} catch(e:Exception){f.failWrite(stream);throw e}
        }
        val item=old.copy(count=result.count,skipped=result.skipped,updated=System.currentTimeMillis(),generated=result.generated)
        save(items.map{if(it.id==id)item else it});
        if(contentChanged&&Settings.selectedProfile==profile.id&&QuickRouting.serverRunning(context)) {
            QuickRouting.lock.withLock { runCatching { Libbox.newStandaloneCommandClient().serviceReload() } }
        }
        item
    }}
    suspend fun setAuto(id:String,enabled:Boolean)=withContext(Dispatchers.IO){mutex.withLock{save(list().map{if(it.id==id)it.copy(auto=enabled&&it.url.isNotEmpty()) else it});schedule(context)}}
    suspend fun select(id:String):String {
        val p=mutex.withLock{list().first{it.id==id}}
        return selectProfile(p.profileId)
    }
    suspend fun selectProfile(id:Long):String=withContext(Dispatchers.IO){QuickRouting.lock.withLock{
        Settings.dataStore.initialize()
        val p=ProfileManager.get(id)?:error("Profile no longer exists")
        Libbox.checkConfig(File(p.typed.path).readText())
        val old=Settings.selectedProfile
        val state=QuickRouting.serviceStatus(context)
        if(state==Status.Starting.ordinal||state==Status.Stopping.ordinal)return@withLock "Connection is changing. Try again."
        if(state==null&&Settings.startedByUser)return@withLock "Cannot confirm the active VPN. No changes made."
        if(state!=Status.Started.ordinal){
            Settings.selectedProfile=id;Settings.dataStore.flush()
            return@withLock "Profile selected. Tap Connect when ready."
        }
        if(QuickRouting.activeProfile(context)==id&&old==id)return@withLock "This profile is already active."
        withContext(NonCancellable){
            val applied=runCatching{
                Settings.selectedProfile=id;Settings.dataStore.flush()
                Libbox.newStandaloneCommandClient().serviceReload()
                QuickRouting.verifyProfile(context,id)
            }.getOrDefault(false)
            if(applied) "Profile switched. New engine configuration confirmed."
            else {
                val restored=runCatching{
                    Settings.selectedProfile=old;Settings.dataStore.flush()
                    if(old>=0&&QuickRouting.serverRunning(context)){
                        Libbox.newStandaloneCommandClient().serviceReload()
                        QuickRouting.verifyProfile(context,old)
                    }else false
                }.getOrDefault(false)
                if(restored)"Switch failed. Previous active profile restored."
                else "Switch not confirmed. Previous selection restored; check VPN state before using sensitive apps."
            }
        }
    }}
    suspend fun remove(id:String)=withContext(Dispatchers.IO){mutex.withLock{save(list().filterNot{it.id==id});schedule(context)}}
    fun reschedule(){schedule(context)}
    private fun schedule(context:Context){
        val w=WorkManager.getInstance(context)
        if(list().none{it.auto}) {w.cancelUniqueWork("secure-subscriptions-daily");return}
        val mode=EnergyPolicy.mode(context)
        val constraints=Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).setRequiresBatteryNotLow(mode!=EnergyMode.PERFORMANCE).build()
        val request=PeriodicWorkRequestBuilder<SubscriptionRefreshWorker>(24,TimeUnit.HOURS,4,TimeUnit.HOURS).setInitialDelay(24,TimeUnit.HOURS).setConstraints(constraints).setBackoffCriteria(BackoffPolicy.EXPONENTIAL,if(mode==EnergyMode.SAVER)60L else 30L,TimeUnit.MINUTES).build()
        w.enqueueUniquePeriodicWork("secure-subscriptions-daily",ExistingPeriodicWorkPolicy.UPDATE,request)
    }
}
class SubscriptionRefreshWorker(context:Context,params:WorkerParameters):CoroutineWorker(context,params) {
    override suspend fun doWork():Result {
        val s=SubscriptionStore(applicationContext)
        var failed=false
        for(item in s.list().filter{it.auto&&it.url.isNotEmpty()&&System.currentTimeMillis()-it.updated>=20L*60*60*1000}) {
            try{s.refresh(item.id)}catch(e:kotlinx.coroutines.CancellationException){throw e}catch(e:Exception){failed=true}
        }
        return if(failed)Result.retry() else Result.success()
    }
}
