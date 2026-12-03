package io.nekohasekai.sfa.secure

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.FutureTask
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/** A latency sample through the active VPN only. No fallback to a physical network. */
object SecureConnectionProbe {
    data class Result(val ms:Int?=null,val status:String="Internet test unavailable")
    // Bound the number of stuck DNS/network operations even if Android does not
    // interrupt a native lookup promptly. No unbounded queue or repeated workers.
    private val workers=ThreadPoolExecutor(0,2,20,TimeUnit.SECONDS,SynchronousQueue<Runnable>())
    private val urls=listOf("https://www.gstatic.com/generate_204","https://cp.cloudflare.com/generate_204")
    suspend fun measure(context:Context,profile:Long):Result{
        if(QuickRouting.activeProfile(context)!=profile)return Result(status="Active profile changed")
        val cm=context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network=cm.activeNetwork?:return Result(status="VPN network unavailable")
        fun stillVpn()=cm.activeNetwork==network&&cm.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN)==true
        if(!stillVpn())return Result(status="VPN network unavailable")
        for(url in urls){
            val result=withTimeoutOrNull(9000L){
                suspendCancellableCoroutine<Int?>{cont->
                    val active=AtomicReference<HttpURLConnection?>(null)
                    val work=FutureTask<Unit>{
                        var measured:Int?=null
                        try{
                            if(cont.isActive&&stillVpn()){
                                val started=SystemClock.elapsedRealtime()
                                val c=network.openConnection(URL(url)) as HttpURLConnection
                                active.set(c)
                                if(cont.isActive){
                                    c.connectTimeout=5000;c.readTimeout=5000
                                    c.instanceFollowRedirects=false;c.useCaches=false
                                    if(c.responseCode==204&&stillVpn())measured=(SystemClock.elapsedRealtime()-started).toInt().coerceAtLeast(1)
                                }
                            }
                        }catch(_:Exception){}finally{
                            runCatching{active.getAndSet(null)?.disconnect()}
                        }
                        if(cont.isActive)cont.resume(measured)
                    }
                    cont.invokeOnCancellation{
                        work.cancel(true)
                        // Avoid running a potentially blocking disconnect on the UI thread;
                        // the worker owns cleanup after its bounded network operation.
                    }
                    try{workers.execute(work)}catch(_:java.util.concurrent.RejectedExecutionException){if(cont.isActive)cont.resume(null)}
                }
            }
            if(QuickRouting.activeProfile(context)!=profile||!stillVpn())return Result(status="VPN changed during test")
            if(result!=null)return Result(result,"VPN URL test passed")
        }
        return Result(status="URL test failed / timed out")
    }
}
