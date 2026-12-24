package io.nekohasekai.sfa.secure

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.util.TimeZone
import java.util.concurrent.FutureTask
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import kotlin.coroutines.resume

data class ExitAudit(val ip: String, val country: String, val city: String, val timezone: String)

internal enum class ExitSource(val label: String, val endpoint: String) {
    IP_INFO("IPinfo", "https://ipinfo.io/json"),
    IPWHOIS("IPWhois", "https://ipwho.is/"),
    CLOUDFLARE("Cloudflare", "https://1.1.1.1/cdn-cgi/trace")
}

internal data class ExitResult(
    val report: ExitAudit? = null,
    val message: String,
    val networkChanged: Boolean = false
)

// Only the Android caller can supply a connection. There is deliberately no
// default URL.openConnection path or retry outside the selected VPN network.
internal object ExitProbe {
    private val workers = ThreadPoolExecutor(0, 2, 20L, TimeUnit.SECONDS, SynchronousQueue())
    private val zones by lazy { TimeZone.getAvailableIDs().toSet() }
    private val countryCode = Regex("[A-Z]{2}")
    private val numeric = Regex("[0-9a-fA-F:.]{2,45}")

    private fun parse(source: ExitSource, body: String): ExitAudit {
        val fields = when (source) {
            ExitSource.IP_INFO, ExitSource.IPWHOIS -> {
                val json = JSONObject(body)
                val zone = if (source == ExitSource.IPWHOIS) {
                    require(json.opt("success") == true)
                    json.optJSONObject("timezone")?.optString("id").orEmpty()
                } else json.optString("timezone")
                ExitAudit(json.optString("ip").trim(), json.optString(if (source == ExitSource.IPWHOIS) "country_code" else "country"),
                    json.optString("city").takeIf { !json.isNull("city") && it.none(Char::isISOControl) }
                        ?.take(80).orEmpty(), zone.takeIf { it in zones }.orEmpty())
            }
            ExitSource.CLOUDFLARE -> {
                val lines = body.lineSequence().map { it.trim() }.toList()
                val ip = lines.single { it.startsWith("ip=") }.substringAfter('=')
                val country = lines.singleOrNull { it.startsWith("loc=") }?.substringAfter('=').orEmpty()
                ExitAudit(ip, country, "", "")
            }
        }
        // Never initiate a DNS lookup for data in an untrusted response.
        val ip = fields.ip
        require(numeric.matches(ip))
        if (':' in ip) {
            require(ip.count { it == ':' } >= 2)
            require(URI("https://[$ip]/").host != null)
        } else {
            val parts = ip.split('.')
            require(parts.size == 4 && parts.all { it.length in 1..3 && it.toIntOrNull() in 0..255 })
        }
        return fields.copy(country = fields.country.takeIf { countryCode.matches(it) }.orEmpty())
    }

    internal fun compare(samples: Map<ExitSource, ExitResult>): ExitResult {
        if (samples.values.any { it.networkChanged }) return changed()
        val reports = samples.values.mapNotNull { it.report }
        val details = samples.entries.joinToString("\n") { (provider, result) ->
            result.report?.let { "${provider.label} · ${it.ip} · ${it.country.ifBlank { "Unknown" }}" } ?: result.message
        }
        fun rejected(reason: String) = ExitResult(message = "Unconfirmed · $reason\n$details")
        if (reports.isEmpty()) return rejected("No valid responses.")
        fun address(ip: String) = if (':' in ip) java.net.InetAddress.getByName(ip).hostAddress else ip
        // Only numeric literals validated by parse() reach this comparison.
        if (reports.map { address(it.ip) }.distinct().size > 1)
            return rejected("Different exit IPs. Check server rotation or IPv4/IPv6.")
        val complete = reports.filter { it.country in java.util.Locale.getISOCountries() }
        if (complete.map { it.country }.distinct().size > 1) return rejected("Countries differ.")
        if (complete.size < 2) return rejected("Need two matching IP and country reports.")
        val zones = complete.map { it.timezone }.filter { it.isNotBlank() }.distinct()
        val location = complete.first().copy(
            timezone = zones.singleOrNull().orEmpty(),
            city = complete.map { it.city }.filter { it.isNotBlank() }.distinct().singleOrNull().orEmpty())
        val zoneNote = if (zones.size > 1) " Timezones differ." else if (zones.size == 1) " Timezone is an estimate." else ""
        return ExitResult(location, "IP and country match across ${complete.size} services.$zoneNote\n$details")
    }

    private fun changed() = ExitResult(message = "VPN network changed. Wait for the VPN to reconnect and refresh.", networkChanged = true)

    internal fun request(
        source: ExitSource, valid: () -> Boolean, open: (URL) -> HttpURLConnection
    ): ExitResult {
        fun failed(reason: String) = ExitResult(message = source.label + " · " + reason)
        return try {
            if (!valid()) return changed()
            val connection = open(URI(source.endpoint).toURL())
            try {
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                connection.connectTimeout = 6000
                connection.readTimeout = 6000
                connection.setRequestProperty("Accept", if (source != ExitSource.CLOUDFLARE) "application/json" else "text/plain")
                if (!valid()) return changed()
                val code = connection.responseCode
                if (!valid()) return changed()
                when (code) {
                    429 -> return failed("Request limit reached (429). Try later.")
                    401, 403 -> return failed("Request refused (HTTP $code).")
                    in 300..399 -> return failed("Unexpected redirect blocked (HTTP $code).")
                    !in 200..299 -> return failed("Service returned HTTP $code.")
                }
                val data = connection.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                    val out = StringBuilder()
                    val buffer = CharArray(2048)
                    while (true) {
                        if (!valid()) return changed()
                        val size = reader.read(buffer)
                        if (size < 0) break
                        if (out.length + size > 16384) return failed("Response too large.")
                        out.append(buffer, 0, size)
                    }
                    out.toString()
                }
                if (!valid()) return changed()
                val report = try { parse(source, data) } catch (_: Exception) {
                    return failed("Invalid response. No valid exit IP received.")
                }
                ExitResult(report, source.label + " · Sampled on the VPN network. App routes may differ.")
            } finally { connection.disconnect() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: UnknownHostException) {
            failed("DNS lookup failed on the VPN.")
        } catch (_: SocketTimeoutException) {
            failed("Connection timed out.")
        } catch (_: SSLException) {
            failed("Secure connection failed. Check the network and device clock.")
        } catch (_: SecurityException) {
            failed("Android denied access to the VPN network.")
        } catch (_: IOException) {
            failed("Could not reach the service through the VPN.")
        } catch (_: Exception) {
            failed("Could not complete the VPN check.")
        }
    }

    // DNS and socket operations may outlive coroutine cancellation. Cap both
    // the UI wait and outstanding workers, and reject results after a switch.
    internal suspend fun check(
        source: ExitSource, sameVpn: () -> Boolean, open: (URL) -> HttpURLConnection
    ): ExitResult {
        val result = withTimeoutOrNull(12000L) {
            suspendCancellableCoroutine<ExitResult> { cont ->
                val work = FutureTask<Unit> {
                    val response = request(source, { cont.isActive && sameVpn() }, open)
                    if (cont.isActive) cont.resume(response)
                }
                cont.invokeOnCancellation { work.cancel(true) }
                try { workers.execute(work) } catch (_: RejectedExecutionException) {
                    cont.resume(ExitResult(message = "Previous checks are still closing. Retry shortly."))
                }
            }
        } ?: ExitResult(message = source.label + " · VPN check timed out.")
        return if (sameVpn()) result else changed()
    }
}
