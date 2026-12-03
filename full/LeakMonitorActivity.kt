package io.nekohasekai.sfa.secure

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.widget.*
import androidx.activity.ComponentActivity
import android.app.AlertDialog
import androidx.core.app.NotificationCompat
import androidx.lifecycle.lifecycleScope
import androidx.work.*
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import android.util.AtomicFile

private data class LeakEvent(val ms:Long,val kind:String,val detail:String)

class LeakMonitorActivity:ComponentActivity(){
    private val cm by lazy{getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager}
    private lateinit var report:TextView
    private lateinit var log:TextView
    private lateinit var start:Button
    private lateinit var stop:Button
    private lateinit var real4:EditText
    private lateinit var real6:EditText
    private lateinit var history:Button
    private var session:Job?=null
    private var startedAt=0L
    private val events=mutableListOf<LeakEvent>()
    private val baseline=mutableMapOf<String,String>()
    private val direct=mutableMapOf<String,String>()
    private var samples=0
    private var failures=0
    private var leaks=0
    private var changes=0
    private var switches=0
    private var lastDefault=""
    private var lastPhysical=""
    private val answered=mutableMapOf<String,Int>()
    private var warned=false
    private var directWarned=false
    private var running=false
    private var defaultCallback:ConnectivityManager.NetworkCallback?=null
    private var physicalCallback:ConnectivityManager.NetworkCallback?=null
    private val store by lazy{AtomicFile(File(filesDir,"secure-leak-history.json"))}
    private fun dp(v:Int)=(v*resources.displayMetrics.density).toInt()
    private fun txt(s:String,size:Float=15f)=TextView(this).apply{text=s;textSize=size;setTextColor(SecureAppearance.foreground(this@LeakMonitorActivity));setPadding(0,dp(5),0,dp(5))}
    override fun onCreate(savedInstanceState:Bundle?){
        setTheme(if(SecureAppearance.isDark(this))android.R.style.Theme_Material_NoActionBar else android.R.style.Theme_Material_Light_NoActionBar)
        super.onCreate(savedInstanceState)
        val root=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(18),dp(24),dp(18),dp(24));setBackgroundColor(SecureAppearance.background(this@LeakMonitorActivity))}
        setContentView(ScrollView(this).apply{addView(root)})
        root.addView(txt("Live Leak Monitor",26f))
        root.addView(txt("60-second opt-in test. Ordinary app sockets, not bound to VPN or direct network. IPv4 and IPv6 sampled independently; switch Wi-Fi/mobile using Quick Settings. Close sensitive apps first."))
        root.addView(txt("Optional: enter known direct public IPs from a prior trusted test. Do not disconnect to collect them if exposing your IP is unsafe. Without a direct reference, IP changes are only warnings."))
        real4=EditText(this).apply{hint="Known direct IPv4 (optional)";setSingleLine(true)}
        real6=EditText(this).apply{hint="Known direct IPv6 (optional)";setSingleLine(true)}
        root.addView(real4);root.addView(real6)
        start=Button(this).apply{text="Start 60-second test";setOnClickListener{consent()}}
        stop=Button(this).apply{text="Stop test";isEnabled=false;setOnClickListener{finishTest("Stopped by user")}}
        root.addView(start);root.addView(stop)
        report=txt("No test running",17f);root.addView(report)
        log=txt("Network timeline and samples appear here.",13f);root.addView(log)
        history=Button(this).apply{text="Leak History";setOnClickListener{showHistory()}}
        root.addView(history)
        root.addView(Button(this).apply{text="DNS resolver diagnostic";setOnClickListener{dnsConsent()}})
        root.addView(Button(this).apply{text=if(BackgroundProtection.enabled(this@LeakMonitorActivity))"Background protection reminder: ON" else "Background protection reminder: OFF";setOnClickListener{backgroundToggle(this)}})
        root.addView(Button(this).apply{text="Clear local history";setOnClickListener{
            if(running)return@setOnClickListener
            AlertDialog.Builder(this@LeakMonitorActivity).setTitle("Delete local test history?").setNegativeButton("Cancel",null).setPositiveButton("Delete"){_,_->store.delete();Toast.makeText(this@LeakMonitorActivity,"History cleared",Toast.LENGTH_SHORT).show()}.show()
        }})
        root.addView(Button(this).apply{text="Back";setOnClickListener{finish()}})
    }
    private fun backgroundToggle(button:Button){
        if(BackgroundProtection.enabled(this)){
            BackgroundProtection.set(this,false);button.text="Background protection reminder: OFF";return
        }
        AlertDialog.Builder(this).setTitle("Expect VPN to stay connected?")
            .setMessage("Check local Android network status periodically (at least 15 minutes; Android may delay it). Warn if a usable network is present but no default VPN is visible, including intentional disconnects. No external traffic or IP collection. Not a continuous leak test.")
            .setNegativeButton("Cancel",null).setPositiveButton("Enable"){_,_->
                if(Build.VERSION.SDK_INT>=33&&checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED)
                    requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS),731)
                BackgroundProtection.set(this,true);button.text="Background protection reminder: ON"
            }.show()
    }
    private fun dnsConsent(){
        if(running){Toast.makeText(this,"Stop the current test first",Toast.LENGTH_SHORT).show();return}
        if(!vpnDefault()){Toast.makeText(this,"Connect VPN first",Toast.LENGTH_SHORT).show();return}
        AlertDialog.Builder(this).setTitle("DNS resolver diagnostic")
            .setMessage("A system DNS query to whoami.akamai.net can reveal the recursive resolver address to Akamai. The result can be cached, and a resolver address alone does not establish a leak. No direct bypass is requested.")
            .setNegativeButton("Cancel",null).setPositiveButton("Test"){_,_->
                lifecycleScope.launch{
                    report.text="Checking system DNS…"
                    val result=withContext(Dispatchers.IO){
                        runCatching{
                            val props=cm.getLinkProperties(cm.activeNetwork)
                            val configured=props?.dnsServers?.joinToString{it.hostAddress.orEmpty()}.orEmpty().ifBlank{"Unknown"}
                            val privateDns=if(Build.VERSION.SDK_INT>=28)props?.isPrivateDnsActive?.toString()?:"Unknown" else "Unknown"
                            val resolved=InetAddress.getAllByName("whoami.akamai.net").joinToString{it.hostAddress.orEmpty()}
                            "Configured DNS: "+configured+"\nPrivate DNS active: "+privateDns+"\nReported recursive resolver: "+resolved+"\nDiagnostic only: compare with your expected resolver. Cache and custom routing may affect this result."
                        }.getOrElse{"DNS test inconclusive; no valid response."}
                    }
                    report.text=if(vpnDefault())result else "VPN state changed during DNS test; result inconclusive."
                }
            }.show()
    }
    private fun normalize(s:String,family:String):String? {
        val value=s.trim()
        if(value.isEmpty()||value.length>64)return null
        if(family=="IPv4"){
            val p=value.split(".")
            if(p.size!=4||p.any{it.isEmpty()||it.length>3||!it.all{ch->ch in '0'..'9'}||(it.toIntOrNull()?:256)>255})return null
            return p.joinToString("."){it.toInt().toString()}
        }
        if(!value.contains(":")||!value.all{it in "0123456789abcdefABCDEF:"})return null
        return runCatching{InetAddress.getByName(value).takeIf{it.address.size==16}?.hostAddress}.getOrNull()
    }
    private fun vpnDefault():Boolean=runCatching{
        if(Build.VERSION.SDK_INT<23)false else cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN)==true
    }.getOrDefault(false)
    private fun consent(){
        if(running)return
        val ip4=real4.text.toString();val ip6=real6.text.toString()
        val n4=normalize(ip4,"IPv4");val n6=normalize(ip6,"IPv6")
        if((ip4.isNotBlank()&&n4==null)||(ip6.isNotBlank()&&n6==null)){Toast.makeText(this,"Invalid direct IP reference",Toast.LENGTH_LONG).show();return}
        if(!vpnDefault()){Toast.makeText(this,"Connect VPN first; default VPN network not detected",Toast.LENGTH_LONG).show();return}
        AlertDialog.Builder(this).setTitle("Test may expose your real IP")
            .setMessage("For up to 60 seconds, requests go to api.ipify.org (IPv4) and api6.ipify.org (IPv6). The endpoints see the IP of each successful request, including your real IP if a leak occurs. Samples and network events are kept locally (last 10 tests). A change is not proof of a leak. No DNS or packet-capture guarantee. The test may continue when you open system network settings until the timer ends or the app is destroyed.")
            .setNegativeButton("Cancel",null).setPositiveButton("Start"){_,_->
                direct.clear();if(n4!=null)direct["IPv4"]=n4;if(n6!=null)direct["IPv6"]=n6
                begin()
            }.show()
    }
    private fun now()=SystemClock.elapsedRealtime()-startedAt
    private fun add(kind:String,detail:String,ms:Long=now()){
        if(events.size<1200)events.add(LeakEvent(ms,kind,detail))
        render()
    }
    private fun description(c:NetworkCapabilities?):String{
        if(c==null)return "none"
        return listOfNotNull("VPN".takeIf{c.hasTransport(NetworkCapabilities.TRANSPORT_VPN)},"Wi-Fi".takeIf{c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)},"Mobile".takeIf{c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)},"Ethernet".takeIf{c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)}).joinToString("+").ifBlank{"other"}
    }
    @Suppress("DEPRECATION")
    private fun networkEvent(){
        if(!running)return
        val d=runCatching{if(Build.VERSION.SDK_INT>=23)description(cm.getNetworkCapabilities(cm.activeNetwork))else "unknown"}.getOrDefault("unknown")
        val physical=runCatching{cm.allNetworks.mapNotNull{cm.getNetworkCapabilities(it)}.filter{!it.hasTransport(NetworkCapabilities.TRANSPORT_VPN)&&it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)}.map{description(it)}.distinct().sorted().joinToString(",").ifBlank{"none"}}.getOrDefault("unknown")
        if(d!=lastDefault||physical!=lastPhysical){
            if(lastDefault.isNotBlank())switches++
            lastDefault=d;lastPhysical=physical
            add("NETWORK","default=$d; physical=$physical")
        }
    }
    private fun register(){
        fun callback()=object:ConnectivityManager.NetworkCallback(){
            override fun onAvailable(n:Network){runOnUiThread{networkEvent()}}
            override fun onLost(n:Network){runOnUiThread{networkEvent()}}
            override fun onCapabilitiesChanged(n:Network,c:NetworkCapabilities){runOnUiThread{networkEvent()}}
        }
        if(Build.VERSION.SDK_INT>=24){val cb=callback();if(runCatching{cm.registerDefaultNetworkCallback(cb)}.isSuccess)defaultCallback=cb}
        val cb=callback()
        if(runCatching{cm.registerNetworkCallback(NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build(),cb)}.isSuccess)physicalCallback=cb
        networkEvent()
    }
    private fun unregister(){
        defaultCallback?.let{runCatching{cm.unregisterNetworkCallback(it)}};defaultCallback=null
        physicalCallback?.let{runCatching{cm.unregisterNetworkCallback(it)}};physicalCallback=null
    }
    private fun begin(){
        events.clear();baseline.clear();answered.clear();samples=0;failures=0;leaks=0;changes=0;switches=0;warned=false;directWarned=false
        lastDefault="";lastPhysical="";startedAt=SystemClock.elapsedRealtime();running=true
        start.isEnabled=false;stop.isEnabled=true;history.isEnabled=false;real4.isEnabled=false;real6.isEnabled=false
        add("START","60 s test; direct reference families: "+direct.keys.joinToString().ifBlank{"none"})
        register()
        session=lifecycleScope.launch{
            try{
                coroutineScope{
                    val workers=listOf("IPv4" to "https://api.ipify.org","IPv6" to "https://api6.ipify.org").map{(family,url)->launch{
                        while(isActive&&now()<60000L){
                            val t=now()
                            val answer=withContext(Dispatchers.IO){probe(url,family)}
                            if(!running||!isActive)break
                            samples++
                            if(answer==null){
                                failures++;add(family,"No response; started +"+t+"ms")
                            }else{
                                answered[family]=(answered[family]?:0)+1
                                val b=baseline[family]
                                val isDirect=direct[family]==answer
                                if(isDirect){leaks++;add("DIRECT MATCH",family+" "+answer+"; start +"+t+"ms");alert("Direct IP match detected",true)}
                                else if(b==null){
                                    if(vpnDefault()){baseline[family]=answer;add(family,"Initial exit sample "+answer+"; start +"+t+"ms")}
                                    else {changes++;add("SUSPECT",family+" "+answer+" while default VPN absent; start +"+t+"ms");alert("Unexpected IP sample")}
                                }else if(b!=answer){changes++;add("CHANGED",family+" "+answer+"; start +"+t+"ms");alert("Exit IP changed — investigate")}
                                else if(!vpnDefault()){changes++;add("SUSPECT",family+" "+answer+" while default VPN absent; start +"+t+"ms");alert("VPN transport absent")}
                                else add(family,"Exit "+answer+"; start +"+t+"ms")
                            }
                            delay((500L-(now()-t)).coerceAtLeast(50L))
                        }
                    }}
                    delay(60000L)
                    workers.forEach{it.cancel()}
                }
            }finally{if(running)finishTest("Test finished")}
        }
    }
    private fun probe(url:String,family:String):String?=runCatching{
        // Intentionally use ordinary application traffic, never bind to a Network.
        val c=URL(url).openConnection() as HttpURLConnection
        try{
            c.connectTimeout=1800;c.readTimeout=1800;c.instanceFollowRedirects=false;c.useCaches=false
            c.setRequestProperty("Connection","close")
            if(c.responseCode!=200)null else c.inputStream.bufferedReader().use{r->
                val b=CharArray(128);val n=r.read(b);if(n<=0)null else normalize(String(b,0,n),family)
            }
        }finally{c.disconnect()}
    }.getOrNull()
    private fun alert(message:String,confirmed:Boolean=false){
        if(confirmed){if(directWarned)return;directWarned=true}
        else {if(warned||directWarned)return;warned=true}
        Toast.makeText(this,message,Toast.LENGTH_LONG).show()
        if(Build.VERSION.SDK_INT>=33&&checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED)return
        runCatching{
            val manager=getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if(Build.VERSION.SDK_INT>=26)manager.createNotificationChannel(NotificationChannel("secure_leak","Leak Monitor",NotificationManager.IMPORTANCE_HIGH))
            manager.notify(719,NotificationCompat.Builder(this,"secure_leak").setSmallIcon(io.nekohasekai.sfa.R.drawable.ic_menu).setContentTitle("SecureTunnel leak test").setContentText(message).setAutoCancel(true).build())
        }
    }
    private fun render(){
        report.text="Requests: "+samples+" | No response: "+failures+"\nDirect IP matches: "+leaks+" | Unexpected samples: "+changes+"\nNetwork changes: "+switches+"\n"+(if(running)"Testing…" else "Test stopped")+"\nIPv4 responses: "+(answered["IPv4"]?:0)+" | IPv6 responses: "+(answered["IPv6"]?:0)+"\n"+(if(leaks>0)"Known direct IP matched" else if(changes>0)"Unexpected samples: investigate" else if(listOf("IPv4","IPv6").any{(answered[it]?:0)==0||it !in direct})"Inconclusive: missing responses or direct IP references" else "No direct matches in sampled traffic; not proof of no leaks")
        report.setTextColor(if(leaks>0)Color.rgb(255,120,120)else if(changes>0)Color.rgb(177,115,0)else SecureAppearance.foreground(this))
        log.text=events.takeLast(22).joinToString("\n"){e->"+"+e.ms+"ms  "+e.kind+"  "+e.detail}
    }
    private fun finishTest(reason:String){
        if(!running)return
        running=false;session?.cancel();session=null;unregister()
        add("END",reason)
        start.isEnabled=true;stop.isEnabled=false;history.isEnabled=true;real4.isEnabled=true;real6.isEnabled=true
        runCatching{
            val old=runCatching{JSONArray(String(store.readFully(),Charsets.UTF_8))}.getOrDefault(JSONArray())
            val timeline=JSONArray()
            events.forEach{e->timeline.put(JSONObject().put("ms",e.ms).put("kind",e.kind).put("detail",e.detail))}
            val data=JSONObject().put("ipv4Responses",answered["IPv4"]?:0).put("ipv6Responses",answered["IPv6"]?:0).put("at",System.currentTimeMillis()).put("samples",samples).put("failures",failures).put("directMatches",leaks).put("unexpected",changes).put("networkChanges",switches).put("timeline",timeline)
            val next=JSONArray().put(data)
            for(i in 0 until minOf(old.length(),9))next.put(old.getJSONObject(i))
            val output=store.startWrite()
            try{output.write(next.toString().toByteArray(Charsets.UTF_8));store.finishWrite(output)}catch(e:Exception){store.failWrite(output);throw e}
        }.onFailure{Toast.makeText(this,"History could not be saved",Toast.LENGTH_SHORT).show()}
    }
    private fun showHistory(){
        val data=runCatching{JSONArray(String(store.readFully(),Charsets.UTF_8))}.getOrDefault(JSONArray())
        if(data.length()==0){Toast.makeText(this,"No saved tests",Toast.LENGTH_SHORT).show();return}
        val labels=(0 until data.length()).map{i->val o=data.getJSONObject(i);java.text.DateFormat.getDateTimeInstance().format(java.util.Date(o.getLong("at")))+" · matches "+o.optInt("directMatches")+" · changes "+o.optInt("unexpected")}.toTypedArray()
        AlertDialog.Builder(this).setTitle("Local leak history").setItems(labels){_,i->
            val o=data.getJSONObject(i);val a=o.getJSONArray("timeline")
            val view=ScrollView(this);view.addView(txt((0 until a.length()).joinToString("\n"){j->val e=a.getJSONObject(j);"+"+e.optLong("ms")+"ms "+e.optString("kind")+" "+e.optString("detail")},12f).apply{setTextColor(Color.DKGRAY)})
            AlertDialog.Builder(this).setTitle(labels[i]).setView(view).setPositiveButton("Close",null).show()
        }.setNegativeButton("Close",null).show()
    }
    override fun onDestroy(){finishTest("Activity closed");super.onDestroy()}
}


object BackgroundProtection {
    private const val KEY="secure-background-protection"
    fun enabled(c:Context)=c.getSharedPreferences(KEY,Context.MODE_PRIVATE).getBoolean("enabled",false)
    fun set(c:Context,on:Boolean){
        c.getSharedPreferences(KEY,Context.MODE_PRIVATE).edit().putBoolean("enabled",on).apply()
        val w=WorkManager.getInstance(c)
        if(on)w.enqueueUniquePeriodicWork(KEY,ExistingPeriodicWorkPolicy.UPDATE,
            PeriodicWorkRequestBuilder<ProtectionReminderWorker>(15,TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build()).build())
        else w.cancelUniqueWork(KEY)
    }
}
class ProtectionReminderWorker(c:Context,p:WorkerParameters):CoroutineWorker(c,p){
    override suspend fun doWork():Result {
        val c=applicationContext
        if(!BackgroundProtection.enabled(c))return Result.success()
        val cm=c.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val cap=cm.getNetworkCapabilities(cm.activeNetwork)
        if(cap!=null&&cap.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)&&!cap.hasTransport(NetworkCapabilities.TRANSPORT_VPN)){
            if(Build.VERSION.SDK_INT<33||c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)==PackageManager.PERMISSION_GRANTED){
                val manager=c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                if(Build.VERSION.SDK_INT>=26)manager.createNotificationChannel(NotificationChannel("secure_protection_reminder","VPN protection reminders",NotificationManager.IMPORTANCE_HIGH))
                manager.notify(720,NotificationCompat.Builder(c,"secure_protection_reminder").setSmallIcon(io.nekohasekai.sfa.R.drawable.ic_menu)
                    .setContentTitle("VPN transport not detected").setContentText("Check SecureTunnel. This is a local status check, not a leak result.").setAutoCancel(true).build())
            }
        }
        return Result.success()
    }
}
