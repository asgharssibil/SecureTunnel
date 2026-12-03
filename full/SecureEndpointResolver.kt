package io.nekohasekai.sfa.secure

import android.content.Context
import android.net.ConnectivityManager
import android.net.DnsResolver
import android.net.InetAddresses
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.CancellationSignal
import io.nekohasekai.sfa.bg.DefaultNetworkMonitor
import java.net.InetAddress
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/** Only the configured peer hostname is resolved before tunnel startup. */
object SecureEndpointResolver {
    suspend fun resolve(c:Context,host:String):String? {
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
        return answer.firstOrNull{
            !it.isAnyLocalAddress&&!it.isMulticastAddress&&!it.isLoopbackAddress&&!it.isLinkLocalAddress&&
                it.hostAddress?.let{ip->!ip.contains('%')&&InetAddresses.isNumericAddress(ip)}==true
        }?.hostAddress
    }
}
