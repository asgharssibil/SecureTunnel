from pathlib import Path
import re, shutil, sys
root = Path(sys.argv[1])
overlay = Path(__file__).parent
app = root / "app"
base = app / "src/main/java/io/nekohasekai/sfa"
def replace(path, old, new):
    s = path.read_text()
    if old not in s:
        raise RuntimeError(f"Expected upstream anchor absent: {path} {old[:80]}")
    path.write_text(s.replace(old, new, 1))
gradle = app / "build.gradle.kts"
replace(gradle, 'applicationId = "io.nekohasekai.sfa"', 'applicationId = "com.securetunnel.vpn"')
replace(gradle, 'base.archivesName.set("SFA-${versionName}")', 'base.archivesName.set("SecureTunnel-${versionName}")')
replace(gradle, 'include("armeabi-v7a", "arm64-v8a", "x86", "x86_64")', 'include("arm64-v8a")')
replace(gradle, 'isUniversalApk = true', 'isUniversalApk = false')
manifest = app / "src/main/AndroidManifest.xml"
replace(manifest, 'android:allowBackup="true"', 'android:allowBackup="false"')
replace(manifest, '<activity\n            android:name=".compose.MainActivity"', '<activity android:name=".secure.PrivacyActivity" android:exported="false" android:theme="@android:style/Theme.Material.NoActionBar" />\n        <activity\n            android:name=".compose.MainActivity"')
strings = app / "src/main/res/values/strings.xml"
replace(strings, '>sing-box</string>', '>SecureTunnel</string>')
# Keep English fallback resources, remove only localized value directories.
for res in app.glob("src/*/res"):
    for d in res.glob("values-*"):
        if re.match(r"values-(?:[a-z]{2,3}(?:-r[A-Z]{2})?(?:-|$)|b\+)", d.name):
            shutil.rmtree(d)
main = base / "compose/MainActivity.kt"
replace(main, 'Theme {\n                    App()', 'Theme(dynamicColor = false) {\n                    App()')
replace(main, 'NavigationBar {\n                                bottomNavigationScreens', '''NavigationBar {
                                NavigationBarItem(
                                    icon = { Text("◈", fontWeight = FontWeight.Bold) },
                                    label = { Text("Privacy") },
                                    selected = false,
                                    onClick = { startActivity(Intent(this@MainActivity, io.nekohasekai.sfa.secure.PrivacyActivity::class.java)) },
                                )
                                bottomNavigationScreens''')
replace(main, 'val hasUpdate by UpdateState.hasUpdate\n                            railScreens', '''NavigationRailItem(
                                icon = { Text("◈", fontWeight = FontWeight.Bold) },
                                label = { Text("Privacy") },
                                selected = false,
                                onClick = { startActivity(Intent(this@MainActivity, io.nekohasekai.sfa.secure.PrivacyActivity::class.java)) },
                            )
                            val hasUpdate by UpdateState.hasUpdate
                            railScreens''')
replace(main, 'if (Settings.checkUpdateEnabled) {', 'if (false && Settings.checkUpdateEnabled) {')
handler = base / "compose/screen/configuration/ProfileImportHandler.kt"
replace(handler, 'private suspend fun importJsonConfiguration(', 'suspend fun importJsonConfiguration(')
theme = base / "compose/theme/Theme.kt"
replace(theme, 'primary = SingBoxPrimary,\n        secondary = SingBoxPrimaryLight,\n        tertiary = LogBlue,', 'primary = Color(0xFF61E6C0),\n        secondary = Color(0xFF9AB6FF),\n        tertiary = Color(0xFF8DD9FF),\n        background = Color(0xFF0B1220),\n        surface = Color(0xFF141E30),')
replace(theme, 'primary = SingBoxPrimary,\n        secondary = SingBoxPrimaryDark,\n        tertiary = LogBlue,', 'primary = Color(0xFF007D68),\n        secondary = Color(0xFF375BB0),\n        tertiary = Color(0xFF00658D),')
dest = base / "secure"
dest.mkdir(exist_ok=True)
shutil.copy2(overlay / "PrivacyActivity.kt", dest / "PrivacyActivity.kt")

# v0.3.0 subscription overlay
version = root / "version.properties"
version.write_text(re.sub(r"^VERSION_NAME=.*$", "VERSION_NAME=0.3.0", re.sub(r"^VERSION_CODE=.*$", "VERSION_CODE=753", version.read_text(), flags=re.M), flags=re.M))
replace(manifest, '<activity android:name=".secure.PrivacyActivity"', '<activity android:name=".secure.SubscriptionActivity" android:exported="false" android:theme="@style/AppTheme" />\n        <activity android:name=".secure.PrivacyActivity"')
# Expose subscription management in the existing navigation without removing native tabs.
s = main.read_text()
s = s.replace('label = { Text("Privacy") },', 'label = { Text("Subscriptions") },')
s = s.replace('io.nekohasekai.sfa.secure.PrivacyActivity::class.java', 'io.nekohasekai.sfa.secure.SubscriptionActivity::class.java')
main.write_text(s)
qr = base / "compose/screen/qrscan/QRScanViewModel.kt"
replace(qr, 'val uri = Uri.parse(value)\n            if (uri.scheme != "sing-box"', '''val uri = Uri.parse(value)
            if (uri.scheme in listOf("https", "http", "vless", "vmess", "trojan", "ss", "hysteria2", "hy2")) {
                _uiState.update { it.copy(result = QRScanResult.RemoteProfile(uri)) }
                return true
            }
            if (uri.scheme != "sing-box"''')
for name in ("SubscriptionActivity.kt", "SubscriptionCodec.kt", "SubscriptionStore.kt"):
    shutil.copy2(overlay / name, dest / name)

# QR payloads may contain credentials; keep the scanner's raw mode local to the subscription manager.
replace(qr, '        Log.d(TAG, "Scanned: ${rawValue.take(100)}...")', '        // Never log raw QR contents.')
replace(qr, '    private fun handleScanSuccess(rawValue: String) {', '''    var subscriptionTextMode = false
    private fun handleScanSuccess(rawValue: String) {
        if (subscriptionTextMode) {
            updateCropArea(null)
            imageAnalysis?.clearAnalyzer()
            _uiState.update { it.copy(result = QRScanResult.QRSData(rawValue.toByteArray(Charsets.UTF_8))) }
            return
        }''')
