package io.nekohasekai.sfa.secure

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.Locale
import java.util.zip.InflaterInputStream

/** Native client exports only. No SSH/admin provisioning, scripts or external conversion. */
object WireConfig {
    private const val LIMIT=8_000_000
    private val marker=Regex("(?im)^\\s*\\[Interface\\]\\s*$")
    private val fields=mapOf("headerprotectionkey" to "header_protection_key","contentpaddingaddition" to "content_padding_addition",
        "rekeyaftertime" to "rekey_after_time","rekeytimeout" to "rekey_timeout","rejectaftertime" to "reject_after_time",
        "keepalivetimeout" to "keepalive_timeout","maxhandshakeattempts" to "max_handshake_attempts",
        "randomtrailers" to "random_trailers","disablecookies" to "disable_cookies")
    private val awgKeys=setOf("jc","jmin","jmax","s1","s2","s3","s4","h1","h2","h3","h4","i1","i2","i3","i4","i5")
    private fun b64(value:String):ByteArray {
        val s=value.filterNot{it.isWhitespace()}
        require(s.length<=LIMIT*2)
        return runCatching{Base64.decode(s,Base64.URL_SAFE or Base64.NO_WRAP)}.getOrElse{Base64.decode(s,Base64.DEFAULT)}
    }
    private fun decodeQt(bytes:ByteArray):String {
        require(bytes.size in 1..LIMIT)
        if(bytes.size>=6 && (bytes[4].toInt() and 255)==0x78){
            val length=ByteBuffer.wrap(bytes,0,4).int
            require(length in 1..LIMIT){"Invalid Amnezia export length"}
            val out=ByteArrayOutputStream(minOf(length,65536))
            InflaterInputStream(ByteArrayInputStream(bytes,4,bytes.size-4)).use{r->
                val b=ByteArray(8192)
                while(true){val n=r.read(b);if(n<0)break;require(out.size()+n<=length);out.write(b,0,n)}
            }
            require(out.size()==length)
            return out.toString("UTF-8")
        }
        return bytes.toString(Charsets.UTF_8)
    }
    fun fileText(bytes:ByteArray)=decodeQt(bytes)
    private fun key(value:String):String {
        val b=b64(value);require(b.size==32){"Invalid WireGuard key"}
        return Base64.encodeToString(b,Base64.NO_WRAP)
    }
    private fun split(value:String)=value.split(',').map{it.trim()}.filter{it.isNotEmpty()}
    private fun jsonArray(values:List<String>)=JSONArray(values)
    private fun prefix(value:String)=if('/' in value)value else value+if(':' in value)"/128" else "/32"
    private fun conf(raw:String,forceAwg:Boolean=false):Pair<String,JSONObject>{
        val intf=linkedMapOf<String,String>()
        val peers=mutableListOf<MutableMap<String,String>>()
        var section:MutableMap<String,String>?=null
        for(line in raw.lineSequence()){
            val s=line.trim().removePrefix("\uFEFF")
            if(s.isEmpty()||s.startsWith("#")||s.startsWith(";"))continue
            if(s.equals("[Interface]",true)){require(section==null);section=intf;continue}
            if(s.equals("[Peer]",true)){require(section!=null);val peer=linkedMapOf<String,String>();peers.add(peer);section=peer;continue}
            val target=requireNotNull(section){"Missing Interface section"}
            val k=s.substringBefore('=').trim().lowercase(Locale.ROOT)
            val v=s.substringAfter('=',"").trim()
            require(k.isNotEmpty()&&v.isNotEmpty()&&!k.contains('[')&&!v.contains('\u0000')){"Invalid configuration line"}
            if(k in setOf("address","dns","allowedips")&&target.containsKey(k))target[k]=target.getValue(k)+","+v
            else {require(!target.containsKey(k)){"Duplicate configuration field"};target[k]=v}
        }
        require(peers.isNotEmpty()&&peers.size<=64)
        val awg=JSONObject()
        for((k,v) in intf){
            if(k in awgKeys || k in fields){
                val name=fields[k]?:k
                val value=when(name){
                    "header_protection_key"->b64(v).also{require(it.size==32)}.joinToString(""){"%02x".format(it.toInt() and 255)}
                    "random_trailers","disable_cookies"->when(v.lowercase(Locale.ROOT)){"1","true","on","yes","t"->"true";"0","false","off","no","f"->"false";else->error("Invalid Amnezia boolean")}
                    else->v
                }
                awg.put(name,value)
            }else require(k in setOf("address","privatekey","dns","mtu","listenport")){"Unsupported Interface field; scripts or embedded app routing are not imported"}
        }
        val isAwg=forceAwg||awg.length()>0
        val address=split(intf.getValue("address")).map(::prefix);require(address.isNotEmpty())
        val ep=JSONObject().put("type","wireguard").put("system",false).put("address",jsonArray(address))
            .put("private_key",key(intf.getValue("privatekey")))
        val mtu=intf["mtu"]?.toIntOrNull()?:if(isAwg)1280 else 1408
        require(mtu in 576..9000);ep.put("mtu",mtu)
        intf["listenport"]?.let{val port=it.toInt();require(port in 0..65535);require(!isAwg||port==0){"Amnezia client requires automatic listen port"};if(port!=0)ep.put("listen_port",port)}
        if(isAwg)ep.put("amnezia",awg)
        val dns=split(intf["dns"].orEmpty())
        // DNS search suffixes are not DNS servers; do not silently replace private resolvers.
        require(dns.all{it.contains(':')||it.matches(Regex("[0-9]+(\\.[0-9]+){3}"))}){"Unsupported DNS search suffix"}
        if(dns.isNotEmpty())ep.put("_secure_dns",jsonArray(dns))
        val peerArray=JSONArray()
        for(p in peers){
            require(p.keys.all{it in setOf("publickey","presharedkey","endpoint","allowedips","persistentkeepalive")}){"Unsupported peer field"}
            val endpoint=p.getValue("endpoint")
            val host=endpoint.substringBeforeLast(':').removePrefix("[").removeSuffix("]")
            val port=endpoint.substringAfterLast(':').toInt();require(host.isNotBlank()&&port in 1..65535)
            val allowed=split(p.getValue("allowedips")).map(::prefix);require(allowed.isNotEmpty())
            val j=JSONObject().put("address",host).put("port",port).put("public_key",key(p.getValue("publickey"))).put("allowed_ips",jsonArray(allowed))
            p["presharedkey"]?.let{j.put("pre_shared_key",key(it))}
            p["persistentkeepalive"]?.let{val n=if(it.equals("off",true))0 else it.toInt();require(n in 0..65535);j.put("persistent_keepalive_interval",n)}
            peerArray.put(j)
        }
        ep.put("peers",peerArray)
        return (if(isAwg)"AmneziaWG" else "WireGuard") to ep
    }
    private fun nativeExport(j:JSONObject):List<Pair<String,JSONObject>>? {
        val containers=j.optJSONArray("containers")?:return null
        require(j.optString("userName").isBlank()&&j.optString("password").isBlank()){"Export a client connection, not an administrator key"}
        val result=mutableListOf<Pair<String,JSONObject>>()
        for(i in 0 until containers.length()){
            val c=containers.optJSONObject(i)?:continue
            for(type in listOf("awg","wireguard")){
                val proto=c.optJSONObject(type)?:continue
                val last=proto.opt("last_config")
                val client=when(last){is JSONObject->last;is String->runCatching{JSONObject(last)}.getOrNull();else->null}
                val raw=client?.optString("config").orEmpty().ifBlank{proto.optString("config")}
                if(marker.containsMatchIn(raw))result.add(conf(raw,type=="awg"))
            }
        }
        require(result.isNotEmpty()){"No native client config in export; export AmneziaWG/WireGuard .conf"}
        return result
    }
    /** Do not mutate arbitrary native profiles or remove the IPv6 capture routes. */
    fun runtimeConfig(raw:String):String {
        if(raw.isBlank())return raw
        val j=runCatching{JSONObject(raw)}.getOrNull()?:return raw
        val route=j.optJSONObject("route")?:return raw
        val dns=j.optJSONObject("dns")?:return raw
        val e=j.optJSONArray("endpoints")?:return raw
        val o=j.optJSONArray("outbounds")?:return raw
        if(route.optString("final")!="Select server"||dns.optString("final")!="remote"||e.length()==0)return raw
        if((0 until o.length()).any{o.optJSONObject(it)?.optString("type") !in setOf("selector","urltest")})return raw
        val ipv4Only=(0 until e.length()).all{i->
            val ep=e.optJSONObject(i)?:return@all false
            val addresses=ep.optJSONArray("address")?:return@all false
            ep.optString("type")=="wireguard"&&addresses.length()>0&&(0 until addresses.length()).all{!addresses.optString(it).contains(':')}
        }
        if(!ipv4Only||dns.has("strategy"))return raw
        dns.put("strategy","ipv4_only")
        return j.toString()
    }
    fun parse(raw:String):List<Pair<String,JSONObject>>? {
        var s=raw.trim().removePrefix("\uFEFF").trim()
        val scheme=s.substringBefore("://","").lowercase(Locale.ROOT)
        if(scheme in setOf("vpn","awg","wg")){
            require(!s.substringAfter("://").contains("://")){"Import one encoded connection at a time"}
            s=decodeQt(b64(s.substringAfter("://").substringBefore('#'))).trim()
            if(marker.containsMatchIn(s))return listOf(conf(s,scheme=="awg"))
            if(s.startsWith("{"))return requireNotNull(nativeExport(JSONObject(s))){"Unsupported connection export"}
            error("Unsupported Amnezia/WireGuard export")
        }
        if(marker.containsMatchIn(s))return listOf(conf(s))
        if(s.startsWith("{"))return nativeExport(JSONObject(s))
        return null
    }
}
