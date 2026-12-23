package io.nekohasekai.sfa.secure

import android.app.KeyguardManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.ApplicationInfo
import android.os.UserManager
import android.net.ConnectivityManager
import android.net.InetAddresses
import android.os.PowerManager
import android.os.Build
import android.os.Process
import android.os.SystemClock
import io.nekohasekai.libbox.Libbox
import io.nekohasekai.libbox.SecurePrivacyClassifier
import org.json.JSONObject
import org.json.JSONArray
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import android.os.Looper
import java.util.concurrent.atomic.AtomicLong

data class PrivacyRule(val pkg:String,val foreground:Boolean=true,val screenOff:Boolean=true,val location:Boolean=true)

object PrivacyGuard {
    private const val UNKNOWN=-1
    private const val BLOCKED=-2
    private const val OTHER=-3
    private const val LEASE_MS=550L
    private fun prefs(c:Context)=c.getSharedPreferences("app_privacy_guard_v1",Context.MODE_PRIVATE)
    fun rules(c:Context):List<PrivacyRule> {
        val p=prefs(c)
        return p.getStringSet("selected",emptySet()).orEmpty().toSet().sorted().map{
            PrivacyRule(it,p.getBoolean("fg:"+it,true),p.getBoolean("screen:"+it,true),p.getBoolean("location:"+it,true))
        }
    }
    fun enabled(c:Context)=rules(c).isNotEmpty()
    @Synchronized fun save(c:Context,rules:List<PrivacyRule>):Boolean{
        val e=prefs(c).edit().clear().putStringSet("selected",rules.map{it.pkg}.toSet())
        for(r in rules){e.putBoolean("fg:"+r.pkg,r.foreground);e.putBoolean("screen:"+r.pkg,r.screenOff);e.putBoolean("location:"+r.pkg,r.location)}
        return e.commit()
    }
    // Never interpret an unexpected PackageManager failure or a hidden installed
    // app as an uninstall. Only reconcile after user unlock, with full visibility.
    @Suppress("DEPRECATION")
    private fun confirmedUninstalled(c:Context,pkg:String):Boolean {
        if(c.getSystemService(UserManager::class.java)?.isUserUnlocked!=true)return false
        if(Build.VERSION.SDK_INT>=30&&c.checkSelfPermission("android.permission.QUERY_ALL_PACKAGES")!=PackageManager.PERMISSION_GRANTED)return false
        val pm=c.packageManager
        try{
            pm.getApplicationInfo(pkg,0)
            return false
        }catch(_:PackageManager.NameNotFoundException){
            // MATCH_UNINSTALLED_PACKAGES can return retained records; an
            // installed but hidden/temporarily unavailable app must stay guarded.
            return try{
                val record=pm.getApplicationInfo(pkg,PackageManager.MATCH_UNINSTALLED_PACKAGES)
                record.flags and ApplicationInfo.FLAG_INSTALLED==0
            }catch(_:PackageManager.NameNotFoundException){true}
        }
    }
    // Called at the engine transition boundary, before deciding whether the
    // new session needs a packet gate. Other selected packages remain unchanged.
    @Synchronized fun reconcileUninstalled(c:Context):Int {
        val existing=rules(c)
        val removed=existing.filter{confirmedUninstalled(c,it.pkg)}
        if(removed.isEmpty())return 0
        val removedNames=removed.map{it.pkg}.toSet()
        check(save(c,existing.filterNot{it.pkg in removedNames})){"Privacy Guard: could not save reconciled app list"}
        return removed.size
    }
    private fun uid(c:Context,pkg:String):Int?=runCatching{
        @Suppress("DEPRECATION")
        c.packageManager.getApplicationInfo(pkg,0).uid
    }.getOrNull()
    fun selectable(c:Context,pkg:String,uid:Int):Boolean=pkg!=c.packageName&&uid!=Process.myUid()&&uid%100000>=10000
    fun guardedPackages(c:Context):Set<String> = guardedPackages(c,rules(c))
    fun guardedPackages(c:Context,selected:List<PrivacyRule>):Set<String>{
        val result=mutableSetOf<String>()
        for(r in selected){
            result.add(r.pkg)
            uid(c,r.pkg)?.let{u->result.addAll(c.packageManager.getPackagesForUid(u).orEmpty())}
        }
        return result-c.packageName
    }
    fun encodeRules(selected:List<PrivacyRule>):String=JSONArray().apply{
        for(r in selected)put(JSONObject().put("pkg",r.pkg).put("foreground",r.foreground).put("screenOff",r.screenOff).put("location",r.location))
    }.toString()
    fun decodeInstalledRules(c:Context,raw:String):List<PrivacyRule>{
        require(raw.length<=256000){"Too many selected apps"}
        val arr=JSONArray(raw)
        require(arr.length()<=1000){"Too many selected apps"}
        val result=(0 until arr.length()).map{i->
            val o=arr.getJSONObject(i)
            val pkg=o.getString("pkg")
            val u=uid(c,pkg)?:error("Selected app unavailable; refresh the list")
            require(selectable(c,pkg,u)){"Selected UID cannot be isolated"}
            PrivacyRule(pkg,o.getBoolean("foreground"),o.getBoolean("screenOff"),o.getBoolean("location"))
        }
        require(result.map{it.pkg}.toSet().size==result.size){"Duplicate app selection"}
        return result.sortedBy{it.pkg}
    }
    fun isGuarded(c:Context,pkg:String)=pkg in guardedPackages(c)
    fun effectivePackages(c:Context,apps:Set<String>,include:Boolean):Set<String>{
        val protected=guardedPackages(c)
        return if(include)apps+protected else apps-protected
    }

    private data class Focus(
        val pkg: String?, val until: Long, val connected: Boolean,
        val checking: CountDownLatch? = null
    )
    @Volatile private var focus=Focus(null,0,false)
    private data class Session(
        val context:Context,
        val byUid:Map<Int,List<PrivacyRule>>,
        val selected:Set<String>,
        val generation:Long,
    ){
        @Volatile var ready=false
        @Volatile var engine="Starting"
        @Volatile var ipv6=false
        val power=context.getSystemService(PowerManager::class.java)
        val keyguard=context.getSystemService(KeyguardManager::class.java)
        val connectivity=context.getSystemService(ConnectivityManager::class.java)
        val foregroundApps = byUid.values.flatten().filter { it.foreground }.map { it.pkg }.toSet()
        val missingOwner = AtomicLong()
        val deniedSystemDns = AtomicLong()
        val deniedSystemOther = AtomicLong()
    }
    @Volatile private var session:Session?=null
    private data class Diagnostic(
        val lastFocus:AtomicLong=AtomicLong(),
        val lastPermit:AtomicLong=AtomicLong(),
        val permits:AtomicLong=AtomicLong(),
        val lastDenied:AtomicLong=AtomicLong(),
        val checkTimeouts:AtomicLong=AtomicLong(),
        val exitWall:AtomicLong=AtomicLong(),
        val exitElapsed:AtomicLong=AtomicLong(),
        val firstDropWall:AtomicLong=AtomicLong(),
        val delay:AtomicLong=AtomicLong(-1),
        val drops:AtomicLong=AtomicLong(),
    )
    private val diagnostics=ConcurrentHashMap<Int,Diagnostic>()
    private fun diag(uid:Int)=diagnostics.computeIfAbsent(uid){Diagnostic()}
    private fun observeExit(pkg:String?){
        val s=session?:return
        if(pkg==null)return
        val now=SystemClock.elapsedRealtime()
        for((u,rs) in s.byUid)if(rs.any{it.pkg==pkg&&it.foreground}){
            val d=diag(u)
            d.exitWall.set(System.currentTimeMillis())
            d.exitElapsed.set(now);d.firstDropWall.set(0);d.delay.set(-1)
        }
    }
    // A window event invalidates the old lease before reading a new focus.
    // No activity text, UI tree content, usage history or location is recorded.
    // Only the main-thread accessibility callbacks publish focus. Mark the
    // old observation unusable before querying Android. Network workers can
    // wait briefly for a fresh result, never grant based on the old one.
    fun beginWindowCheck() {
        val old = focus
        focus = Focus(old.pkg, 0, true, if (old.pkg != null && old.until > SystemClock.elapsedRealtime()) CountDownLatch(1) else null)
        old.checking?.countDown()
    }
    fun invalidateFocus(connected:Boolean){
        val old=focus
        focus=Focus(old.pkg,0,connected)
        bound.value = connected
        if(!connected){observeExit(old.pkg);focus=Focus(null,0,false)}
        old.checking?.countDown()
    }
    fun focusedWindow(pkg:String?,connected:Boolean){
        val old=focus
        if(old.pkg!=pkg)observeExit(old.pkg)
        focus=Focus(pkg,if(pkg!=null&&connected)SystemClock.elapsedRealtime()+LEASE_MS else 0,connected)
        old.checking?.countDown()
        if (connected && pkg != null && (old.pkg != pkg || old.until == 0L && old.checking == null)) {
            session?.byUid?.forEach { (u, rules) ->
                if (rules.any { it.foreground && it.pkg == pkg }) diag(u).lastFocus.set(System.currentTimeMillis())
            }
        }
    }
    private val bound = kotlinx.coroutines.flow.MutableStateFlow(false)
    val detectorState: kotlinx.coroutines.flow.StateFlow<Boolean> get() = bound
    @Volatile internal var refreshSession: (() -> Unit)? = null
    fun detectorConnected()=focus.connected
    fun needsDetector(c:Context)=rules(c).any{it.foreground}
    fun detectorActive() = session?.let { it.ready && it.foregroundApps.isNotEmpty() } == true
    fun needsRenewal() = focus.pkg?.let { session?.foregroundApps?.contains(it) } == true
    private fun screenOkay(s:Session)=runCatching{s.power.isInteractive&&!s.keyguard.isKeyguardLocked}.getOrDefault(false)
    private fun uidAllowed(s:Session,u:Int):Boolean{
        if(session!==s||!s.ready)return false
        val rs=s.byUid[u]?:return false
        if(rs.any{it.screenOff||it.foreground}&&!screenOkay(s))return false
        val fg=rs.filter{it.foreground}
        if(fg.isEmpty())return true
        val before = focus
        val check = before.checking
        if (check != null) {
            if (fg.none { it.pkg == before.pkg } || Looper.myLooper() == Looper.getMainLooper()) return false
            val finished = try { check.await(40, TimeUnit.MILLISECONDS) }
                catch (_: InterruptedException) { Thread.currentThread().interrupt(); false }
            if (!finished) {
                diag(u).checkTimeouts.incrementAndGet()
                return false
            }
            if (!screenOkay(s)) return false
        }
        val f = focus
        return session === s && s.ready && f.checking == null && f.connected &&
            f.until > SystemClock.elapsedRealtime() && fg.any { it.pkg == f.pkg }
    }
    private fun drop(uid:Int){
        val d=diag(uid);d.drops.incrementAndGet()
        d.lastDenied.set(System.currentTimeMillis())
        val exit=d.exitElapsed.get()
        if(exit>0&&d.firstDropWall.compareAndSet(0,System.currentTimeMillis())){
            d.delay.set((SystemClock.elapsedRealtime()-exit).coerceAtLeast(0))
        }
    }
    fun pause(){
        session?.ready=false
        refreshSession?.invoke()
    }
    fun clear(){
        pause();session=null
        Libbox.securePrivacySetClassifier(null)
    }
    fun prepare(c:Context){
        pause()
        val app=c.applicationContext
        val rs=rules(app)
        if(rs.isEmpty()){clear();return}
        require(Build.VERSION.SDK_INT>=29){"Privacy Guard requires Android 10 or later for UID ownership checks"}
        val groups=rs.groupBy{r->
            val u=uid(app,r.pkg)?:error("Privacy Guard: selected application unavailable; review settings")
            require(selectable(app,r.pkg,u)){"Privacy Guard: selected UID cannot be isolated"}
            u
        }
        diagnostics.clear()
        val s=Session(app,groups,rs.map{it.pkg}.toSet(),SystemClock.elapsedRealtimeNanos())
        session=s
        Libbox.securePrivacySetClassifier(object:SecurePrivacyClassifier{
            override fun classifyFlow(protocol:Int,sourceAddress:String,sourcePort:Int,destinationAddress:String,destinationPort:Int):Int{
                if(session!==s||!s.ready||Build.VERSION.SDK_INT<29)return UNKNOWN
                val u=runCatching{
                    s.connectivity.getConnectionOwnerUid(protocol,
                        InetSocketAddress(InetAddresses.parseNumericAddress(sourceAddress),sourcePort),
                        InetSocketAddress(InetAddresses.parseNumericAddress(destinationAddress),destinationPort))
                }.getOrDefault(-1)
                if(u<0){s.missingOwner.incrementAndGet();return UNKNOWN}
                if(u in s.byUid){
                    // Detect package/UID reuse instead of trusting an old package mapping.
                    val owners=runCatching{s.context.packageManager.getPackagesForUid(u)?.toSet()}.getOrNull()?:return UNKNOWN
                    if(s.byUid.getValue(u).none{it.pkg in owners})return UNKNOWN
                    if(uidAllowed(s,u)){
                        val d = diag(u)
                        d.lastPermit.set(System.currentTimeMillis())
                        d.permits.incrementAndGet()
                        return u
                    }
                    drop(u);return BLOCKED
                }
                // Shared/system DNS and delegated system sockets cannot be
                // attributed to a selected application. Fail closed while any
                // selected UID is blocked; this can interrupt other apps' DNS.
                if (u % 100000 < 10000) {
                    if (s.byUid.keys.all { uidAllowed(s,it) }) return OTHER
                    if (destinationPort == 53 || destinationPort == 853) s.deniedSystemDns.incrementAndGet()
                    else s.deniedSystemOther.incrementAndGet()
                    return UNKNOWN
                }
                val owners=runCatching{s.context.packageManager.getPackagesForUid(u)?.toSet()}.getOrNull()?:return UNKNOWN
                if(owners.any{it in s.selected})return BLOCKED // changed UID: reconnect needed
                return OTHER
            }
            override fun allowGuardedUid(uid:Int):Boolean=uidAllowed(s,uid)
        })
    }
    fun stats():JSONObject=runCatching{JSONObject(Libbox.securePrivacyStats())}.getOrDefault(JSONObject())
    fun verifyGate(engine:String,ipv6:Boolean){
        val s=session?:return
        require(stats().optLong("active_filters",0)>0){"Privacy Guard: packet gate not attached"}
        s.engine=engine;s.ipv6=ipv6
    }
    fun activate(){
        val s=session?:return
        require(stats().optLong("active_filters",0)>0){"Privacy Guard: packet gate unavailable"}
        s.ready=true
        refreshSession?.invoke()
    }
    fun isReady()=session?.ready==true&&stats().optLong("active_filters",0)>0
    fun appStatus(c:Context,r:PrivacyRule,route:Int,vpn:Boolean):String {
        val s=session
        if(!vpn)return "VPN Disconnected"
        if(s==null||!isReady()||route!=1)return "Protection Unavailable"
        val u=uid(c,r.pkg)?:return "Protection Unavailable"
        if(u !in s.byUid)return "Protection Unavailable"
        if((r.foreground||r.screenOff)&&!screenOkay(s))return "Screen Locked · Internet Blocked"
        if(r.foreground&&!focus.connected)return "Foreground detector offline · Internet blocked even when open"
        if(r.foreground&&focus.until<=SystemClock.elapsedRealtime())return "Foreground unconfirmed · Internet Blocked"
        return if(uidAllowed(s,u))"Internet Allowed · policy" else "App in Background · Internet Blocked"
    }
    fun systemDnsBlocks(): Long = session?.deniedSystemDns?.get() ?: 0L
    fun sessionCounters(): List<Pair<String, Long>> {
        val s = session ?: return emptyList()
        return listOf(
            "Owner not identified" to s.missingOwner.get(),
            "System DNS port blocks" to s.deniedSystemDns.get(),
            "Other system blocks" to s.deniedSystemOther.get()
        )
    }
    fun diagnostics(c:Context,pkg:String):List<Pair<String,String>>{
        val s=session
        val d=uid(c,pkg)?.let{diagnostics[it]}
        fun date(v:Long)=if(v>0)java.text.DateFormat.getDateTimeInstance().format(java.util.Date(v))else "Not observed"
        return listOf(
            "Last confirmed foreground entry" to date(d?.lastFocus?.get()?:0),
            "Last UID allow decision" to date(d?.lastPermit?.get()?:0),
            "UID allow decisions" to (d?.permits?.get()?.toString() ?: "0"),
            "Last UID deny decision" to date(d?.lastDenied?.get() ?: 0),
            "Window check timeouts" to (d?.checkTimeouts?.get()?.toString() ?: "0"),
            "Last observed foreground exit" to date(d?.exitWall?.get()?:0),
            "First denied packet after exit" to date(d?.firstDropWall?.get()?:0),
            "Observed exit → first denied packet" to (d?.delay?.get()?.takeIf{it>=0}?.let{"$it ms"}?:"Not measured"),
            "Known selected-UID deny decisions" to (d?.drops?.get()?.toString()?:"0"),
            "Engine" to (s?.engine?:"Not active"),
            "IPv4" to (if(s?.ready==true)"Captured · connectivity not tested" else "Not confirmed"),
            "IPv6" to (if(s?.ready==true){if(s.ipv6)"Captured · connectivity not tested" else "Not enabled by native profile"}else "Not confirmed"),
        )
    }

    // Only the known full-tunnel generated structure is accepted with this
    // mode. No arbitrary direct route, route exclusion, HTTP inbound, bypass
    // action, externally bound socket, or automatic fallback is allowed.
    fun validateProfile(raw:String){
        val root=JSONObject(raw)
        fun keys(j:JSONObject,allowed:Set<String>)=j.keys().asSequence().all{it in allowed}
        fun objects(a:JSONArray)=(0 until a.length()).map{a.getJSONObject(it)}
        fun strings(a:JSONArray)=(0 until a.length()).map{a.getString(it)}
        require(keys(root,setOf("log","dns","inbounds","outbounds","endpoints","route"))){"Privacy Guard: custom profile not supported"}
        val ins=objects(root.getJSONArray("inbounds"))
        require(ins.size==1)
        val tun=ins.single()
        require(tun.optString("type")=="tun"&&tun.optString("tag")=="tun-in"&&tun.optBoolean("auto_route")&&tun.optBoolean("strict_route"))
        require(keys(tun,setOf("type","tag","address","auto_route","strict_route","stack")))
        val addresses=strings(tun.getJSONArray("address"))
        require(addresses.any{!it.substringBefore('/').contains(':')}&&addresses.any{it.substringBefore('/').contains(':')})
        val out=objects(root.getJSONArray("outbounds"))
        val endpoints=objects(root.optJSONArray("endpoints")?:JSONArray())
        val all=out+endpoints
        require(all.map{it.getString("tag")}.toSet().size==all.size)
        val groups=setOf("Select server","Auto • Best server","Balance • Round robin")
        val nodes=all.filter{it.getString("tag") !in groups}
        val tags=nodes.map{it.getString("tag")}.toSet()
        require(tags.isNotEmpty())
        for(n in nodes){
            require(n.optString("type") in setOf("vless","vmess","trojan","shadowsocks","hysteria2","wireguard"))
            require(!n.optBoolean("system")&&!n.has("detour")&&!n.has("bind_interface")&&!n.has("routing_mark"))
        }
        for(g in groups){
            val obj=out.single{it.getString("tag")==g}
            val members=strings(obj.getJSONArray("outbounds"))
            require(members.isNotEmpty()&&members.toSet().size==members.size)
            if(g=="Select server"){
                require(obj.optString("type")=="selector"&&members.toSet()==tags+(groups-g))
                require(obj.optString("default") in members)
            }else require(obj.optString("type")=="urltest"&&members.toSet()==tags)
        }
        val route=root.getJSONObject("route")
        require(keys(route,setOf("auto_detect_interface","default_domain_resolver","rules","final"))&&route.optBoolean("auto_detect_interface")&&route.optString("final")=="Select server"&&route.optString("default_domain_resolver")=="bootstrap")
        val rules=objects(route.getJSONArray("rules"))
        require(rules.size==2&&rules[0].length()==1&&rules[0].optString("action")=="sniff"&&rules[1].length()==2&&rules[1].optString("protocol")=="dns"&&rules[1].optString("action")=="hijack-dns")
        val dns=root.getJSONObject("dns")
        require(keys(dns,setOf("servers","final","strategy"))&&dns.optString("final")=="remote")
        val servers=objects(dns.getJSONArray("servers"))
        require(servers.size>=2&&servers.first().optString("type")=="local"&&servers.first().optString("tag")=="bootstrap"&&servers.first().length()==2)
        require(servers.drop(1).all{it.optString("type") in setOf("https","udp")&&it.optString("detour")=="Select server"})
    }
    fun compatibleProfile(raw:String):String{
        val root=JSONObject(raw)
        val tun=root.getJSONArray("inbounds").getJSONObject(0)
        tun.put("stack","gvisor")
        return root.toString()
    }
}
