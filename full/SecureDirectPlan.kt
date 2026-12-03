package io.nekohasekai.sfa.secure

import android.net.InetAddresses
import android.os.Build
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.net.IDN

/**
 * Native Direct is intentionally limited to an unambiguous single-peer,
 * full-tunnel profile in the SecureTunnel generated shape. Arbitrary JSON,
 * mixed subscriptions, partial tunnels and unsupported extensions keep the
 * compatible sing-box path, rather than silently changing routing policy.
 */
data class SecureDirectPlan(val tag:String,val addresses:List<String>,val dns:List<String>,val mtu:Int,private val uapi:String,val ipv6:Boolean,val endpointHost:String,val endpointPort:Int) {
    fun resolvedUapi(ip:String):String {
        require(numeric(ip))
        val endpoint=if(ip.contains(':'))"[$ip]:$endpointPort" else "$ip:$endpointPort"
        return uapi+"endpoint="+endpoint+"\n"
    }
    override fun toString()="SecureDirectPlan(redacted)"
    companion object {
        private fun arr(j:JSONObject,k:String)=j.getJSONArray(k).let{a->(0 until a.length()).map{a.getString(it)}}
        private fun numeric(s:String):Boolean=Build.VERSION.SDK_INT>=29&&!s.contains('%')&&InetAddresses.isNumericAddress(s)
        private fun hostName(s:String):String {
            if(numeric(s))return s
            require(s.length in 1..253&&!s.contains(':')&&!s.contains('%')&&!s.contains('/')&&!s.contains('\\'))
            val ascii=IDN.toASCII(s.removeSuffix("."),IDN.USE_STD3_ASCII_RULES)
            require(ascii.length in 1..253&&ascii.split('.').all{it.length in 1..63&&it.first().isLetterOrDigit()&&it.last().isLetterOrDigit()})
            require(ascii.any{it.isLetter()})
            return ascii
        }
        private fun key(s:String):String{
            val b=Base64.decode(s,Base64.DEFAULT);require(b.size==32)
            return b.joinToString(""){(it.toInt() and 255).toString(16).padStart(2,'0')}
        }
        private fun keys(j:JSONObject,allowed:Set<String>)=j.keys().asSequence().all{it in allowed}
        fun evaluate(raw:String):Pair<SecureDirectPlan?,String>{
            var reason="Profile is not a supported generated native configuration"
            return try {
            val j=JSONObject(raw)
            require(keys(j,setOf("log","dns","inbounds","outbounds","endpoints","route")))
            reason="Native Direct requires a single WireGuard or AmneziaWG endpoint"
            val es=j.getJSONArray("endpoints");require(es.length()==1)
            val ep=es.getJSONObject(0);require(ep.getString("type")=="wireguard"&&!ep.optBoolean("system"))
            require(keys(ep,setOf("type","tag","system","address","private_key","mtu","listen_port","peers","amnezia")))
            val tag=ep.getString("tag");require(tag.isNotBlank()&&tag.length<=100&&!tag.contains('\n'))
            reason="Unsupported interface address or IP family"
            val addresses=arr(ep,"address");require(addresses.isNotEmpty()&&addresses.all{
                val ip=it.substringBeforeLast('/');val bits=it.substringAfterLast('/').toIntOrNull()
                numeric(ip)&&bits!=null&&bits in 0..(if(ip.contains(':'))128 else 32)
            })
            require(addresses.any{!it.substringBefore('/').contains(':')})
            val ipv6=addresses.any{it.substringBefore('/').contains(':')}
            reason="Native Direct requires one peer with supported fields"
            val peers=ep.getJSONArray("peers");require(peers.length()==1)
            val peer=peers.getJSONObject(0)
            require(keys(peer,setOf("address","port","public_key","pre_shared_key","allowed_ips","persistent_keepalive_interval")))
            reason="Partial-tunnel AllowedIPs require compatibility routing"
            val allowed=arr(peer,"allowed_ips")
            require("0.0.0.0/0" in allowed&&(!ipv6||"::/0" in allowed))
            require(allowed.all{p->numeric(p.substringBeforeLast('/'))&&p.substringAfterLast('/').toIntOrNull()?.let{it in 0..(if(p.contains(':'))128 else 32)}==true})
            reason="Invalid server hostname or endpoint IP"
            val host=hostName(peer.getString("address"))
            val port=peer.getInt("port");require(port in 1..65535)
            reason="Custom or mixed server groups require compatibility routing"
            val out=j.getJSONArray("outbounds");require(out.length()==3)
            val groups=(0 until out.length()).map{out.getJSONObject(it)}.associateBy{it.getString("tag")}
            val selector=groups.getValue("Select server")
            require(selector.getString("type")=="selector"&&keys(selector,setOf("type","tag","outbounds","default","interrupt_exist_connections")))
            require(arr(selector,"outbounds").toSet()==setOf("Auto • Best server","Balance • Round robin",tag))
            require(selector.optString("default") in arr(selector,"outbounds"))
            for(g in listOf("Auto • Best server","Balance • Round robin")){
                val o=groups.getValue(g)
                require(o.getString("type")=="urltest"&&arr(o,"outbounds")==listOf(tag)&&keys(o,setOf("type","tag","outbounds","url","interval","tolerance","strategy","idle_timeout")))
            }
            reason="Custom routing rules require compatibility routing"
            val route=j.getJSONObject("route")
            require(keys(route,setOf("auto_detect_interface","default_domain_resolver","rules","final"))&&route.getBoolean("auto_detect_interface")&&route.getString("final")=="Select server"&&route.getString("default_domain_resolver")=="bootstrap")
            val rules=route.getJSONArray("rules");require(rules.length()==2)
            require(rules.getJSONObject(0).length()==1&&rules.getJSONObject(0).optString("action")=="sniff")
            require(rules.getJSONObject(1).length()==2&&rules.getJSONObject(1).optString("action")=="hijack-dns"&&rules.getJSONObject(1).optString("protocol")=="dns")
            reason="Custom inbound or HTTP proxy requires compatibility routing"
            val ins=j.getJSONArray("inbounds");require(ins.length()==1)
            val inbound=ins.getJSONObject(0)
            require(inbound.getString("type")=="tun"&&inbound.getString("tag")=="tun-in"&&inbound.getBoolean("auto_route")&&inbound.getBoolean("strict_route"))
            require(keys(inbound,setOf("type","tag","address","auto_route","strict_route","stack")))
            reason="Custom DNS or encrypted DNS requires compatibility routing"
            val dnsRoot=j.getJSONObject("dns");require(keys(dnsRoot,setOf("servers","final","strategy"))&&dnsRoot.getString("final")=="remote")
            val ds=dnsRoot.getJSONArray("servers");require(ds.length()>=2)
            val bootstrap=ds.getJSONObject(0);require(bootstrap.length()==2&&bootstrap.optString("type")=="local"&&bootstrap.optString("tag")=="bootstrap")
            val dns=mutableListOf<String>()
            for(i in 1 until ds.length()){
                val d=ds.getJSONObject(i)
                // Preserve the imported native DNS IPs. A generated DoH-only
                // profile retains the compatibility path instead of silently
                // downgrading encrypted DNS to UDP.
                require(d.optString("type")=="udp"&&d.optString("detour")=="Select server"&&keys(d,setOf("type","tag","server","detour")))
                val ip=d.getString("server");require(numeric(ip)&&(ipv6||!ip.contains(':')))
                dns.add(ip)
            }
            require(dns.isNotEmpty())
            reason="Unsupported MTU or native client parameters"
            val mtu=ep.optInt("mtu",1280);require(mtu in (if(ipv6)1280 else 576)..9000)
            val ipc=StringBuilder()
            fun line(k:String,v:String){
                require(v.isNotEmpty()&&v.length<=8192&&!v.contains('\n')&&!v.contains('\r')&&!v.contains('\u0000'))
                ipc.append(k).append('=').append(v).append('\n')
            }
            line("private_key",key(ep.getString("private_key")))
            val listen=ep.optInt("listen_port",0);require(listen in 0..65535)
            line("listen_port",listen.toString())
            ep.optJSONObject("amnezia")?.let{aw->
                val names=setOf("jc","jmin","jmax","s1","s2","s3","s4","h1","h2","h3","h4","i1","i2","i3","i4","i5","header_protection_key","content_padding_addition","rekey_after_time","rekey_timeout","reject_after_time","keepalive_timeout","max_handshake_attempts","random_trailers","disable_cookies")
                require(keys(aw,names))
                for(k in aw.keys().asSequence().sorted())line(k,aw.getString(k))
            }
            line("public_key",key(peer.getString("public_key")))
            if(peer.has("pre_shared_key"))line("preshared_key",key(peer.getString("pre_shared_key")))
            for(p in allowed)line("allowed_ip",p)
            val keep=peer.optInt("persistent_keepalive_interval",0);require(keep in 0..65535)
            line("persistent_keepalive_interval",keep.toString())
            SecureDirectPlan(tag,addresses,dns,mtu,ipc.toString(),ipv6,host,port) to "Native Direct eligible"
            }catch(_:Exception){
                // Only constant reason strings leave this parser. Never expose input or UAPI.
                null to reason
            }
        }
        fun from(raw:String):SecureDirectPlan?=evaluate(raw).first
    }
}
