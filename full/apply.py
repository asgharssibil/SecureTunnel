from pathlib import Path
import re, shutil, sys, json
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
release = json.loads((overlay / "release-version.json").read_text())
version.write_text(re.sub(r"^VERSION_NAME=.*$", "VERSION_NAME=" + release["versionName"], re.sub(r"^VERSION_CODE=.*$", "VERSION_CODE=" + str(release["versionCode"]), version.read_text(), flags=re.M), flags=re.M))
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

# v0.4: replace crowded Dashboard with a focused connection home, keep advanced view available.
shutil.copy2(overlay / "SecureHome.kt", dest / "SecureHome.kt")
replace(strings, '<string name="title_dashboard">Dashboard</string>', '<string name="title_dashboard">Home</string>')
replace(strings, '<string name="title_groups">Groups</string>', '<string name="title_groups">Proxies</string>')
s = main.read_text()
# The manager is now accessible from Home, not as a fifth cramped bottom tab.
s, n = re.subn(r'(?m)^\s*NavigationBarItem\(\n\s*icon = \{ Text\("◈", fontWeight = FontWeight.Bold\) \},\n\s*label = \{ Text\("Subscriptions"\) \},\n\s*selected = false,\n\s*onClick = \{ startActivity\(Intent\(this@MainActivity, io\.nekohasekai\.sfa\.secure\.SubscriptionActivity::class\.java\)\) \},\n\s*\)\n', '\n', s)
assert n == 1, "subscription nav anchor"
s, n = re.subn(r'(?m)^\s*NavigationRailItem\(\n\s*icon = \{ Text\("◈", fontWeight = FontWeight.Bold\) \},\n\s*label = \{ Text\("Subscriptions"\) \},\n\s*selected = false,\n\s*onClick = \{ startActivity\(Intent\(this@MainActivity, io\.nekohasekai\.sfa\.secure\.SubscriptionActivity::class\.java\)\) \},\n\s*\)\n', '\n', s)
assert n == 1, "subscription rail anchor"
main.write_text(s)
replace(main, 'val showStatusBar = isRemote || serviceRunning || currentServiceStatus == Status.Stopping', 'val secureHomeRoute = !isRemote && currentRootRoute == Screen.Dashboard.route && !isSubScreen\n                    val showStatusBar = !secureHomeRoute && (isRemote || serviceRunning || currentServiceStatus == Status.Stopping)')
replace(main, 'val showStartFab = !isRemote && !serviceRunning', 'val showStartFab = !secureHomeRoute && !isRemote && !serviceRunning')
replace(main, 'visible = !isRemote &&\n                                currentServiceStatus == Status.Stopped', 'visible = !secureHomeRoute && !isRemote &&\n                                currentServiceStatus == Status.Stopped')
dash = base / "compose/screen/dashboard/DashboardScreen.kt"
replace(dash, '    val remoteServers by rememberRemoteServers()', '''    var showAdvanced by remember { mutableStateOf(false) }
    if (!isRemote && !showAdvanced) {
        io.nekohasekai.sfa.secure.SecureHome(serviceStatus, viewModel, onAdvanced = { showAdvanced = true })
        return
    }
    val remoteServers by rememberRemoteServers()''')
replace(dash, 'title = { Text(stringResource(R.string.title_dashboard)) },', 'title = { Text(if (isRemote) "Remote dashboard" else "Advanced dashboard") },\n            navigationIcon = { if (!isRemote) androidx.compose.material3.TextButton(onClick = { showAdvanced = false }) { Text("Home") } },')
replace(dash, '    val sheetState = rememberModalBottomSheetState()', '''    if (!isRemote) androidx.activity.compose.BackHandler { showAdvanced = false }
    val sheetState = rememberModalBottomSheetState()''')
dashboard_vm = base / "compose/screen/dashboard/DashboardViewModel.kt"
replace(dashboard_vm, '    private fun loadProfiles() {', '    fun reloadSecureProfiles() = loadProfiles()\n\n    private fun loadProfiles() {')

# v0.5: mandatory in-app updates from the verified stable release channel.
shutil.copy2(overlay / "SecureUpdater.kt", dest / "SecureUpdater.kt")
replace(manifest, '<uses-permission android:name="android.permission.INTERNET" />', '<uses-permission android:name="android.permission.INTERNET" />\n    <uses-permission android:name="android.permission.REQUEST_INSTALL_PACKAGES" />')
replace(manifest, '        <provider\n            android:name="androidx.core.content.FileProvider"', '''        <provider
            android:name="io.nekohasekai.sfa.secure.UpdateFileProvider"
            android:authorities="${applicationId}.updates"
            android:exported="false"
            android:grantUriPermissions="true">
            <meta-data android:name="android.support.FILE_PROVIDER_PATHS" android:resource="@xml/secure_update_paths" />
        </provider>
        <provider
            android:name="androidx.core.content.FileProvider"''')
(app / "src/main/res/xml/secure_update_paths.xml").write_text('<paths xmlns:android="http://schemas.android.com/apk/res/android"><cache-path name="updates" path="secure-updates/" /></paths>')
replace(main, 'Theme(dynamicColor = false) {\n                    App()', 'Theme(dynamicColor = false) {\n                    io.nekohasekai.sfa.secure.SecureUpdateGate(this@MainActivity) { App() }')

# Sign the assembled variant externally, but never publish a debuggable application.
replace(gradle, '        debug {\n            if (getProps("KEYSTORE_PASS")', '        debug {\n            isDebuggable = false\n            if (getProps("KEYSTORE_PASS")')

# v0.6: direct Home shortcut to manual per-app VPN routing.
shutil.copy2(overlay / "SplitTunnelingScreen.kt", dest / "SplitTunnelingScreen.kt")
nav = base / "compose/navigation/Navigation.kt"
replace(nav, '        composable(\n            route = "settings/profile_override",', '''        composable(
            route = "settings/split_tunneling",
            enterTransition = slideInFromRight,
            exitTransition = slideOutToLeft,
            popEnterTransition = slideInFromLeft,
            popExitTransition = slideOutToRight,
        ) {
            io.nekohasekai.sfa.secure.SplitTunnelingScreen(
                onBack = { navController.navigateUp() },
                serviceStatus = serviceStatus,
            )
        }

        composable(
            route = "settings/profile_override",''')

# v0.7: energy policy applied to generated URL-test groups at runtime, preserving provider files.
shutil.copy2(overlay / "EnergyPolicy.kt", dest / "EnergyPolicy.kt")
shutil.copy2(overlay / "EnergyScreen.kt", dest / "EnergyScreen.kt")
box_service = base / "bg/BoxService.kt"
s = box_service.read_text()
old = "val content = File(profile.typed.path).readText()"
assert s.count(old) == 2, "energy policy service start/reload anchors"
s = s.replace(old, "val content = io.nekohasekai.sfa.secure.EnergyPolicy.tune(service, File(profile.typed.path).readText())")
box_service.write_text(s)

# v0.8: Home exit audit and authoritative VPN protection status via private service binder.
shutil.copy2(overlay / "HomePrivacy.kt", dest / "HomePrivacy.kt")
aidl = app / "src/main/aidl/io/nekohasekai/sfa/aidl/IService.aidl"
replace(aidl, "int getStatus();", "int getStatus();\\n  int getProtectionFlags();".replace("\\n","\n"))
binder = base / "bg/ServiceBinder.kt"
replace(binder, "class ServiceBinder(private val status: MutableLiveData<Status>)", "class ServiceBinder(private val status: MutableLiveData<Status>, private val protection: () -> Int = { -1 })")
replace(binder, "    override fun getStatus(): Int", "    override fun getProtectionFlags(): Int = protection()\n\n    override fun getStatus(): Int")
replace(box_service, "private val binder = ServiceBinder(status)", """private val binder = ServiceBinder(status) {
        val vpn = service as? android.net.VpnService
        if (android.os.Build.VERSION.SDK_INT >= 29 && vpn != null) {
            runCatching { (if (vpn.isAlwaysOn()) 1 else 0) or (if (vpn.isLockdownEnabled()) 2 else 0) }.getOrDefault(-1)
        } else -1
    }""")

# v0.8.1: persist actual pre-connect timezone from service, not a stale UI snapshot.
shutil.copy2(overlay / "TimezoneSession.kt", dest / "TimezoneSession.kt")
replace(box_service, "    private suspend fun startService() {\n        try {", """    private suspend fun startService() {
        try {
            if (service is android.net.VpnService) {
                runCatching { io.nekohasekai.sfa.secure.TimezoneSession.capture(service) }
            }""")
