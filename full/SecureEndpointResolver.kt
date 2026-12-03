package io.nekohasekai.sfa.secure

import android.content.Context
import android.net.ConnectivityManager
import android.net.DnsResolver
import android.net.InetAddresses
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.CancellationSignal
import android.os.SystemClock
import java.net.Inet4Address
import io.nekohasekai.sfa.bg.DefaultNetworkMonitor
import java.net.InetAddress
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Only the configured peer hostname is resolved before tunnel startup. */
object SecureEndpointResolver {
    // Successful bootstrap answers are held in memory only, scoped to the
    // selected physical network and hostname. Never persist a resolved peer.
    private data class Answer(val network:Network,val host:String,val ip:String,val expires:Long)
    private val lock=Mutex()
    private var cached:Answer?=null
    suspend fun resolve(c:Context,host:String):String?=lock.withLock{
        resolveLocked(c,host)
    }
    private suspend fun resolveLocked(c:Context,host:String):String? {
        if(Build.VERSION.SDK_INT<29)return null
        if(InetAddresses.isNumericAddress(host))return host
        val cm=c.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        fun physical(n:Network?):Boolean {
            if(n==null)return false
            val caps=cm.getNetworkCapabilities(n)?:return false
            return !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)&&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)&&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        }
        fun candidate():Network? {
            DefaultNetworkMonitor.defaultNetwork?.takeIf{physical(it)}?.let{return it}
            cm.activeNetwork?.takeIf{physical(it)}?.let{return it}
            @Suppress("DEPRECATION")
            return cm.allNetworks.filter{physical(it)}.sortedByDescending{
                cm.getNetworkCapabilities(it)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)==true
            }.firstOrNull()
        }
        val network=withTimeoutOrNull(2500L){
            var n=candidate()
            while(n==null){delay(150);n=candidate()}
            n
        }?:return null
        val now=SystemClock.elapsedRealtime()
        cached?.let{
            if(it.network==network&&it.host.equals(host,true)&&now<it.expires&&physical(network))return it.ip
        }
        cached=null
        val answer=withTimeoutOrNull(8000L){
            suspendCancellableCoroutine<List<InetAddress>?>{cont->
                val signal=CancellationSignal()
                cont.invokeOnCancellation{signal.cancel()}
                try{
                    DnsResolver.getInstance().query(network,host,DnsResolver.FLAG_EMPTY,
                        Executor{it.run()},signal,object:DnsResolver.Callback<List<InetAddress>>{
                        override fun onAnswer(answer:List<InetAddress>,rcode:Int){
                            if(cont.isActive)cont.resume(if(rcode==0)answer else null)
                        }
                        override fun onError(error:DnsResolver.DnsException){
                            if(cont.isActive)cont.resume(null)
                        }
                    })
                }catch(_:Exception){if(cont.isActive)cont.resume(null)}
            }
        }?:return null
        if(!physical(network))return null
        val valid=answer.filter{
            !it.isAnyLocalAddress&&!it.isMulticastAddress&&!it.isLoopbackAddress&&!it.isLinkLocalAddress&&
                it.hostAddress?.let{ip->!ip.contains('%')&&InetAddresses.isNumericAddress(ip)}==true
        }
        // The reference Android backend prefers IPv4 when both families exist.
        val ip=(valid.firstOrNull{it is Inet4Address}?:valid.firstOrNull())?.hostAddress?:return null
        cached=Answer(network,host,ip,SystemClock.elapsedRealtime()+60_000L)
        return ip
    }
}
