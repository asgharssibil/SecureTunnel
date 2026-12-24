package io.nekohasekai.sfa.secure

import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException
import kotlinx.coroutines.runBlocking

// Local fixtures only. Do not copy this class into the Android app.
private class Response(url: URL, val status: Int, val text: String) : HttpURLConnection(url) {
    var closed = false
    override fun connect() = Unit
    override fun usingProxy() = false
    override fun disconnect() { closed = true }
    override fun getResponseCode(): Int {
        check(!instanceFollowRedirects && !useCaches && connectTimeout > 0 && readTimeout > 0)
        return status
    }
    override fun getInputStream() = ByteArrayInputStream(text.toByteArray())
}

fun main() = runBlocking {
    val primary = ExitSource.IP_INFO
    val fallback = ExitSource.CLOUDFLARE
    val sample = """{"ip":"192.0.2.1","city":"Helsinki","country":"FI","timezone":"Europe/Helsinki"}"""
    fun get(body: String, status: Int = 200, source: ExitSource = primary): ExitResult {
        lateinit var response: Response
        val answer = ExitProbe.request(source, { true }) {
            check(it.protocol == "https")
            Response(it, status, body).also { x -> response = x }
        }
        check(response.closed)
        return answer
    }
    check(get(sample).report == ExitAudit("192.0.2.1", "FI", "Helsinki", "Europe/Helsinki"))
    check(get("""{"ip":"2001:db8::1","timezone":"Unknown"}""").report?.timezone == "")
    for (bad in listOf("127", "1.1.1.256", "abc", "not.example", "a::b::c", "", "1.2.3.4%3"))
        check(get("""{"ip":"$bad"}""").report == null)
    check(get("a".repeat(17000)).message.contains("too large"))
    check(get("<html>login</html>").report == null)
    for (code in listOf(301, 302, 401, 403, 429, 500, 503)) {
        val result = get(sample, code)
        check(result.report == null && code.toString() in result.message)
    }
    check(get("ip=203.0.113.9\nloc=FI\n", source = fallback).report == ExitAudit("203.0.113.9","FI","",""))
    check(get("ip=203.0.113.9\nip=192.0.2.1",source=fallback).report == null)
    for ((cause, hint) in listOf(UnknownHostException() to "DNS", SocketTimeoutException() to "timed out",
        SSLHandshakeException("test") to "Secure connection", SecurityException() to "Android denied")) {
        check(hint in ExitProbe.request(primary, { true }) { throw cause }.message)
    }
    var opened = false
    check(ExitProbe.request(primary, { false }) { opened = true; error("no VPN") }.networkChanged && !opened)
    var checks = 0
    check(ExitProbe.request(primary, { ++checks <= 3 }) { Response(it,200,sample) }.networkChanged)
    check(ExitProbe.check(primary, { true }) { Response(it, 200, sample) }.report?.country == "FI")
    val geo = get("""{"ip":"203.0.113.9","success":true,"country_code":"FI","timezone":{"id":"Europe/Helsinki"}}""",source=ExitSource.IPWHOIS)
    val cf = get("ip=203.0.113.9\nloc=FI", source=fallback)
    val denied = get("",403)
    check(get("""{"success":false,"ip":"203.0.113.9","country_code":"FI"}""",source=ExitSource.IPWHOIS).report == null)
    check(ExitProbe.compare(mapOf(fallback to cf, ExitSource.IPWHOIS to geo)).report?.country == "FI")
    val pair = mapOf(primary to denied, fallback to cf, ExitSource.IPWHOIS to geo)
    check(ExitProbe.compare(pair).report?.timezone == "Europe/Helsinki")
    check(ExitProbe.compare(pair - ExitSource.IPWHOIS).report == null)
    check(ExitProbe.compare(pair + (primary to get(sample))).report == null)
    check(ExitProbe.compare(pair + (fallback to get("ip=203.0.113.9\nloc=DE",source=fallback))).report == null)
    check(ExitProbe.compare(pair + (primary to denied.copy(networkChanged=true))).networkChanged)
    println("Exit probe response, cancellation boundary, network switch and HTTP fixtures passed.")
}
