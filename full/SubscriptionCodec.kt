package io.nekohasekai.sfa.secure

import android.net.Uri
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.util.UUID

object SubscriptionCodec {
    data class Result(val config: String, val count: Int, val skipped: Int, val generated: Boolean)
    private fun decoded(s: String): String {
        val clean=s.trim().replace(Regex("\\s"),"")
        require(clean.length <= 8_000_000)
        val padded=clean+"=".repeat((4-clean.length%4)%4)
        return try { String(Base64.decode(padded,Base64.DEFAULT),Charsets.UTF_8) }
        catch (_: IllegalArgumentException) { String(Base64.decode(padded,Base64.URL_SAFE),Charsets.UTF_8) }
    }
    private fun list(xs: List<String>)=JSONArray(xs)
    private fun tls(o: JSONObject, security: String, sni: String, fp: String, pbk: String="", sid: String="", alpn: String="") {
        require(security in listOf("","none","tls","reality"))
        if(security=="" || security=="none") return
        val t=JSONObject().put("enabled",true).put("server_name",sni)
        if(fp.isNotBlank() || security=="reality") t.put("utls",JSONObject().put("enabled",true).put("fingerprint",fp.ifBlank{"chrome"}))
        if(security=="reality") { require(pbk.isNotBlank()); t.put("reality",JSONObject().put("enabled",true).put("public_key",pbk).put("short_id",sid)) }
        if(alpn.isNotBlank()) t.put("alpn",list(alpn.split(",").filter{it.isNotBlank()}))
        o.put("tls",t)
    }
    private fun transport(o: JSONObject, type: String, path: String, host: String, service: String, header: String="") {
        when(type.ifBlank{"tcp"}) {
            "tcp","raw" -> require(header.isBlank() || header=="none")
            "ws" -> {
                val w=JSONObject().put("type","ws").put("path",path.ifBlank{"/"})
                if(host.isNotBlank()) w.put("headers",JSONObject().put("Host",host))
                o.put("transport",w)
            }
            "grpc" -> o.put("transport",JSONObject().put("type","grpc").put("service_name",service))
            "httpupgrade" -> o.put("transport",JSONObject().put("type","httpupgrade").put("path",path.ifBlank{"/"}).put("host",host))
            else -> error("Unsupported transport")
        }
    }
    private fun base(type:String,host:String,port:Int):JSONObject {
        require(host.isNotBlank() && port in 1..65535)
        return JSONObject().put("type",type).put("server",host).put("server_port",port)
    }
    private fun parse(line:String): Pair<String,JSONObject> {
        val scheme=line.substringBefore("://").lowercase()
        if(scheme=="vmess") {
            val j=JSONObject(decoded(line.substringAfter("://").substringBefore("#")))
            val host=j.getString("add")
            val o=base("vmess",host,j.getString("port").toInt()).put("uuid",UUID.fromString(j.getString("id")).toString()).put("alter_id",j.optInt("aid",0)).put("security",j.optString("scy","auto").ifBlank{"auto"})
            val sec=j.optString("tls").ifBlank{"none"}
            tls(o,sec,j.optString("sni").ifBlank{host},j.optString("fp"),alpn=j.optString("alpn"))
            transport(o,j.optString("net"),j.optString("path"),j.optString("host"),j.optString("path"),j.optString("type"))
            return j.optString("ps","VMess") to o
        }
        if(scheme=="ss") {
            var raw=line.substringAfter("://").substringBefore("#").substringBefore("?")
            val original=Uri.parse(line)
            require(original.getQueryParameter("plugin").isNullOrEmpty())
            if(!raw.contains("@")) raw=decoded(raw)
            val split=raw.lastIndexOf('@'); require(split>0)
            var cred=Uri.decode(raw.substring(0,split))
            if(!cred.contains(":")) cred=decoded(cred)
            val method=cred.substringBefore(":");val password=cred.substringAfter(":","")
            require(method.isNotBlank() && password.isNotEmpty())
            val endpoint=Uri.parse("ss://"+raw.substring(split+1))
            val o=base("shadowsocks",requireNotNull(endpoint.host),endpoint.port).put("method",method).put("password",password)
            return (original.fragment ?: "Shadowsocks") to o
        }
        val u=Uri.parse(line)
        val host=requireNotNull(u.host)
        val user=requireNotNull(u.userInfo)
        fun q(k:String)=u.getQueryParameter(k).orEmpty()
        require(q("allowInsecure").lowercase() !in listOf("1","true") && q("insecure").lowercase() !in listOf("1","true"))
        val o=when(scheme) {
            "vless" -> {
                require(q("encryption").isBlank() || q("encryption")=="none")
                base("vless",host,u.port).put("uuid",UUID.fromString(user).toString()).apply{if(q("flow").isNotBlank()) put("flow",q("flow"))}
            }
            "trojan" -> base("trojan",host,if(u.port==-1)443 else u.port).put("password",user)
            "hy2","hysteria2" -> base("hysteria2",host,if(u.port==-1)443 else u.port).put("password",user).apply {
                if(q("obfs").isNotBlank()) { require(q("obfs")=="salamander"); put("obfs",JSONObject().put("type","salamander").put("password",q("obfs-password"))) }
            }
            else -> error("Unsupported scheme")
        }
        val security=if(scheme in listOf("hy2","hysteria2")) "tls" else q("security").ifBlank{if(scheme=="vless")"none" else "tls"}
        tls(o,security,q("sni").ifBlank{q("peer").ifBlank{host}},q("fp"),q("pbk"),q("sid"),q("alpn"))
        if(scheme !in listOf("hy2","hysteria2")) transport(o,q("type"),q("path"),q("host"),q("serviceName"),q("headerType"))
        return (u.fragment ?: scheme.uppercase()) to o
    }
    fun parseBody(raw:String): Result {
        require(raw.length<=8_000_000)
        var s=raw.trim().removePrefix("\uFEFF").trim()
        // Native WireGuard/Amnezia files or an individual encoded client export.
        val multi=s.lineSequence().count{it.contains("://")}>1
        if(!multi)WireConfig.parse(s)?.let{return generate(it,0)}
        if(!s.startsWith("{")&&!s.startsWith("[")&&!s.contains("://")) s=decoded(s).trim().removePrefix("\uFEFF").trim()
        if(s.lineSequence().count{it.contains("://")}<=1)WireConfig.parse(s)?.let{return generate(it,0)}
        if(s.startsWith("{") || s.startsWith("[")) {
            val j=JSONTokener(s).nextValue()
            if(j is JSONObject) {
                val endpoints=j.optJSONArray("endpoints")
                if(endpoints!=null&&endpoints.length()>0){
                    val a=j.optJSONArray("outbounds")?:JSONArray()
                    val count=endpoints.length()+(0 until a.length()).count{a.optJSONObject(it)?.optString("type") !in listOf("selector","urltest","direct","block","dns","")}
                    return Result(j.toString(),count,0,false)
                }
                val a=j.optJSONArray("outbounds") ?: run {
                    require(j.optString("type") in listOf("vless","vmess","trojan","shadowsocks","hysteria2"))
                    return generate(listOf(j.optString("tag","Server") to j),0)
                }
                val count=(0 until a.length()).count{a.optJSONObject(it)?.optString("type") !in listOf("selector","urltest","direct","block","dns","") }
                require(count>0)
                return Result(j.toString(),count,0,false)
            }
            if(j is JSONArray) {
                val nodes=(0 until j.length()).mapNotNull{j.optJSONObject(it)}.filter{it.optString("type") in listOf("vless","vmess","trojan","shadowsocks","hysteria2")}
                require(nodes.isNotEmpty())
                return generate(nodes.map{it.optString("tag","Server") to it},j.length()-nodes.size)
            }
            error("Unsupported JSON")
        }
        val lines=s.lineSequence().map{it.trim()}.filter{it.isNotBlank()&&!it.startsWith("#")}.distinct().toList()
        require(lines.size<=1500)
        val parsed=lines.map{runCatching{WireConfig.parse(it)?:listOf(parse(it))}.getOrNull()}
        val nodes=parsed.filterNotNull().flatten()
        require(nodes.isNotEmpty()){ "No supported configurations" }
        return generate(nodes,parsed.count{it==null})
    }
    private fun generate(nodes:List<Pair<String,JSONObject>>,skipped:Int): Result {
        val tags=mutableListOf<String>()
        val out=JSONArray()
        val endpoints=JSONArray()
        val dnsLists=mutableSetOf<String>()
        nodes.forEachIndexed{i,(name,config)->
            val tag=(name.replace(Regex("[\\p{Cntrl}]")," ").take(70).ifBlank{"Server"})+" #"+(i+1)
            config.put("tag",tag); tags.add(tag)
            if(config.optString("type")=="wireguard"){
                config.optJSONArray("_secure_dns")?.let{dnsLists.add(it.toString())}
                config.remove("_secure_dns");endpoints.put(config)
            }else out.put(config)
        }
        out.put(JSONObject().put("type","urltest").put("tag","Auto • Best server").put("outbounds",list(tags)).put("url","https://www.gstatic.com/generate_204").put("interval","3m").put("tolerance",50))
        out.put(JSONObject().put("type","urltest").put("tag","Balance • Round robin").put("outbounds",list(tags)).put("url","https://www.gstatic.com/generate_204").put("interval","3m").put("strategy","round-robin"))
        out.put(JSONObject().put("type","selector").put("tag","Select server").put("outbounds",list(listOf("Auto • Best server","Balance • Round robin")+tags)).put("default","Auto • Best server").put("interrupt_exist_connections",true))
        val tun=JSONObject().put("type","tun").put("tag","tun-in").put("address",list(listOf("172.19.0.1/30","fdfe:dcba:9876::1/126"))).put("auto_route",true).put("strict_route",true).put("stack","mixed")
        require(dnsLists.size<=1){"Import WireGuard profiles with different DNS servers separately"}
        require(dnsLists.isEmpty()||endpoints.length()==nodes.size){"Import profiles with private DNS separately from proxy subscriptions"}
        val dnsServers=JSONArray().put(JSONObject().put("type","local").put("tag","bootstrap"))
        val custom=dnsLists.firstOrNull()?.let{JSONArray(it)}
        if(custom!=null&&custom.length()>0){
            for(i in 0 until custom.length())dnsServers.put(JSONObject().put("type","udp").put("tag",if(i==0)"remote" else "remote-"+i).put("server",custom.getString(i)).put("detour","Select server"))
        }else dnsServers.put(JSONObject().put("type","https").put("tag","remote").put("server","1.1.1.1").put("detour","Select server"))
        val dns=JSONObject().put("servers",dnsServers).put("final","remote")
        val route=JSONObject().put("auto_detect_interface",true).put("default_domain_resolver","bootstrap").put("rules",JSONArray().put(JSONObject().put("action","sniff")).put(JSONObject().put("protocol","dns").put("action","hijack-dns"))).put("final","Select server")
        return Result(WireConfig.runtimeConfig(JSONObject().put("log",JSONObject().put("level","warn")).put("dns",dns).put("inbounds",JSONArray().put(tun)).put("outbounds",out).apply{if(endpoints.length()>0)put("endpoints",endpoints)}.put("route",route).toString(2)),nodes.size,skipped,true)
    }
}
