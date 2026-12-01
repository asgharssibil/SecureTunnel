package com.securetunnel.companion

import android.content.Context
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class Exit(val ip: String, val country: String, val city: String, val tz: String)
data class Leak(val kind: String, val reachable: Boolean, val ip: String = "", val country: String = "", val detail: String = "")

object Checks {
    private val lang = mapOf(
        "US" to "en", "GB" to "en", "CA" to "en", "AU" to "en", "IE" to "en", "SG" to "en", "HK" to "en", "IN" to "en",
        "FI" to "fi", "SE" to "sv", "NO" to "nb", "DK" to "da", "IS" to "is", "DE" to "de", "AT" to "de", "CH" to "de",
        "NL" to "nl", "BE" to "nl", "FR" to "fr", "ES" to "es", "IT" to "it", "PT" to "pt", "PL" to "pl", "CZ" to "cs",
        "RO" to "ro", "BG" to "bg", "GR" to "el", "HU" to "hu", "LT" to "lv", "LV" to "lv", "EE" to "et", "TR" to "tr",
        "RU" to "ru", "UA" to "uk", "JP" to "ja", "KR" to "ko", "AE" to "ar", "IL" to "he", "BR" to "pt", "MX" to "es"
    )

    fun expectedLanguage(cc: String): String? = lang[cc.uppercase(java.util.Locale.ROOT)]
    fun acceptLanguage(cc: String): String {
        val l = expectedLanguage(cc) ?: return ""
        val c = cc.uppercase(java.util.Locale.ROOT)
        return if (l == "en") "en-$c,en;q=0.9" else "$l-$c,$l;q=0.9,en-US;q=0.8,en;q=0.7"
    }
    private fun parse(body: String): Exit {
        val j = JSONObject(body)
        return Exit(j.optString("ip"), j.optString("country"), j.optString("city"), j.optString("timezone")).also { require(it.ip.isNotBlank()) }
    }
    fun exit(): Exit? = try {
        val c = URL("https://ipinfo.io/json").openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 8000
            c.readTimeout = 8000
            c.instanceFollowRedirects = false
            c.useCaches = false
            parse(c.inputStream.bufferedReader().use { it.readText() })
        } finally { c.disconnect() }
    } catch (e: Exception) { null }

    private fun cm(ctx: Context) = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    fun vpnActive(ctx: Context): Boolean {
        val m = cm(ctx)
        val caps = m.getNetworkCapabilities(m.activeNetwork) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
    }
    fun locationOn(ctx: Context): Boolean {
        val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        return if (Build.VERSION.SDK_INT >= 28) lm.isLocationEnabled
        else lm.isProviderEnabled(LocationManager.GPS_PROVIDER) || lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
    }
    @Suppress("DEPRECATION")
    fun leakTest(ctx: Context): List<Leak> {
        val m = cm(ctx)
        val out = mutableListOf<Leak>()
        for (n in m.allNetworks) {
            val c = m.getNetworkCapabilities(n) ?: continue
            if (c.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
            if (!c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) continue
            val kind = when {
                c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
                c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "موبایل"
                else -> "شبکه"
            }
            try {
                val conn = n.openConnection(URL("https://ipinfo.io/json")) as HttpURLConnection
                try {
                    conn.connectTimeout = 6000
                    conn.readTimeout = 6000
                    conn.instanceFollowRedirects = false
                    conn.useCaches = false
                    val status = conn.responseCode
                    val e = if (status in 200..299) runCatching {
                        parse(conn.inputStream.bufferedReader().use { it.readText() })
                    }.getOrNull() else null
                    out += Leak(kind, true, e?.ip.orEmpty(), e?.country.orEmpty(), "HTTP $status")
                } finally { conn.disconnect() }
            } catch (ex: Exception) {
                out += Leak(kind, false, detail = ex.javaClass.simpleName)
            }
        }
        return out
    }
}
