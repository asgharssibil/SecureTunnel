package com.securetunnel.companion

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.TimeZone

class MainActivity : Activity() {
    private lateinit var report: TextView
    private lateinit var sfa: TextView
    @Volatile private var lastCountry = ""
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun addButton(root: LinearLayout, label: String, action: () -> Unit) {
        root.addView(Button(this).apply { text = label; setOnClickListener { action() } })
    }
    private fun openSettings(action: String) {
        try { startActivity(Intent(action)) } catch (e: Exception) {
            Toast.makeText(this, "این صفحه در گوشی شما موجود نیست", Toast.LENGTH_SHORT).show()
        }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(24), dp(16), dp(24))
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        root.addView(TextView(this).apply { text = "🛡️ SecureTunnel (همراه اندروید)"; textSize = 22f })
        root.addView(TextView(this).apply {
            text = "تونل VPN را برنامه‌ی sing-box (SFA) می‌سازد. این برنامه هماهنگی تنظیمات و نشانه‌های احتمالی نشتی را بررسی می‌کند؛ نتیجه تضمین امنیت نیست."
            setPadding(0, dp(6), 0, dp(12))
        })
        sfa = TextView(this)
        root.addView(sfa)
        addButton(root, "بررسی هماهنگی با کشور خروجی") {
            android.app.AlertDialog.Builder(this).setTitle("بررسی IP")
                .setMessage("این بررسی به ipinfo.io متصل می‌شود. در صورت نبود VPN یا خروج برنامه از VPN، ممکن است IP واقعی شما آشکار شود.")
                .setNegativeButton("لغو", null).setPositiveButton("ادامه") { _, _ -> runCheck() }.show()
        }
        addButton(root, "تست kill switch (نشتی بدون VPN)") {
            android.app.AlertDialog.Builder(this)
                .setTitle("هشدار حریم خصوصی")
                .setMessage("این آزمایش عمداً اتصال مستقیم به ipinfo.io را امتحان می‌کند؛ اگر مسدود نباشد، IP واقعی شما ممکن است برای آن سرویس آشکار شود. ادامه می‌دهید؟")
                .setNegativeButton("لغو", null)
                .setPositiveButton("ادامه") { _, _ -> runLeakTest() }.show()
        }
        addButton(root, "مرورگر خصوصی") {
            startActivity(Intent(this, BrowserActivity::class.java).putExtra("cc", lastCountry))
        }
        report = TextView(this).apply { setPadding(0, dp(12), 0, dp(12)); textSize = 15f }
        root.addView(report)
        root.addView(TextView(this).apply { text = "میانبر تنظیمات"; textSize = 18f })
        addButton(root, "تنظیمات VPN (Always-on و Block without VPN)") { openSettings(Settings.ACTION_VPN_SETTINGS) }
        addButton(root, "تاریخ و ساعت (منطقه‌ی زمانی)") { openSettings(Settings.ACTION_DATE_SETTINGS) }
        addButton(root, "زبان و منطقه") { openSettings(Settings.ACTION_LOCALE_SETTINGS) }
        addButton(root, "موقعیت مکانی") { openSettings(Settings.ACTION_LOCATION_SOURCE_SETTINGS) }
        addButton(root, "نصب sing-box (SFA)") {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=io.nekohasekai.sfa")))
            } catch (_: Exception) { Toast.makeText(this, "مرورگر یا فروشگاه در دسترس نیست", Toast.LENGTH_SHORT).show() }
        }
        setContentView(ScrollView(this).apply { addView(root) })
    }
    override fun onResume() {
        super.onResume()
        val installed = try { packageManager.getPackageInfo("io.nekohasekai.sfa", 0); true } catch (e: Exception) { false }
        sfa.text = if (installed) "✅ sing-box (SFA) نصب است" else "❌ sing-box (SFA) نصب نیست"
    }
    private fun show(text: String) = runOnUiThread { if (!isFinishing && !isDestroyed) report.text = text }
    private fun runCheck() {
        show("در حال بررسی…")
        Thread {
            try {
                val vpn = Checks.vpnActive(this)
                val e = Checks.exit()
                val sb = StringBuilder()
                sb.append(if (vpn) "✅ VPN فعال است\n" else "❌ VPN فعال نیست\n")
                if (e == null) {
                    sb.append("❌ اینترنت در دسترس نیست (یا ipinfo.io جواب نداد)\n")
                } else {
                    lastCountry = e.country
                    sb.append("🌍 IP خروجی: ${e.ip} (${e.country}، ${e.city})\n")
                    val now = System.currentTimeMillis()
                    val dev = TimeZone.getDefault()
                    if (e.tz in TimeZone.getAvailableIDs()) {
                        val same = dev.id == e.tz
                        val sameOffset = dev.getOffset(now) == TimeZone.getTimeZone(e.tz).getOffset(now)
                        sb.append(when {
                            same -> "✅ منطقه‌ی زمانی هماهنگ است (${e.tz})\n"
                            sameOffset -> "⚠️ ساعت هم‌اندازه است ولی نام فرق دارد (${dev.id} / ${e.tz})\n"
                            else -> "❌ منطقه‌ی زمانی گوشی ${dev.id} است، پیشنهاد ${e.tz}\n"
                        })
                    } else sb.append("⚠️ منطقه‌ی زمانی خروجی نامشخص است\n")
                    val loc = android.content.res.Resources.getSystem().configuration.locales[0]
                    val wantLang = Checks.expectedLanguage(e.country)
                    sb.append(when {
                        wantLang == null -> "⚠️ زبان پیشنهادی برای کشور خروجی نامشخص است\n"
                        loc.language == wantLang && loc.country.equals(e.country, true) -> "✅ زبان و منطقه با پیشنهاد هماهنگ است (${loc.toLanguageTag()})\n"
                        else -> "ℹ️ زبان/منطقه‌ی گوشی ${loc.toLanguageTag()} است؛ پیشنهاد $wantLang-${e.country} (تفاوت لزوماً نشتی نیست)\n"
                    })
                }
                sb.append(if (Checks.locationOn(this)) "ℹ️ خدمات موقعیت مکانی روشن است؛ مکان واقعی بررسی نشده است.\n"
                    else "ℹ️ خدمات موقعیت مکانی خاموش است؛ این وضعیت نشتی IP را رد نمی‌کند.\n")
                show(sb.toString())
            } catch (ex: Exception) { show("نتیجه نامشخص: ${ex.javaClass.simpleName}") }
        }.start()
    }
    private fun runLeakTest() {
        show("در حال تست…")
        Thread {
            try {
                if (!Checks.vpnActive(this)) { show("❌ VPN فعال نیست؛ اول sing-box را وصل کن."); return@Thread }
                val res = Checks.leakTest(this)
                val sb = StringBuilder()
                if (res.isEmpty()) sb.append("⚠️ شبکه‌ی غیر-VPN قابل آزمایش پیدا نشد؛ نتیجه نامشخص است.\n")
                for (r in res) {
                    sb.append(if (r.reachable) "⚠️ ${r.kind}: پاسخ اتصال مستقیم (${r.detail})؛ IP گزارش‌شده: ${r.ip.ifEmpty { "نامشخص" }} (${r.country})\n"
                        else "⚠️ ${r.kind}: اتصال آزمایشی ناموفق (${r.detail})؛ مسدود بودن قطعی نیست.\n")
                }
                if (res.any { it.reachable }) sb.append("\nدر تنظیمات VPN گزینه‌های Always-on VPN و Block connections without VPN را روشن کن و دوباره تست بزن.")
                sb.append("\nاین آزمون فقط یک مقصد HTTPS را بررسی می‌کند؛ وضعیت Lockdown، DNS و IPv6 را اثبات نمی‌کند.")
                show(sb.toString())
            } catch (ex: Exception) { show("نتیجه نامشخص: ${ex.javaClass.simpleName}") }
        }.start()
    }
}
