package io.nekohasekai.sfa.secure

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import androidx.activity.ComponentActivity
import io.nekohasekai.sfa.compose.screen.configuration.ProfileImportHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.TimeZone

class PrivacyActivity : ComponentActivity() {
    private val navy get() = SecureAppearance.background(this)
    private val panel get() = SecureAppearance.panel(this)
    private val mint get() = if(SecureAppearance.isDark(this))Color.rgb(99,224,203) else Color.rgb(33,86,191)
    private val muted get() = if(SecureAppearance.isDark(this))Color.rgb(167,185,208) else Color.rgb(71,90,110)
    private lateinit var root: LinearLayout
    private lateinit var result: TextView
    private lateinit var status: TextView
    private var pulse: ObjectAnimator? = null
    private var web: WebView? = null
    private var busy = false
    private val cm get() = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private fun dp(n: Int) = (n * resources.displayMetrics.density + .5f).toInt()
    private fun shape(color: Int, radius: Int = 20) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radius).toFloat()
    }
    private fun text(s: String, size: Float, color: Int = SecureAppearance.foreground(this@PrivacyActivity)) = TextView(this).apply {
        text = s; textSize = size; setTextColor(color); setPadding(0,dp(5),0,dp(5))
    }
    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; setPadding(dp(18),dp(15),dp(18),dp(15))
        background = shape(panel)
        root.addView(this, LinearLayout.LayoutParams(-1,-2).apply { bottomMargin = dp(12) })
    }
    private fun action(parent: LinearLayout, title: String, subtitle: String, f: () -> Unit) {
        val b = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(12),dp(10),dp(12),dp(10))
            background = shape(SecureAppearance.panel(this@PrivacyActivity),12); isClickable = true; isFocusable = true
            addView(text(title,16f,mint).apply { setTypeface(null,Typeface.BOLD) })
            addView(text(subtitle,12f,muted))
            setOnClickListener {
                animate().scaleX(.97f).scaleY(.97f).setDuration(80).withEndAction {
                    animate().scaleX(1f).scaleY(1f).setDuration(100).start()
                    f()
                }.start()
            }
        }
        parent.addView(b, LinearLayout.LayoutParams(-1,-2).apply { topMargin = dp(8) })
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(if(SecureAppearance.isDark(this))android.R.style.Theme_Material_NoActionBar else android.R.style.Theme_Material_Light_NoActionBar)
        super.onCreate(savedInstanceState)
        dashboard()
    }
    private fun dashboard() {
        pulse?.cancel()
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(20),dp(24),dp(20),dp(24))
            setBackgroundColor(navy)
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            setOnApplyWindowInsetsListener { v, insets ->
                if (android.os.Build.VERSION.SDK_INT >= 30) {
                    val bars = insets.getInsets(WindowInsets.Type.systemBars())
                    v.setPadding(dp(20), dp(20)+bars.top, dp(20), dp(20)+bars.bottom)
                } else {
                    @Suppress("DEPRECATION")
                    v.setPadding(dp(20), dp(20)+insets.systemWindowInsetTop, dp(20), dp(20)+insets.systemWindowInsetBottom)
                }
                insets
            }
        }
        setContentView(ScrollView(this).apply { setBackgroundColor(navy); addView(root); fitsSystemWindows = true })
        root.addView(text("SECURETUNNEL",13f,mint).apply { letterSpacing = .18f })
        root.addView(text("Privacy Center",30f).apply { setTypeface(null,Typeface.BOLD) })
        root.addView(text("Connection intelligence • local controls",14f,muted))
        val hero = card().apply { gravity = Gravity.CENTER }
        val orb = text("◈",56f,mint).apply { gravity = Gravity.CENTER; alpha = .85f }
        hero.addView(orb)
        status = text("",21f).apply { gravity = Gravity.CENTER; setTypeface(null,Typeface.BOLD) }
        hero.addView(status)
        hero.addView(text("VPN transport detected on this device",13f,muted))
        pulse = ObjectAnimator.ofFloat(orb, "alpha", .55f,1f).apply {
            duration = 1400; repeatCount = ValueAnimator.INFINITE; repeatMode = ValueAnimator.REVERSE; start()
        }
        val c = card()
        c.addView(text("CONNECTION TOOLS",12f,mint))
        action(c,"Import VLESS / JSON","Paste a Reality, TLS, WebSocket or gRPC link, or a full sing-box JSON profile.") { importDialog() }
        action(c,"Exit IP & device audit","Check public IP, country, timezone, locale, location toggle and Android VPN status.") {
            confirm("Exit IP audit","Requests ipinfo.io. The service may see your actual IP if traffic is outside the VPN.") { audit() }
        }
        action(c,"Date & time settings","Manually adjust or restore your device timezone. VPN cannot change the system timezone automatically.") {
            startActivity(Intent(Settings.ACTION_DATE_SETTINGS))
        }
        action(c,"Kill-switch probe","Explicitly attempt an HTTPS connection on non-VPN networks.") {
            confirm("Potential real IP exposure","This deliberate bypass test may reveal your real IP to ipinfo.io. A failed request does not prove lockdown.") { bypass() }
        }
        action(c,"Android VPN protection","Set Always-on VPN and Block connections without VPN.") {
            startActivity(Intent(Settings.ACTION_VPN_SETTINGS))
        }
        action(c,"Private web session","HTTPS only; no cookies, location, camera or microphone access.") { browser() }
        val r = card()
        r.addView(text("LIVE REPORT",12f,mint))
        result = text("Run an audit to see results. No test has been performed.",14f)
        r.addView(result)
        val s = card()
        action(s,"Return to VPN dashboard","Connect, manage profiles, routing and logs.") { finish() }
        refresh()
    }
    override fun onResume() { super.onResume(); if (::status.isInitialized) refresh() }
    private fun vpnActive(): Boolean = cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
    private fun refresh() { status.text = if(vpnActive()) "VPN ACTIVE" else "VPN NOT DETECTED"; status.setTextColor(if(vpnActive()) mint else muted) }
    private fun confirm(title: String, message: String, f: () -> Unit) {
        AlertDialog.Builder(this).setTitle(title).setMessage(message).setNegativeButton("Cancel",null).setPositiveButton("Continue") { _,_ -> f() }.show()
    }
    private fun runReport(block: () -> String) {
        if(busy) return
        busy = true; result.text = "Running…"
        lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { block() }.getOrElse { "Inconclusive: " + it.javaClass.simpleName } }
            busy = false
            if(web == null && !isFinishing) { result.text = r; refresh() }
        }
    }
    private fun request(conn: HttpURLConnection): Pair<Int,String> {
        try {
            conn.connectTimeout = 7000; conn.readTimeout = 7000; conn.useCaches = false; conn.instanceFollowRedirects = false
            val code = conn.responseCode
            val body = if(code in 200..299) conn.inputStream.bufferedReader().use { it.readText().take(16384) } else ""
            return code to body
        } finally { conn.disconnect() }
    }
    private fun audit() = runReport {
        val loc = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        @Suppress("DEPRECATION")
        val enabled = if(android.os.Build.VERSION.SDK_INT >= 28) loc.isLocationEnabled else loc.isProviderEnabled(LocationManager.GPS_PROVIDER) || loc.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
        val local = android.content.res.Resources.getSystem().configuration.locales[0]
        val devTz = TimeZone.getDefault().id
        val out = StringBuilder("VPN transport: ${vpnActive()}\nDevice timezone: $devTz\nDevice locale: ${local.toLanguageTag()}\nLocation services enabled: $enabled\n")
        val (code,body) = request(URL("https://ipinfo.io/json").openConnection() as HttpURLConnection)
        if(code !in 200..299) out.append("IP service returned HTTP $code. Inconclusive.")
        else {
            val j=JSONObject(body)
            val zone=j.optString("timezone")
            val country=j.optString("country")
            out.append("Exit IP: ${j.optString("ip")}\nExit country: $country\nExit city: ${j.optString("city")}\nExit timezone: $zone\n")
            out.append("Timezone ID: ${if(zone.isEmpty()) "unknown" else if(zone==devTz) "matches" else "differs"}\n")
            out.append("Locale region: ${if(country.isEmpty() || local.country.isEmpty()) "unknown" else if(local.country.equals(country,true)) "matches" else "differs"}\n")
        }
        out.append("\nTimezone/locale mismatch is not proof of a leak. GPS coordinates are not collected. DNS and IPv6 are not certified.").toString()
    }
    @Suppress("DEPRECATION")
    private fun bypass() = runReport {
        if(!vpnActive()) return@runReport "VPN not detected. Connect first."
        val sb=StringBuilder()
        for(n in cm.allNetworks) {
            val caps=cm.getNetworkCapabilities(n) ?: continue
            if(caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) continue
            val name=if(caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) "Wi-Fi" else if(caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) "Cellular" else "Other"
            try {
                val (code,body)=request(n.openConnection(URL("https://ipinfo.io/json")) as HttpURLConnection)
                val ip=runCatching { JSONObject(body).optString("ip") }.getOrDefault("")
                sb.append("$name: possible bypass; HTTP $code, IP $ip\n")
            } catch(e: Exception) { sb.append("$name: request failed; inconclusive (${e.javaClass.simpleName})\n") }
        }
        if(sb.isEmpty()) sb.append("No non-VPN network visible; inconclusive.\n")
        sb.append("This is not a DNS, IPv6 or system-wide lockdown certification.").toString()
    }
    private fun importDialog() {
        val entry=EditText(this).apply {
            hint="vless://… or sing-box JSON"; minLines=4; maxLines=8
            setTextColor(SecureAppearance.foreground(this@PrivacyActivity)); setHintTextColor(muted)
            inputType=android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        AlertDialog.Builder(this).setTitle("Import and validate profile").setView(entry).setNegativeButton("Cancel",null).setPositiveButton("Import") { _,_ ->
            val raw=entry.text.toString().trim()
            lifecycleScope.launch {
                val outcome=withContext(Dispatchers.IO) {
                    try {
                        val json=if(raw.startsWith("vless://")) vless(raw) else JSONObject(raw).toString()
                        ProfileImportHandler(this@PrivacyActivity).importJsonConfiguration(json,"SecureTunnel imported")
                    } catch(e: Exception) { ProfileImportHandler.ImportResult.Error("Invalid or unsupported configuration.") }
                }
                when(outcome) {
                    is ProfileImportHandler.ImportResult.Success -> { AlertDialog.Builder(this@PrivacyActivity).setTitle("Profile imported").setMessage("Return to the VPN dashboard to connect. If already connected, restart the tunnel to apply it.").setPositiveButton("Dashboard") { _,_ -> finish() }.show() }
                    is ProfileImportHandler.ImportResult.Error -> AlertDialog.Builder(this@PrivacyActivity).setTitle("Import failed").setMessage("The core rejected this configuration. Verify protocol options and try a compatible JSON profile.").setPositiveButton("OK",null).show()
                }
            }
        }.show()
    }
    private fun vless(raw: String): String {
        val u=Uri.parse(raw)
        val host=requireNotNull(u.host)
        val uuid=requireNotNull(u.userInfo)
        java.util.UUID.fromString(uuid)
        require(u.port in 1..65535)
        fun q(k: String)=u.getQueryParameter(k).orEmpty()
        require(q("encryption").isEmpty() || q("encryption")=="none")
        val o=JSONObject().put("type","vless").put("tag","proxy").put("server",host).put("server_port",u.port).put("uuid",uuid)
        if(q("flow").isNotEmpty()) o.put("flow",q("flow"))
        val sec=q("security").ifEmpty { "none" }
        require(sec in listOf("none","tls","reality"))
        if(sec!="none") {
            val tls=JSONObject().put("enabled",true).put("server_name",q("sni").ifEmpty { host })
            val fp=q("fp").ifEmpty { "chrome" }
            tls.put("utls",JSONObject().put("enabled",true).put("fingerprint",fp))
            if(sec=="reality") {
                require(q("pbk").isNotBlank())
                tls.put("reality",JSONObject().put("enabled",true).put("public_key",q("pbk")).put("short_id",q("sid")))
            }
            if(q("alpn").isNotEmpty()) tls.put("alpn",JSONArray(q("alpn").split(",")))
            o.put("tls",tls)
        }
        when(val transport=q("type").ifEmpty { "tcp" }) {
            "tcp","raw" -> require(q("headerType").isEmpty() || q("headerType")=="none")
            "ws" -> {
                val w=JSONObject().put("type","ws").put("path",q("path").ifEmpty { "/" })
                if(q("host").isNotEmpty()) w.put("headers",JSONObject().put("Host",q("host")))
                o.put("transport",w)
            }
            "grpc" -> o.put("transport",JSONObject().put("type","grpc").put("service_name",q("serviceName")))
            else -> error("Unsupported transport: $transport")
        }
        val tun=JSONObject().put("type","tun").put("tag","tun-in").put("address",JSONArray(listOf("172.19.0.1/30","fdfe:dcba:9876::1/126"))).put("auto_route",true).put("strict_route",true).put("stack","mixed")
        val dns=JSONObject().put("servers",JSONArray().put(JSONObject().put("type","local").put("tag","bootstrap")).put(JSONObject().put("type","https").put("tag","remote").put("server","1.1.1.1").put("detour","proxy"))).put("final","remote")
        val route=JSONObject().put("auto_detect_interface",true).put("default_domain_resolver","bootstrap").put("rules",JSONArray().put(JSONObject().put("action","sniff")).put(JSONObject().put("protocol","dns").put("action","hijack-dns"))).put("final","proxy")
        return JSONObject().put("log",JSONObject().put("level","warn")).put("dns",dns).put("inbounds",JSONArray().put(tun)).put("outbounds",JSONArray().put(o)).put("route",route).toString(2)
    }
    private fun browser() {
        pulse?.cancel()
        val container=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; setBackgroundColor(navy); fitsSystemWindows=true }
        val bar=EditText(this).apply { hint="HTTPS URL or search"; setSingleLine(); setTextColor(SecureAppearance.foreground(this@PrivacyActivity)); setHintTextColor(muted) }
        val w=WebView(this); web=w
        w.settings.apply { javaScriptEnabled=true; domStorageEnabled=false; cacheMode=WebSettings.LOAD_NO_CACHE; mixedContentMode=WebSettings.MIXED_CONTENT_NEVER_ALLOW; allowFileAccess=false; allowContentAccess=false; setGeolocationEnabled(false); javaScriptCanOpenWindowsAutomatically=false }
        CookieManager.getInstance().setAcceptCookie(false); CookieManager.getInstance().setAcceptThirdPartyCookies(w,false)
        w.webViewClient=object:WebViewClient() { override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest)=request.url.scheme!="https" }
        w.webChromeClient=object:WebChromeClient() {
            override fun onPermissionRequest(request:PermissionRequest)=request.deny()
            override fun onGeolocationPermissionsShowPrompt(origin:String,callback:GeolocationPermissions.Callback)=callback.invoke(origin,false,false)
        }
        container.addView(text("Private session — not an anonymity guarantee",13f,mint))
        container.addView(bar)
        container.addView(Button(this).apply { text="Open HTTPS"; setOnClickListener {
            val s=bar.text.toString().trim()
            if(s.isNotEmpty()) {
                val url=if(s.startsWith("https://")) s else if(s.startsWith("http://")) "https://"+s.removePrefix("http://") else if(s.contains(".")&&!s.contains(" ")) "https://$s" else "https://duckduckgo.com/?q="+Uri.encode(s)
                w.loadUrl(url)
            }
        } })
        container.addView(Button(this).apply { text="Close & clear session"; setOnClickListener { closeBrowser(); dashboard() } })
        container.addView(w, LinearLayout.LayoutParams(-1,0,1f))
        setContentView(container)
    }
    private fun closeBrowser() {
        web?.let { w ->
            w.stopLoading(); w.clearHistory(); w.clearCache(true)
            CookieManager.getInstance().removeAllCookies(null); CookieManager.getInstance().flush()
            WebStorage.getInstance().deleteAllData()
            (w.parent as? android.view.ViewGroup)?.removeView(w)
            w.destroy()
        }
        web=null
    }
    override fun onDestroy() { pulse?.cancel(); closeBrowser(); super.onDestroy() }
}
