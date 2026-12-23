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

# v0.4: use the focused connection home for local VPN profiles.
shutil.copy2(overlay / "SecureHome.kt", dest / "SecureHome.kt")
for source in ("HomeState.kt", "HomeControls.kt"):
    shutil.copy2(overlay / source, dest / source)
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
replace(dash, '    val remoteServers by rememberRemoteServers()', '''    if (!isRemote) {
        io.nekohasekai.sfa.secure.SecureHome(serviceStatus, viewModel)
        return
    }
    val remoteServers by rememberRemoteServers()''')
replace(dash, 'title = { Text(stringResource(R.string.title_dashboard)) },', 'title = { Text("Remote dashboard") },')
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
shutil.copy2(overlay / "ExitProbe.kt", dest / "ExitProbe.kt")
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

# v0.9: a local drop-only TUN during an explicit Smart disconnect.
shutil.copy2(overlay / "SmartGuardPolicy.kt", dest / "SmartGuardPolicy.kt")
vpn_service = base / "bg/VPNService.kt"
replace(vpn_service, "    override fun onDestroy() {\n        service.onDestroy()", "    override fun onDestroy() {\n        closeSmartGuard()\n        service.onDestroy()")
replace(vpn_service, "    var systemProxyAvailable = false", """    @Volatile private var guardFd: android.os.ParcelFileDescriptor? = null
    val smartGuardHeld: Boolean get() = guardFd != null

    @Synchronized
    fun establishSmartGuard() {
        // Full IPv4/IPv6 coverage, no allowBypass and no forwarding.
        // Keep the previous TUN open until the replacement is established.
        val builder = Builder().setSession("SecureTunnel local guard")
            .setMtu(1280)
            .addAddress("10.254.254.1", 30)
            .addAddress("fdfe:dcba:9877::1", 126)
            .addRoute("0.0.0.0", 0)
            .addRoute("::", 0)
            .addDnsServer("10.254.254.2")
            .addDnsServer("fdfe:dcba:9877::2")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) builder.setMetered(false)
        if (Settings.perAppProxyEnabled) {
            val apps = Settings.getEffectivePerAppProxyList()
            val own = packageName
            if (Settings.getEffectivePerAppProxyMode() == Settings.PER_APP_PROXY_INCLUDE) {
                // Include self, so app-originated ordinary sockets are blocked too.
                for (name in apps + own) {
                    try { builder.addAllowedApplication(name) }
                    catch (_: NameNotFoundException) {}
                }
            } else {
                for (name in apps - own) {
                    try { builder.addDisallowedApplication(name) }
                    catch (_: NameNotFoundException) {}
                }
            }
        }
        val next = builder.establish() ?: error("Cannot establish local VPN guard")
        val previous = guardFd
        guardFd = next
        runCatching { previous?.close() }
        // No reader/forwarder: packets queued in this TUN are dropped; no traffic
        // is emitted by the guard. Excluded apps keep their ordinary network.
    }

    @Synchronized
    fun closeSmartGuard() {
        val old = guardFd
        guardFd = null
        runCatching { old?.close() }
    }

    var systemProxyAvailable = false""")
replace(box_service, "import java.io.File", """import java.io.File
import io.nekohasekai.sfa.secure.SmartGuardPolicy
import io.nekohasekai.sfa.secure.GuardMode
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock""")
replace(box_service, "    private val status = MutableLiveData(Status.Stopped)", """    private val engineLock = Mutex()
    @Volatile private var guardPaused = false
    private val status = MutableLiveData(Status.Stopped)""")
replace(box_service, "(if (vpn.isLockdownEnabled()) 2 else 0) }.getOrDefault(-1)", "(if (vpn.isLockdownEnabled()) 2 else 0) or (if (guardPaused && (service as? VPNService)?.smartGuardHeld == true && status.value == Status.Stopped) 4 else 0) }.getOrDefault(-1)")
replace(box_service, "                if (idle) {\n                    commandServer.pause()", "                if (guardPaused || status.value != Status.Started || !::commandServer.isInitialized) continue\n                if (idle) {\n                    commandServer.pause()")
replace(box_service, """                    Action.SERVICE_CLOSE -> {
                        stopService()
                    }""", """                    Action.SERVICE_CLOSE -> {
                        stopService()
                    }
                    SmartGuardPolicy.RELEASE -> {
                        releasePausedGuard()
                    }""")
replace(box_service, "    private suspend fun startService() {\n        try {", "    private suspend fun startService() = engineLock.withLock {\n        startServiceLocked()\n    }\n\n    private suspend fun startServiceLocked() {\n        try {")
replace(box_service, """            status.postValue(Status.Started)
            withContext(Dispatchers.Main) {""", """            (service as? VPNService)?.closeSmartGuard()
            guardPaused = false
            status.postValue(Status.Started)
            withContext(Dispatchers.Main) {""")
replace(box_service, "    suspend fun serviceReload0() {\n        val selectedProfileId", """    suspend fun serviceReload0() = engineLock.withLock {
        // Background subscription refresh cannot resume a paused connection.
        if (guardPaused || status.value != Status.Started) return@withLock
        serviceReloadLocked()
    }

    private suspend fun serviceReloadLocked() {
        val selectedProfileId""")
replace(box_service, """        if (::commandServer.isInitialized) {
            idleModeUpdates.trySend""", """        if (!guardPaused && status.value == Status.Started && ::commandServer.isInitialized) {
            idleModeUpdates.trySend""")
replace(box_service, """    private fun stopService() {
        if (status.value != Status.Started) return
        status.value = Status.Stopping
        if (receiverRegistered)""", """    private fun stopService(force: Boolean = false) {
        if (status.value != Status.Started) return
        status.value = Status.Stopping
        val vpn = service as? VPNService
        if (!force && vpn != null && SmartGuardPolicy.mode(service) == GuardMode.SMART) {
            GlobalScope.launch(Dispatchers.IO) {
                engineLock.withLock {
                    try {
                        vpn.establishSmartGuard()
                    } catch (e: Exception) {
                        // Do not tear down the current tunnel if the replacement fails.
                        withContext(Dispatchers.Main) {
                            status.value = Status.Started
                            binder.broadcast { it.onServiceAlert(Alert.CreateService.ordinal, "Local guard could not start; disconnect canceled.") }
                        }
                        return@withLock
                    }
                    guardPaused = true
                    closeEngineForGuard()
                    Settings.startedByUser = false
                    Settings.dataStore.flush()
                    withContext(Dispatchers.Main) {
                        notification.showGuard()
                        status.value = Status.Stopped
                    }
                }
            }
            return
        }
        if (receiverRegistered)""")
replace(box_service, """        GlobalScope.launch(Dispatchers.IO) {
            val pfd = fileDescriptor
            if (pfd != null)""", """        GlobalScope.launch(Dispatchers.IO) {
            engineLock.withLock {
            val pfd = fileDescriptor
            if (pfd != null)""")
replace(box_service, """                status.value = Status.Stopped
                service.stopSelf()
            }
        }
    }

    private fun closeService()""", """                status.value = Status.Stopped
                service.stopSelf()
            }
            }
        }
    }

    private suspend fun closeEngineForGuard() {
        val pfd = fileDescriptor
        fileDescriptor = null
        runCatching { pfd?.close() }
        runCatching { DefaultNetworkMonitor.stop() }
        if (::commandServer.isInitialized) {
            runCatching { closeService() }
            runCatching { commandServer.close() }
        }
    }

    private fun releasePausedGuard() {
        if (!guardPaused || status.value != Status.Stopped) return
        (service as? VPNService)?.closeSmartGuard()
        guardPaused = false
        if (receiverRegistered) {
            service.unregisterReceiver(receiver)
            receiverRegistered = false
        }
        notification.close()
        service.stopSelf()
    }

    private fun closeService()""")
# If a reconnect fails, recreate the drop tunnel before closing the failed native engine.
replace(box_service, """    private suspend fun stopAndAlert(type: Alert, message: String? = null) {
        Settings.startedByUser = false""", """    private suspend fun stopAndAlert(type: Alert, message: String? = null) {
        val vpn = service as? VPNService
        if (vpn != null && SmartGuardPolicy.mode(service) == GuardMode.SMART) {
            if (runCatching { vpn.establishSmartGuard() }.isSuccess) {
                guardPaused = true
                closeEngineForGuard()
                Settings.startedByUser = false
                Settings.dataStore.flush()
                withContext(Dispatchers.Main) {
                    notification.showGuard()
                    binder.broadcast { callback -> callback.onServiceAlert(type.ordinal, message) }
                    status.value = Status.Stopped
                }
                return
            }
        }
        vpn?.closeSmartGuard()
        guardPaused = false
        Settings.startedByUser = false""")
replace(box_service, "                    addAction(Action.SERVICE_CLOSE)", "                    addAction(Action.SERVICE_CLOSE)\n                    addAction(SmartGuardPolicy.RELEASE)")
replace(box_service, """    internal fun onRevoke() {
        stopService()
    }""", """    internal fun onRevoke() {
        if (guardPaused && status.value == Status.Stopped) releasePausedGuard()
        else stopService(force = true)
    }""")
# Prevent retained guard state from swallowing normal reconnect start. Status remains Stopped
# with a foreground service while paused. Android starts it via the existing request flow.
notifier = base / "bg/ServiceNotification.kt"
replace(notifier, "    suspend fun start() {", """    fun showGuard() {
        commandClient.disconnect()
        if (receiverRegistered) {
            service.unregisterReceiver(this)
            receiverRegistered = false
        }
        val guardNotification = NotificationCompat.Builder(service, notificationChannel)
            .setShowWhen(false).setOngoing(true).setOnlyAlertOnce(true)
            .setSmallIcon(R.drawable.ic_menu)
            .setContentTitle("SecureTunnel — Smart guard")
            .setContentText("VPN server disconnected; local blocking active")
            .setContentIntent(PendingIntent.getActivity(service, 0,
                Intent(service, MainActivity::class.java).setFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT), flags))
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW).build()
        service.startForeground(notificationId, guardNotification)
    }

    suspend fun start() {""")

# v0.10: quick routing reads actual Android builder package lists rather than guessing.
for name in ("QuickRouting.kt", "ChromeRouteTile.kt", "LeakMonitorActivity.kt"):
    shutil.copy2(overlay / name, dest / name)
replace(aidl, "int getProtectionFlags();", "int getProtectionFlags();\n  int getAppliedAppRoute(String packageName);")
replace(binder, "private val protection: () -> Int = { -1 })", "private val protection: () -> Int = { -1 }, private val appRoute: (String) -> Int = { -1 })")
replace(binder, "    override fun getProtectionFlags(): Int", "    override fun getAppliedAppRoute(packageName: String): Int = appRoute(packageName)\n\n    override fun getProtectionFlags(): Int")
s = box_service.read_text()
old = """    private val binder = ServiceBinder(status) {
        val vpn = service as? android.net.VpnService"""
new = """    private val binder = ServiceBinder(status, protection = {
        val vpn = service as? android.net.VpnService"""
assert old in s
s = s.replace(old,new,1)
old = """        } else -1
    }
    private val notification"""
new = """        } else -1
    }, appRoute = { pkg ->
        if (status.value == Status.Started && !guardPaused) (service as? VPNService)?.appliedRoute(pkg) ?: -1 else -1
    })
    private val notification"""
assert old in s
box_service.write_text(s.replace(old,new,1))
replace(vpn_service, "    var systemProxyAvailable = false", """    private data class AppRouteSnapshot(val allowed:Set<String>,val excluded:Set<String>,val autoRoute:Boolean)
    @Volatile private var routeSnapshot: AppRouteSnapshot? = null
    fun appliedRoute(pkg:String):Int {
        val s=routeSnapshot ?: return -1
        if (!s.autoRoute) return -1
        return if (s.allowed.isNotEmpty()) { if(pkg in s.allowed) 1 else 0 }
        else if(pkg in s.excluded) 0 else 1
    }

    var systemProxyAvailable = false""")
replace(vpn_service, "        if (options.autoRoute) {", """        val appliedAllowed = mutableSetOf<String>()
        val appliedExcluded = mutableSetOf<String>()
        if (options.autoRoute) {""")
replace(vpn_service, "                        builder.addAllowedApplication(nextPackage)", "                        builder.addAllowedApplication(nextPackage)\n                        appliedAllowed.add(nextPackage)")
replace(vpn_service, "                        builder.addDisallowedApplication(nextPackage)", "                        builder.addDisallowedApplication(nextPackage)\n                        appliedExcluded.add(nextPackage)")
replace(vpn_service, "        service.fileDescriptor = pfd\n        return pfd.fd", "        service.fileDescriptor = pfd\n        routeSnapshot = AppRouteSnapshot(appliedAllowed.toSet(), appliedExcluded.toSet(), options.autoRoute)\n        return pfd.fd")
replace(manifest, "        <service\n            android:name=\".bg.TileService\"", """        <activity android:name=".secure.LeakMonitorActivity" android:exported="false" android:theme="@android:style/Theme.Material.NoActionBar" />
        <service android:name=".secure.ChromeRouteTile" android:exported="true" android:label="Chrome route"
            android:icon="@drawable/ic_menu" android:permission="android.permission.BIND_QUICK_SETTINGS_TILE" tools:targetApi="n">
            <intent-filter><action android:name="android.service.quicksettings.action.QS_TILE" /></intent-filter>
            <meta-data android:name="android.service.quicksettings.TOGGLEABLE_TILE" android:value="true" />
        </service>
        <service
            android:name=".bg.TileService" """.rstrip())
replace(manifest, '<uses-permission android:name="android.permission.INTERNET" />', '<uses-permission android:name="android.permission.INTERNET" />\n    <uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />')


# v0.12 unified brand, persisted appearance preference and native client importer.
for name in ("SecureAppearance.kt","WireConfig.kt"):
    shutil.copy2(overlay / name, dest / name)
replace(theme, "darkTheme: Boolean = isSystemInDarkTheme(),", "darkTheme: Boolean = io.nekohasekai.sfa.secure.SecureAppearance.dark(),")
settings_screen = base / "compose/screen/settings/AppSettingsScreen.kt"
replace(settings_screen, "        // Info Card\n", "        io.nekohasekai.sfa.secure.SecureAppearance.Setting()\n        // Info Card\n")
# Preserve upstream screen settings and update the app's branding references.
import subprocess
subprocess.run([sys.executable,str(overlay / "brand_icons.py"),str(app / "src/main/res")],check=True)
replace(manifest, 'android:icon="@mipmap/ic_launcher"\n        android:label=', 'android:icon="@mipmap/ic_launcher"\n        android:roundIcon="@mipmap/ic_launcher_round"\n        android:label=')


# v0.12.2: distinguish the selected database profile from the actual loaded engine.
replace(aidl, "int getAppliedAppRoute(String packageName);", "int getAppliedAppRoute(String packageName);\n  long getActiveProfileId();")
replace(binder, "private val appRoute: (String) -> Int = { -1 })", "private val appRoute: (String) -> Int = { -1 }, private val activeProfile: () -> Long = { -1L })")
replace(binder, "    override fun getAppliedAppRoute(packageName: String): Int", "    override fun getActiveProfileId(): Long = activeProfile()\n\n    override fun getAppliedAppRoute(packageName: String): Int")
replace(box_service, "    private val engineLock = Mutex()", "    @Volatile private var loadedProfileId = -1L\n    private val engineLock = Mutex()")
replace(box_service, """    })
    private val notification""", """    }, activeProfile = {
        if (status.value == Status.Started && !guardPaused) loadedProfileId else -1L
    })
    private val notification""")
replace(box_service, """            guardPaused = false
            status.postValue(Status.Started)""", """            guardPaused = false
            loadedProfileId = selectedProfileId
            status.postValue(Status.Started)""")
replace(box_service, """    private suspend fun serviceReloadLocked() {
        val selectedProfileId""", """    private suspend fun serviceReloadLocked() {
        loadedProfileId = -1L
        val selectedProfileId""")
replace(box_service, """    }

    override fun getSystemProxyStatus(): SystemProxyStatus?""", """        loadedProfileId = selectedProfileId
        status.postValue(Status.Started)
        withContext(Dispatchers.Main) {
            notification.show(lastProfileName, R.string.status_started)
        }
    }

    override fun getSystemProxyStatus(): SystemProxyStatus?""")
replace(box_service, """    override fun serviceStop() {
        notification.close()""", """    override fun serviceStop() {
        loadedProfileId = -1L
        notification.close()""")
replace(box_service, """    private suspend fun stopAndAlert(type: Alert, message: String? = null) {
        val vpn""", """    private suspend fun stopAndAlert(type: Alert, message: String? = null) {
        loadedProfileId = -1L
        val vpn""")
replace(box_service, """        status.value = Status.Stopping
        val vpn""", """        loadedProfileId = -1L
        status.value = Status.Stopping
        val vpn""")


# v0.12.3: real handshake status and explicit hand-off to a different VPN.
replace(aidl, "long getActiveProfileId();", "long getActiveProfileId();\n  String getAmneziaHealth();")
replace(binder, "private val activeProfile: () -> Long = { -1L })", "private val activeProfile: () -> Long = { -1L }, private val amneziaHealth: () -> String = { \"{}\" })")
replace(binder, "    override fun getActiveProfileId(): Long", "    override fun getAmneziaHealth(): String = amneziaHealth()\n\n    override fun getActiveProfileId(): Long")
replace(box_service, """        if (status.value == Status.Started && !guardPaused) loadedProfileId else -1L
    })""", """        if (status.value == Status.Started && !guardPaused) loadedProfileId else -1L
    }, amneziaHealth = {
        if (status.value == Status.Started && loadedProfileId >= 0L && !guardPaused) runCatching { Libbox.secureAmneziaHealth() }.getOrDefault("{}") else "{}"
    })""")
replace(box_service, "                    SmartGuardPolicy.RELEASE -> {", """                    SmartGuardPolicy.HANDOFF -> {
                        if (guardPaused && status.value == Status.Stopped) releasePausedGuard()
                        else if (status.value == Status.Started) stopService(force = true)
                    }
                    SmartGuardPolicy.RELEASE -> {""")
replace(box_service, "                    addAction(SmartGuardPolicy.RELEASE)", "                    addAction(SmartGuardPolicy.RELEASE)\n                    addAction(SmartGuardPolicy.HANDOFF)")
# Older imported IPv4-only generated configs receive the same DNS-family repair on reload/start.
s = box_service.read_text()
old = "val content = io.nekohasekai.sfa.secure.EnergyPolicy.tune(service, File(profile.typed.path).readText())"
assert s.count(old) == 2, "runtime DNS policy start/reload anchors"
s = s.replace(old, "val content = io.nekohasekai.sfa.secure.EnergyPolicy.tune(service, io.nekohasekai.sfa.secure.WireConfig.runtimeConfig(File(profile.typed.path).readText()))")
box_service.write_text(s)

# Prevent the importer from changing the selected profile before the native service has reloaded.
replace(handler, 'suspend fun importJsonConfiguration(jsonContent: String, profileName: String): ImportResult', 'suspend fun importJsonConfiguration(jsonContent: String, profileName: String, andSelect: Boolean = true): ImportResult')
s = handler.read_text()
start = s.index("suspend fun importJsonConfiguration(")
before, after = s[:start], s[start:]
assert "ProfileManager.create(profile, andSelect = true)" in after
handler.write_text(before + after.replace("ProfileManager.create(profile, andSelect = true)", "ProfileManager.create(profile, andSelect = andSelect)", 1))


# v0.12.4: direct full-tunnel native engine, sharing the existing VPN service.
shutil.copy2(overlay / "SecureDirectPlan.kt", dest / "SecureDirectPlan.kt")
replace(vpn_service, "    override fun openTun(options: TunOptions): Int {", """    fun openSecureDirect(plan: io.nekohasekai.sfa.secure.SecureDirectPlan): android.os.ParcelFileDescriptor {
        if (prepare(this) != null) error("VPN permission missing")
        val builder = Builder().setSession("SecureTunnel Native Direct").setMtu(plan.mtu)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) builder.setMetered(false)
        // Native Direct does not permit arbitrary app socket bypass.
        // Explicit per-app routing remains under the user's control.
        for (address in plan.addresses) builder.addAddress(address.substringBeforeLast('/'), address.substringAfterLast('/').toInt())
        builder.addRoute("0.0.0.0", 0)
        // Android blocks an unconfigured address family by default. Never allow
        // unsupported IPv6 to fall through to the physical network.
        if (plan.ipv6) builder.addRoute("::", 0)
        for (dns in plan.dns) builder.addDnsServer(dns)
        val allowed = mutableSetOf<String>()
        val excluded = mutableSetOf<String>()
        if (io.nekohasekai.sfa.vendor.Vendor.isPerAppProxyAvailable() && Settings.perAppProxyEnabled) {
            val apps = Settings.getEffectivePerAppProxyList()
            if (Settings.getEffectivePerAppProxyMode() == Settings.PER_APP_PROXY_INCLUDE) {
                for (pkg in apps + packageName) try { builder.addAllowedApplication(pkg); allowed.add(pkg) } catch (_: NameNotFoundException) {}
            } else {
                for (pkg in apps - packageName) try { builder.addDisallowedApplication(pkg); excluded.add(pkg) } catch (_: NameNotFoundException) {}
            }
        }
        val fd = builder.establish() ?: error("Android could not establish native TUN")
        routeSnapshot = AppRouteSnapshot(allowed.toSet(), excluded.toSet(), true)
        systemProxyAvailable = false
        systemProxyEnabled = false
        return fd
    }

    override fun openTun(options: TunOptions): Int {""")
replace(box_service, "    @Volatile private var loadedProfileId = -1L", "    @Volatile private var loadedProfileId = -1L\n    @Volatile private var directMode = false\n    @Volatile private var directReason = \"Not evaluated\"\n    @Volatile private var vpnRevoked = false")
replace(box_service, 'runCatching { Libbox.secureAmneziaHealth() }.getOrDefault("{}")', 'runCatching { org.json.JSONObject(if (directMode) Libbox.secureDirectHealth() else Libbox.secureAmneziaHealth()).put("_engine", org.json.JSONObject().put("reason", directReason)).toString() }.getOrDefault("{}")')
# The two normal start/reload call sites retain their existing override options.
s=box_service.read_text()
assert s.count("commandServer.startOrReloadService(")==2
box_service.write_text(s.replace("commandServer.startOrReloadService(","startSecureEngine("))
replace(box_service, "    private fun closeService() {", """    private suspend fun startSecureEngine(content: String, options: OverrideOptions) {
        val vpn = service as? VPNService
        // systemProxyEnabled is a preference, default true, not proof of an
        // actual HTTP proxy. The plan itself rejects an HTTP proxy inbound.
        val evaluation = if (vpn == null) null to "VPN service required"
            else if (Settings.autoRedirect) null to "Auto Redirect requires compatibility routing"
            else io.nekohasekai.sfa.secure.SecureDirectPlan.evaluate(content)
        val plan = evaluation.first
        directReason = evaluation.second
        val endpoint = plan?.let { io.nekohasekai.sfa.secure.SecureEndpointResolver.resolve(service, it.endpointHost) }
        if (plan != null && endpoint == null) directReason = "Peer DNS resolution failed on physical network; using compatibility routing"
        val previous = fileDescriptor
        // Smart mode: install the existing drop-only replacement before
        // closing either engine. Preserve its per-app routing policy.
        val switchingGuard = vpn != null && previous != null &&
            (directMode || (plan != null && endpoint != null)) &&
            SmartGuardPolicy.mode(service) == GuardMode.SMART
        if (switchingGuard) vpn!!.establishSmartGuard()
        try {
            // Keep the original Android FD until a replacement is established.
            // No direct Internet fallback is installed on a native failure.
            if (directMode) {
                Libbox.secureDirectStop()
                directMode = false
            }
            if (plan != null && endpoint != null && vpn != null) {
                commandServer.closeService()
                notification.stopDynamic()
                val fd = vpn.openSecureDirect(plan)
                fileDescriptor = fd
                Libbox.secureDirectStart(fd.fd, plan.resolvedUapi(endpoint), plan.tag, object : io.nekohasekai.libbox.SecureSocketProtector {
                    override fun protectSocket(fd: Int): Boolean = vpn.protect(fd)
                })
                directMode = true
                directReason = "Native Direct active"
            } else {
                commandServer.startOrReloadService(content, options)
            }
            // The replacement is established; only now release our temporary
            // drop FD. On failure the existing stopAndAlert policy owns cleanup.
            if (switchingGuard) vpn?.closeSmartGuard()
        } finally {
            if (previous != null && previous !== fileDescriptor) runCatching { previous.close() }
        }
    }

    private fun closeService() {
        runCatching { Libbox.secureDirectStop() }
        directMode = false""")
replace(box_service, "            notification.start()", "            if (!directMode) notification.start()")
replace(box_service, '        loadedProfileId = selectedProfileId\n        status.postValue(Status.Started)\n        withContext(Dispatchers.Main) {\n            notification.show(lastProfileName, R.string.status_started)\n        }', '        loadedProfileId = selectedProfileId\n        status.postValue(Status.Started)\n        withContext(Dispatchers.Main) {\n            notification.show(lastProfileName, R.string.status_started)\n        }\n        if (!directMode) notification.start()')
replace(box_service, "    internal fun onRevoke() {\n        if (guardPaused", "    internal fun onRevoke() {\n        vpnRevoked = true\n        loadedProfileId = -1L\n        if (guardPaused")
replace(box_service, "        if (vpn != null && SmartGuardPolicy.mode(service) == GuardMode.SMART)", "        if (!vpnRevoked && vpn != null && SmartGuardPolicy.mode(service) == GuardMode.SMART)")
replace(box_service, "        status.value = Status.Starting\n        notification.show", "        vpnRevoked = false\n        status.value = Status.Starting\n        notification.show")
replace(box_service, "            guardPaused = false\n            loadedProfileId = selectedProfileId", "            if (vpnRevoked) {\n                stopAndAlert(Alert.CreateService, \"VPN permission revoked\")\n                return\n            }\n            guardPaused = false\n            loadedProfileId = selectedProfileId")
# Keep notification lifecycle independent of the sing-box status stream.
replace(notifier, "    suspend fun start() {\n        if (Settings.dynamicNotification", "    fun stopDynamic() {\n        commandClient.disconnect()\n        if (receiverRegistered) {\n            service.unregisterReceiver(this)\n            receiverRegistered = false\n        }\n    }\n\n    suspend fun start() {\n        if (receiverRegistered) return\n        if (Settings.dynamicNotification")
# Physical network changes re-open and re-protect native sockets.
monitor = base / "bg/DefaultNetworkMonitor.kt"
replace(monitor, "import java.net.NetworkInterface", "import java.net.NetworkInterface\nimport kotlinx.coroutines.CoroutineScope\nimport kotlinx.coroutines.Dispatchers\nimport kotlinx.coroutines.launch")
replace(monitor, "            defaultNetwork = it\n            checkDefaultInterfaceUpdate(it)", """            val changed = defaultNetwork != it
            defaultNetwork = it
            checkDefaultInterfaceUpdate(it)
            if (changed) CoroutineScope(Dispatchers.IO).launch {
                runCatching { io.nekohasekai.libbox.Libbox.secureDirectRebind() }
            }""")

# v0.12.5: bounded VPN-only startup probe, independent of automatic server ranking.
shutil.copy2(overlay / "SecureConnectionProbe.kt", dest / "SecureConnectionProbe.kt")

# v0.12.6: resolve peer hostname on an explicitly selected physical network.
shutil.copy2(overlay / "SecureEndpointResolver.kt", dest / "SecureEndpointResolver.kt")


# v0.12.9: engine-independent local reload and explicit stream generation.
replace(aidl, "String getAmneziaHealth();", "String getAmneziaHealth();\n  boolean reloadSelectedProfile(long expectedProfileId);")
replace(binder, 'private val amneziaHealth: () -> String = { "{}" })', 'private val amneziaHealth: () -> String = { "{}" }, private val reloadProfile: (Long) -> Boolean = { false })')
replace(binder, "    override fun getAmneziaHealth(): String", "    override fun reloadSelectedProfile(expectedProfileId: Long): Boolean = reloadProfile(expectedProfileId)\n\n    override fun getAmneziaHealth(): String")
replace(box_service, "    @Volatile private var loadedProfileId = -1L", "    @Volatile private var engineGeneration = 0L\n    @Volatile private var loadedProfileId = -1L")
replace(box_service, '.put("reason", directReason)).toString()', '.put("reason", directReason).put("generation", engineGeneration).put("direct", directMode)).toString()')
replace(box_service, """    })
    private val notification""", """    }, reloadProfile = { expected ->
        runBlocking(Dispatchers.IO) { serviceReload0(expected) }
    })
    private val notification""")
replace(box_service, """    suspend fun serviceReload0() = engineLock.withLock {
        // Background subscription refresh cannot resume a paused connection.
        if (guardPaused || status.value != Status.Started) return@withLock
        serviceReloadLocked()
    }""", """    suspend fun serviceReload0(expectedProfileId: Long = Settings.selectedProfile): Boolean = engineLock.withLock {
        // One service-owned transaction for both engines. Reject stale queued
        // requests and never wake a stopped or intentionally guarded VPN.
        if (guardPaused || vpnRevoked || status.value != Status.Started ||
            expectedProfileId < 0L || expectedProfileId != Settings.selectedProfile) return@withLock false
        loadedProfileId = -1L
        withContext(Dispatchers.Main) {
            status.value = Status.Starting
            notification.stopDynamic()
            notification.show(lastProfileName, R.string.status_starting)
        }
        try {
            serviceReloadLocked()
            !vpnRevoked && status.value == Status.Started && loadedProfileId == expectedProfileId
        } catch (_: Exception) {
            stopAndAlert(Alert.CreateService, "Engine reload failed")
            false
        }
    }""")
replace(box_service, """            loadedProfileId = selectedProfileId
            status.postValue(Status.Started)
            withContext(Dispatchers.Main) {
                notification.show(lastProfileName, R.string.status_started)
            }""", """            engineGeneration = android.os.SystemClock.elapsedRealtimeNanos()
            loadedProfileId = selectedProfileId
            withContext(Dispatchers.Main) {
                status.value = Status.Started
                notification.show(lastProfileName, R.string.status_started)
            }""")
replace(box_service, """        loadedProfileId = selectedProfileId
        status.postValue(Status.Started)
        withContext(Dispatchers.Main) {
            notification.show(lastProfileName, R.string.status_started)
        }
        if (!directMode) notification.start()""", """        if (vpnRevoked) {
            stopAndAlert(Alert.CreateService, "VPN permission revoked")
            return
        }
        engineGeneration = android.os.SystemClock.elapsedRealtimeNanos()
        loadedProfileId = selectedProfileId
        withContext(Dispatchers.Main) {
            status.value = Status.Started
            notification.show(lastProfileName, R.string.status_started)
        }
        if (!directMode) notification.start()""")
replace(box_service, """        val previous = fileDescriptor
        // Smart mode:""", """        val previous = fileDescriptor
        val leavingDirect = directMode
        // Smart mode:""")
replace(box_service, """            // The replacement is established; only now release our temporary""", """            // A Native Direct -> sing-box handover must establish a new
            // Android TUN, not reuse the stopped native engine's descriptor.
            if (leavingDirect && !directMode) {
                check(fileDescriptor != null && fileDescriptor !== previous) { "New VPN TUN not established" }
            }
            check(!vpnRevoked) { "VPN permission revoked" }
            // The replacement is established; only now release our temporary""")
# Rebuild the local command subscriptions whenever the actual engine changes.
# Native Direct has no sing-box instance, so do not subscribe to IDLE streams.
dashboard_vm = base / "compose/screen/dashboard/DashboardViewModel.kt"
replace(dashboard_vm, "    private val _serviceStatus = MutableStateFlow(Status.Stopped)", """    private data class SecureEngineSession(val generation: Long = 0L, val direct: Boolean = false)
    private val secureEngineSession = MutableStateFlow(SecureEngineSession())
    fun updateSecureEngine(generation: Long, direct: Boolean) {
        secureEngineSession.value = SecureEngineSession(generation, direct)
    }

    private val _serviceStatus = MutableStateFlow(Status.Stopped)""")
replace(dashboard_vm, """                _serviceStatus,
            ) { foreground, remoteServer, remoteConnected, status ->
                SessionTarget(
                    connect = foreground &&
                        if (remoteServer != null) remoteConnected else status == Status.Started,
                    remoteServerId = remoteServer?.id,
                )""", """                _serviceStatus,
                secureEngineSession,
            ) { foreground, remoteServer, remoteConnected, status, engine ->
                SessionTarget(
                    connect = foreground &&
                        if (remoteServer != null) remoteConnected else status == Status.Started && !engine.direct,
                    remoteServerId = remoteServer?.id,
                    engineGeneration = if (remoteServer == null) engine.generation else 0L,
                )""")
replace(dashboard_vm, "private data class SessionTarget(val connect: Boolean, val remoteServerId: Long?)", "private data class SessionTarget(val connect: Boolean, val remoteServerId: Long?, val engineGeneration: Long)")
replace(dashboard_vm, """                val profile = ProfileManager.get(profileId) ?: return@launch

                Settings.selectedProfile = profileId
                applySelectedProfile()""", """                ProfileManager.get(profileId) ?: return@launch
                if (Settings.serviceMode == Settings.detectServiceMode()) {
                    io.nekohasekai.sfa.secure.SubscriptionStore(io.nekohasekai.sfa.Application.application).selectProfile(profileId)
                } else {
                    Settings.selectedProfile = profileId
                    applySelectedProfile()
                }""")
# Flush cached lists on every connection epoch, not just process restart.
command_client = base / "utils/CommandClient.kt"
replace(command_client, """    private var cachedGroups: MutableList<OutboundGroup>? = null
    private var cachedOutbounds:""", """    @Volatile private var cachedGroups: MutableList<OutboundGroup>? = null
    @Volatile private var cachedOutbounds:""")
replace(command_client, """            epoch = ++connectionEpoch
            previousClient = commandClient""", """            epoch = ++connectionEpoch
            cachedGroups = null
            cachedOutbounds = null
            previousClient = commandClient""")
replace(command_client, """            connectionEpoch++
            client = commandClient""", """            connectionEpoch++
            cachedGroups = null
            cachedOutbounds = null
            client = commandClient""")
replace(command_client, """            cachedGroups = groups
            getAllHandlers().forEach { it.updateGroups(groups) }""", """            synchronized(access) {
                if (epoch != connectionEpoch) return
                cachedGroups = groups
            }
            getAllHandlers().forEach { if (isActiveEpoch(epoch)) it.updateGroups(groups) }""")
replace(command_client, """            cachedOutbounds = outbounds
            getAllHandlers().forEach { it.updateOutbounds(outbounds) }""", """            synchronized(access) {
                if (epoch != connectionEpoch) return
                cachedOutbounds = outbounds
            }
            getAllHandlers().forEach { if (isActiveEpoch(epoch)) it.updateOutbounds(outbounds) }""")
groups_vm = base / "compose/screen/dashboard/groups/GroupsViewModel.kt"
replace(groups_vm, "    private var lastServiceStatus: Status = Status.Stopped", "    private var lastServiceStatus: Status = Status.Stopped\n    private val groupSequence = java.util.concurrent.atomic.AtomicLong()")
replace(groups_vm, """    override fun onDisconnected() {
        viewModelScope.launch(Dispatchers.Main) {""", """    override fun onDisconnected() {
        val sequence = groupSequence.incrementAndGet()
        viewModelScope.launch(Dispatchers.Main) {
            if (sequence != groupSequence.get()) return@launch""")
replace(groups_vm, """    override fun updateGroups(newGroups: MutableList<OutboundGroup>) {
        viewModelScope.launch(Dispatchers.Default) {""", """    override fun updateGroups(newGroups: MutableList<OutboundGroup>) {
        val sequence = groupSequence.incrementAndGet()
        viewModelScope.launch(Dispatchers.Default) {""")
replace(groups_vm, """            withContext(Dispatchers.Main) {
                updateState {
                    val initialExpandedGroups""", """            withContext(Dispatchers.Main) {
                if (sequence != groupSequence.get()) return@withContext
                updateState {
                    val initialExpandedGroups""")


# v0.12.10: auxiliary RPC subscriptions belong only to a compatible engine.
# MainActivity remains responsible for the lifetime of the four status streams.
s = main.read_text()
start = s.index("        val statusTargetActive = remoteServer != null || currentServiceStatus == Status.Started")
end = s.index("        val showGroupsInNav", start)
s = s[:start] + """        val subscribeStatus: (Long?) -> Unit = { generation ->
            tailscaleStatusViewModel.subscribe(generation)
            usbIPStatusViewModel?.subscribe(generation)
            openConnectStatusViewModel?.subscribe(generation)
            openVPNStatusViewModel?.subscribe(generation)
        }
        val cancelStatus = {
            tailscaleStatusViewModel.cancel()
            usbIPStatusViewModel?.cancel()
            openConnectStatusViewModel?.cancel()
            openVPNStatusViewModel?.cancel()
        }
        LaunchedEffect(
            remoteServer?.id,
            currentServiceStatus,
            usbIPStatusViewModel,
            openConnectStatusViewModel,
            openVPNStatusViewModel,
        ) {
            cancelStatus()
            if (remoteServer != null) {
                // Preserve upstream remote-control behavior.
                subscribeStatus(null)
                return@LaunchedEffect
            }
            if (currentServiceStatus != Status.Started) return@LaunchedEffect
            var subscribedGeneration: Long? = null
            // A fast reload can coalesce Started -> Starting -> Started.
            // Observe the actual service generation, not merely UI status.
            while (currentServiceStatus == Status.Started && remoteServer == null) {
                val generation = io.nekohasekai.sfa.secure.QuickRouting.compatibleEngineGeneration(this@MainActivity)
                if (generation != subscribedGeneration) {
                    cancelStatus()
                    subscribedGeneration = generation
                    if (generation != null) subscribeStatus(generation)
                }
                delay(1000)
            }
        }
""" + s[end:]
main.write_text(s)

# Status callbacks from an old session must never mutate or alert a new one.
stream = base / "utils/StreamSubscription.kt"
replace(stream, "    fun open(): Long = synchronized(access) {", "    fun isCurrent(token: Long): Boolean = synchronized(access) { generation == token }\n\n    fun open(): Long = synchronized(access) {")

for name, folder, field, minimum in (
    ("Tailscale", "tools", "endpoints", None),
    ("USBIP", "usbip", "servers", "MIN_API_VERSION_USBIP"),
    ("OpenConnect", "tools", "endpoints", "MIN_API_VERSION_OPENCONNECT"),
    ("OpenVPN", "tools", "endpoints", "MIN_API_VERSION_OPENVPN"),
):
    path = base / f"compose/screen/{folder}/{name}StatusViewModel.kt"
    s = path.read_text()
    prefix = "USBIPServer" if name == "USBIP" else name
    typ = prefix + "StatusSubscription"
    if name != "Tailscale":
        old = f"    private var subscription: {typ}? = null"
        assert old in s, name
        s = s.replace(old, f"    private val statusSubscription = io.nekohasekai.sfa.utils.StreamSubscription<{typ}> {{ it.close() }}", 1)
    start = s.index("    fun subscribe() {")
    cancel = s.index("    fun cancel() {", start)
    end = s.index("\n    }", cancel) + len("\n    }")
    reset = f"copy({field} = emptyList(), isSubscribed = false" + (", hasUpdate = false" if name == "Tailscale" else "") + ")"
    update = f"copy({field} = values" + (", hasUpdate = true" if name == "Tailscale" else "") + ")"
    api_check = "" if minimum is None else f"""
                if (client.getAPIVersion() < {minimum}) {{
                    viewModelScope.launch {{ finishCurrent(token) }}
                    return@launch
                }}"""
    s = s[:start] + f"""    private fun finishCurrent(token: Long) {{
        if (!statusSubscription.isCurrent(token)) return
        statusSubscription.close()
        updateState {{ {reset} }}
    }}

    fun subscribe(expectedGeneration: Long? = null) {{
        if (currentState.isSubscribed) return
        val token = statusSubscription.open()
        updateState {{ copy(isSubscribed = true) }}
        viewModelScope.launch(Dispatchers.IO) {{
            try {{
                if (!io.nekohasekai.sfa.secure.QuickRouting.matchesAuxiliaryEngine(expectedGeneration)) {{
                    viewModelScope.launch {{ finishCurrent(token) }}
                    return@launch
                }}
                if (!statusSubscription.isCurrent(token)) return@launch
                val client = CommandTarget.standaloneClient(){api_check}
                val session = client.subscribe{prefix}Status(
                    object : {prefix}StatusHandler {{
                        override fun onStatusUpdate(status: {prefix}StatusUpdate) {{
                            val values = convertUpdate(status)
                            viewModelScope.launch {{
                                if (!statusSubscription.isCurrent(token) || !currentState.isSubscribed) return@launch
                                updateState {{ {update} }}
                            }}
                        }}
                        override fun onError(message: String) {{
                            viewModelScope.launch {{
                                if (!statusSubscription.isCurrent(token) || !currentState.isSubscribed) return@launch
                                // Recheck local engine after the RPC fails. An error
                                // from a retired instance is a lifecycle event, not
                                // a VPN connection error. Remote errors remain visible.
                                val sameEngine = io.nekohasekai.sfa.secure.QuickRouting.matchesAuxiliaryEngine(expectedGeneration)
                                if (!statusSubscription.isCurrent(token)) return@launch
                                finishCurrent(token)
                                if (sameEngine) sendErrorMessage(message)
                            }}
                        }}
                    }},
                )
                statusSubscription.store(token, session)
            }} catch (_: Exception) {{
                viewModelScope.launch {{ finishCurrent(token) }}
            }}
        }}
    }}

    fun cancel() {{
        statusSubscription.close()
        updateState {{ {reset} }}
    }}""" + s[end:]
    path.write_text(s)


# v0.12.11: use one real profile deletion path, including the upstream dashboard.
s = dashboard_vm.read_text()
start = s.index("    fun deleteProfile(profile: Profile) {")
end = s.index("\n    fun shareProfile(", start)
s = s[:start] + """    fun deleteProfile(profile: Profile) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                io.nekohasekai.sfa.secure.SubscriptionStore(Application.application).removeProfile(profile.id)
                loadProfiles()
            } catch (e: Exception) {
                loadProfiles()
                sendError(e)
            }
        }
    }
""" + s[end:]
dashboard_vm.write_text(s)

# v0.12.13: explicit per-app routing replaces imported TUN package lists.
# Keep the raw profile for native eligibility and on-disk storage; sanitize only
# the compatible engine's runtime JSON, because daemon overrides append lists.
replace(box_service, "                commandServer.startOrReloadService(content, options)", "                commandServer.startOrReloadService(io.nekohasekai.sfa.secure.QuickRouting.runtimeProfile(content), options)")

# v0.12.14: locally generated credential-sensitive sharing screen.
shutil.copy2(overlay / "ProfileShareActivity.kt", dest / "ProfileShareActivity.kt")
replace(manifest, '<activity android:name=".secure.SubscriptionActivity"', '<activity android:name=".secure.ProfileShareActivity" android:exported="false" android:theme="@style/AppTheme" />\n        <activity android:name=".secure.SubscriptionActivity"')

# App Privacy Guard: one existing VpnService; no second VPN or OS privilege escalation.
for name in ("PrivacyGuard.kt", "PrivacyFocusService.kt", "PrivacyGuardActivity.kt"):
    shutil.copy2(overlay / name, dest / name)
shutil.copy2(overlay / "privacy_guard_accessibility.xml", app / "src/main/res/xml/privacy_guard_accessibility.xml")
replace(strings, "</resources>", '    <string name="privacy_guard_accessibility_description">Observe focused app package only to enforce App Privacy Guard. No UI text or input is stored or transmitted.</string>\n</resources>')
replace(manifest, '<activity android:name=".secure.SubscriptionActivity"', '''<activity android:name=".secure.PrivacyGuardActivity" android:exported="false" android:theme="@style/AppTheme" />
        <service android:name=".secure.PrivacyFocusService" android:label="SecureTunnel Privacy Guard" android:permission="android.permission.BIND_ACCESSIBILITY_SERVICE" android:exported="true">
            <intent-filter><action android:name="android.accessibilityservice.AccessibilityService" /></intent-filter>
            <meta-data android:name="android.accessibilityservice" android:resource="@xml/privacy_guard_accessibility" />
        </service>
        <activity android:name=".secure.SubscriptionActivity"''')
settings_screen = base / "compose/screen/settings/SettingsScreen.kt"
replace(settings_screen, "        // General Settings Group", '''        androidx.compose.material3.OutlinedButton(
            onClick = { context.startActivity(android.content.Intent(context, io.nekohasekai.sfa.secure.PrivacyGuardActivity::class.java)) },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        ) { Text("App Privacy Guard") }
        // General Settings Group''')
settings_db = base / "database/Settings.kt"
replace(settings_db, "    private suspend fun needVPNService(): Boolean {", '''    private suspend fun needVPNService(): Boolean {
        if (io.nekohasekai.sfa.secure.PrivacyGuard.enabled(Application.application)) return true''')
# Force guarded packages into both normal builders and the drop-only guard.
replace(vpn_service, "import io.nekohasekai.sfa.database.Settings", "import io.nekohasekai.sfa.database.Settings\nimport io.nekohasekai.sfa.secure.PrivacyGuard")
s = vpn_service.read_text()
assert s.count("val apps = Settings.getEffectivePerAppProxyList()") == 2
s = s.replace("val apps = Settings.getEffectivePerAppProxyList()", "val apps = PrivacyGuard.effectivePackages(this, Settings.getEffectivePerAppProxyList(), Settings.getEffectivePerAppProxyMode() == Settings.PER_APP_PROXY_INCLUDE)")
s = s.replace("if (Settings.allowBypass) {", "if (Settings.allowBypass && !PrivacyGuard.enabled(this)) {")
start = s.index("            val includePackage = options.includePackage")
end = s.index("\n        }\n\n        if (options.isHTTPProxyEnabled", start)
s = s[:start] + '''            val includePackage = options.includePackage
            val includeNames = mutableSetOf<String>()
            while (includePackage.hasNext()) includeNames.add(includePackage.next())
            val excludePackage = options.excludePackage
            val excludeNames = mutableSetOf<String>()
            while (excludePackage.hasNext()) excludeNames.add(excludePackage.next())
            if (PrivacyGuard.enabled(this)) {
                check(includeNames.isEmpty() || excludeNames.isEmpty()) { "Privacy Guard: conflicting package policy" }
                if (includeNames.isNotEmpty()) includeNames.addAll(PrivacyGuard.guardedPackages(this))
                else excludeNames.removeAll(PrivacyGuard.guardedPackages(this))
            }
            for (nextPackage in includeNames) {
                try { builder.addAllowedApplication(nextPackage); appliedAllowed.add(nextPackage) }
                catch (e: NameNotFoundException) {
                    if (PrivacyGuard.isGuarded(this, nextPackage)) throw e
                }
            }
            for (nextPackage in excludeNames) {
                try { builder.addDisallowedApplication(nextPackage); appliedExcluded.add(nextPackage) }
                catch (_: NameNotFoundException) {}
            }''' + s[end:]
s = s.replace("if (options.isHTTPProxyEnabled && Build.VERSION.SDK_INT", "if (!PrivacyGuard.enabled(this) && options.isHTTPProxyEnabled && Build.VERSION.SDK_INT")
s = s.replace("        if (prepare(this) != null) error(\"android: missing vpn permission\")", "        if (prepare(this) != null) error(\"android: missing vpn permission\")\n        if (PrivacyGuard.enabled(this)) check(options.autoRoute) { \"Privacy Guard requires full TUN routing\" }")
s = s.replace("    override fun onDestroy() {\n        closeSmartGuard()", "    override fun onDestroy() {\n        PrivacyGuard.pause()\n        closeSmartGuard()")
vpn_service.write_text(s)
# The guarded engine is forced into a fresh TUN with no underlying-network
# fallback. The original signed-updater and subscription files are untouched.
replace(box_service, "import io.nekohasekai.sfa.secure.SmartGuardPolicy", "import io.nekohasekai.sfa.secure.SmartGuardPolicy\nimport io.nekohasekai.sfa.secure.PrivacyGuard")
replace(box_service, "    private suspend fun startSecureEngine(content: String, options: OverrideOptions) {\n        val vpn = service as? VPNService", '''    private suspend fun startSecureEngine(content: String, options: OverrideOptions) {
        val vpn = service as? VPNService
        PrivacyGuard.pause()
        PrivacyGuard.reconcileUninstalled(service)
        val privacy = PrivacyGuard.enabled(service)
        if (privacy) {
            require(vpn != null) { "Privacy Guard requires VPN service" }
            vpn.establishSmartGuard()
            PrivacyGuard.prepare(service)
            require(!Settings.autoRedirect) { "Privacy Guard: Auto Redirect is incompatible" }
            PrivacyGuard.validateProfile(content)
        } else PrivacyGuard.clear()''')
replace(box_service, '''        val switchingGuard = vpn != null && previous != null &&
            (directMode || (plan != null && endpoint != null)) &&
            SmartGuardPolicy.mode(service) == GuardMode.SMART
        if (switchingGuard) vpn!!.establishSmartGuard()''', '''        val switchingGuard = privacy || (vpn != null && previous != null &&
            (directMode || (plan != null && endpoint != null)) &&
            SmartGuardPolicy.mode(service) == GuardMode.SMART)
        if (switchingGuard && !privacy) vpn!!.establishSmartGuard()''')
replace(box_service, "            if (plan != null && endpoint != null && vpn != null) {", '''            if (privacy && previous != null) commandServer.closeService()
            if (plan != null && endpoint != null && vpn != null) {''')
replace(box_service, '''                commandServer.startOrReloadService(io.nekohasekai.sfa.secure.QuickRouting.runtimeProfile(content), options)''', '''                val runtime = io.nekohasekai.sfa.secure.QuickRouting.runtimeProfile(content)
                commandServer.startOrReloadService(if (privacy) PrivacyGuard.compatibleProfile(runtime) else runtime, options)''')
replace(box_service, '''            check(!vpnRevoked) { "VPN permission revoked" }
            // The replacement is established;''', '''            check(!vpnRevoked) { "VPN permission revoked" }
            if (privacy) PrivacyGuard.verifyGate(if (directMode) "AmneziaWG / Native Direct" else "sing-box / gVisor", if (directMode) plan?.ipv6 == true else true)
            // The replacement is established;''')
s = box_service.read_text()
assert s.count("        engineGeneration = android.os.SystemClock.elapsedRealtimeNanos()") == 2
s = s.replace("engineGeneration = android.os.SystemClock.elapsedRealtimeNanos()", "PrivacyGuard.activate()\n            engineGeneration = android.os.SystemClock.elapsedRealtimeNanos()")
# Normalize indentation in the reload path.
s = s.replace("        PrivacyGuard.activate()\n            engineGeneration", "        PrivacyGuard.activate()\n        engineGeneration")
# The first start is in a try block with 12-space indentation.
s = s.replace("            PrivacyGuard.activate()\n        engineGeneration", "            PrivacyGuard.activate()\n            engineGeneration")
s = s.replace("        if (!force && vpn != null && SmartGuardPolicy.mode(service) == GuardMode.SMART)", "        PrivacyGuard.pause()\n        if (!force && vpn != null && (SmartGuardPolicy.mode(service) == GuardMode.SMART || PrivacyGuard.enabled(service)))")
s = s.replace("        if (!vpnRevoked && vpn != null && SmartGuardPolicy.mode(service) == GuardMode.SMART)", "        PrivacyGuard.pause()\n        if (!vpnRevoked && vpn != null && (SmartGuardPolicy.mode(service) == GuardMode.SMART || PrivacyGuard.enabled(service)))")
s = s.replace("    private fun closeService() {\n        runCatching", "    private fun closeService() {\n        PrivacyGuard.pause()\n        runCatching")
s = s.replace("    override fun serviceStop() {\n        loadedProfileId", "    override fun serviceStop() {\n        PrivacyGuard.pause()\n        loadedProfileId")
s = s.replace("    internal fun onRevoke() {\n        vpnRevoked", "    internal fun onRevoke() {\n        PrivacyGuard.pause()\n        vpnRevoked")
s = s.replace("    internal fun onDestroy() {\n        idleModeUpdates", "    internal fun onDestroy() {\n        PrivacyGuard.pause()\n        idleModeUpdates")
s = s.replace("        loadedProfileId = -1L\n        withContext(Dispatchers.Main) {\n            status.value = Status.Starting", "        PrivacyGuard.pause()\n        loadedProfileId = -1L\n        withContext(Dispatchers.Main) {\n            status.value = Status.Starting")
box_service.write_text(s)


# v0.13.2: reserve the actual measured status overlay height on Settings.
# Do not change other destinations' scaffold contracts or the Proxies dialog.
replace(main, "import androidx.compose.ui.Modifier\n", "import androidx.compose.ui.Modifier\nimport androidx.compose.ui.layout.onSizeChanged\nimport androidx.compose.ui.platform.LocalDensity\n")
replace(main, "                    val bottomOverlayPadding = paddingValues.calculateBottomPadding()", '''                    val bottomOverlayPadding = paddingValues.calculateBottomPadding()
                    var measuredStatusOverlay by remember { mutableStateOf(0) }
                    val settingsRoot = currentRootRoute == Screen.Settings.route && !isSubScreen
                    val measuredExtra = with(LocalDensity.current) {
                        (measuredStatusOverlay.toDp() - bottomOverlayPadding).coerceAtLeast(0.dp)
                    }
                    val settingsOverlaySpace = if (settingsRoot && showStatusBar) {
                        if (useNavigationRail) 104.dp else measuredExtra
                    } else 0.dp''')
replace(main, '''                        modifier = Modifier.fillMaxSize(),
                    )
                    if (!useNavigationRail)''', '''                        modifier = Modifier.fillMaxSize().padding(bottom = settingsOverlaySpace),
                    )
                    if (!useNavigationRail)''')
s = main.read_text()
anchor = "modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = bottomOverlayPadding),"
assert s.count(anchor) == 2, "status overlay modifiers changed"
s = s.replace(anchor, "modifier = Modifier.align(Alignment.BottomCenter).onSizeChanged { measuredStatusOverlay = it.height }.padding(bottom = bottomOverlayPadding),")
main.write_text(s)
settings_screen = base / "compose/screen/settings/SettingsScreen.kt"
replace(settings_screen, '''            .verticalScroll(rememberScrollState())
            .padding(
                top = scaffoldPadding.calculateTopPadding() + 8.dp,
                bottom = scaffoldPadding.calculateBottomPadding() + 8.dp,
            ),''', '''            .padding(
                top = scaffoldPadding.calculateTopPadding(),
                bottom = scaffoldPadding.calculateBottomPadding(),
            )
            .verticalScroll(rememberScrollState())
            .padding(vertical = 8.dp),''')


# v0.13.5 — edit Guard selections while the disconnected Smart guard is held.
# The same service owns the replacement TUN; do not release protection or
# change Android lockdown. Include old and new selected UID aliases until
# the next VPN connection; explicit removals may remain blocked meanwhile.
replace(aidl, "boolean reloadSelectedProfile(long expectedProfileId);", "boolean reloadSelectedProfile(long expectedProfileId);\n  String savePausedPrivacyRules(String rulesJson);")
replace(binder, 'private val reloadProfile: (Long) -> Boolean = { false })', 'private val reloadProfile: (Long) -> Boolean = { false }, private val savePausedRules: (String) -> String = { "Unavailable" })')
replace(binder, "    override fun reloadSelectedProfile(expectedProfileId: Long): Boolean", "    override fun savePausedPrivacyRules(rulesJson: String): String = savePausedRules(rulesJson)\n\n    override fun reloadSelectedProfile(expectedProfileId: Long): Boolean")
replace(box_service, '''    }, reloadProfile = { expected ->
        runBlocking(Dispatchers.IO) { serviceReload0(expected) }
    })''', '''    }, reloadProfile = { expected ->
        runBlocking(Dispatchers.IO) { serviceReload0(expected) }
    }, savePausedRules = { json ->
        runBlocking(Dispatchers.IO) { savePausedPrivacyRules(json) }
    })''')
replace(vpn_service, "    fun establishSmartGuard() {", "    fun establishSmartGuard(additionalGuardPackages: Set<String> = emptySet()) {")
s = vpn_service.read_text()
start = s.index("    fun establishSmartGuard(additionalGuardPackages")
end = s.index("    fun closeSmartGuard()",start)
block = s[start:end]
old = "val apps = PrivacyGuard.effectivePackages(this, Settings.getEffectivePerAppProxyList(), Settings.getEffectivePerAppProxyMode() == Settings.PER_APP_PROXY_INCLUDE)"
assert block.count(old)==1
block=block.replace(old, '''val include = Settings.getEffectivePerAppProxyMode() == Settings.PER_APP_PROXY_INCLUDE
            val existing = PrivacyGuard.effectivePackages(this, Settings.getEffectivePerAppProxyList(), include)
            val apps = if (include) existing + additionalGuardPackages else existing - additionalGuardPackages''')
old = '''                    try { builder.addAllowedApplication(name) }
                    catch (_: NameNotFoundException) {}'''
assert block.count(old)==1
block=block.replace(old, '''                    try { builder.addAllowedApplication(name) }
                    catch (e: NameNotFoundException) {
                        if (name in additionalGuardPackages) throw e
                    }''')
vpn_service.write_text(s[:start]+block+s[end:])
replace(box_service, "    private fun releasePausedGuard() {", '''    private suspend fun savePausedPrivacyRules(json: String): String = engineLock.withLock {
        // Serialize with engine starts/reloads. Run this short transaction on
        // Main so release/revoke callbacks cannot interleave with its commit.
        withContext(Dispatchers.Main) {
            val vpn = service as? VPNService ?: return@withContext "VPN service unavailable"
            if (vpnRevoked || !guardPaused || status.value != Status.Stopped || !vpn.smartGuardHeld)
                return@withContext "Local guard state changed. Retry."
            val previous = PrivacyGuard.rules(service)
            try {
                val next = PrivacyGuard.decodeInstalledRules(service, json)
                val added = PrivacyGuard.guardedPackages(service, next)
                // No preference changes until the new drop TUN is established.
                // Builder keeps old FD open until successful establish.
                vpn.establishSmartGuard(added)
                if (vpnRevoked || !guardPaused || !vpn.smartGuardHeld)
                    return@withContext "VPN protection changed; settings not saved."
                if (!PrivacyGuard.save(service, next)) {
                    // Keep the stricter union tunnel and attempt to restore
                    // the prior preferences; do not report an unconfirmed save.
                    runCatching { PrivacyGuard.save(service, previous) }
                    return@withContext "Settings write failed. Local guard retained; reconnect after reviewing settings."
                }
                "OK"
            } catch (_: Exception) {
                "Could not apply selections safely. Local guard was not intentionally released."
            }
        }
    }

    private fun releasePausedGuard() {''')


# v0.13.6 — service-owned live Guard edit. Both engines use a new TUN.
replace(aidl, "String savePausedPrivacyRules(String rulesJson);", "String savePausedPrivacyRules(String rulesJson);\n  String saveActivePrivacyRules(long expectedProfileId, String rulesJson);")
replace(binder, 'private val savePausedRules: (String) -> String = { "Unavailable" })', 'private val savePausedRules: (String) -> String = { "Unavailable" }, private val saveActiveRules: (Long, String) -> String = { _, _ -> "Unavailable" })')
replace(binder, "    override fun savePausedPrivacyRules(rulesJson: String): String", "    override fun saveActivePrivacyRules(expectedProfileId: Long, rulesJson: String): String = saveActiveRules(expectedProfileId, rulesJson)\n\n    override fun savePausedPrivacyRules(rulesJson: String): String")
replace(box_service, '''    }, savePausedRules = { json ->
        runBlocking(Dispatchers.IO) { savePausedPrivacyRules(json) }
    })''', '''    }, savePausedRules = { json ->
        runBlocking(Dispatchers.IO) { savePausedPrivacyRules(json) }
    }, saveActiveRules = { expected, json ->
        runBlocking(Dispatchers.IO) { saveActivePrivacyRules(expected, json) }
    })''')
replace(box_service, "    @Volatile private var guardPaused = false", "    @Volatile private var guardPaused = false\n    @Volatile private var privacyEditInProgress = false")
replace(vpn_service, "fun establishSmartGuard(additionalGuardPackages: Set<String> = emptySet())", "fun establishSmartGuard(additionalGuardPackages: Set<String> = emptySet(), fullCapture: Boolean = false)")
s = vpn_service.read_text()
start = s.index("    fun establishSmartGuard(")
end = s.index("    fun closeSmartGuard()",start)
block = s[start:end]
assert block.count("if (Settings.perAppProxyEnabled) {")==1
block=block.replace("if (Settings.perAppProxyEnabled) {","if (!fullCapture && Settings.perAppProxyEnabled) {")
vpn_service.write_text(s[:start]+block+s[end:])
# Fail before establishing an include-mode native TUN if a selected package
# disappears or its UID aliases cannot be added.
replace(vpn_service, "for (pkg in apps + packageName) try { builder.addAllowedApplication(pkg); allowed.add(pkg) } catch (_: NameNotFoundException) {}", """for (pkg in apps + packageName) try { builder.addAllowedApplication(pkg); allowed.add(pkg) } catch (e: NameNotFoundException) {
                    if (PrivacyGuard.isGuarded(this, pkg)) throw e
                }""")
replace(box_service, "    private suspend fun serviceReloadLocked() {\n        loadedProfileId = -1L\n        val selectedProfileId = Settings.selectedProfile", """    private suspend fun serviceReloadLocked(expectedProfileId: Long = Settings.selectedProfile, preparedContent: String? = null) {
        loadedProfileId = -1L
        val selectedProfileId = expectedProfileId
        check(Settings.selectedProfile == selectedProfileId) { "VPN profile changed" }""")
s = box_service.read_text()
start=s.index("    private suspend fun serviceReloadLocked(")
end=s.index("    override fun getSystemProxyStatus()",start)
block=s[start:end]
old="val content = io.nekohasekai.sfa.secure.EnergyPolicy.tune(service, io.nekohasekai.sfa.secure.WireConfig.runtimeConfig(File(profile.typed.path).readText()))"
assert block.count(old)==1
block=block.replace(old,old.replace("val content = ","val content = preparedContent ?: "))
box_service.write_text(s[:start]+block+s[end:])
replace(box_service, "        PrivacyGuard.reconcileUninstalled(service)\n        val privacy = PrivacyGuard.enabled(service)", "        if (!privacyEditInProgress) PrivacyGuard.reconcileUninstalled(service)\n        val privacy = PrivacyGuard.enabled(service)")
replace(box_service, '''            require(vpn != null) { "Privacy Guard requires VPN service" }
            vpn.establishSmartGuard()
            PrivacyGuard.prepare(service)''', '''            require(vpn != null) { "Privacy Guard requires VPN service" }
            if (!privacyEditInProgress) vpn.establishSmartGuard()
            else check(vpn.smartGuardHeld) { "Live privacy transition guard unavailable" }
            PrivacyGuard.prepare(service)''')
replace(box_service, "val switchingGuard = privacy || (vpn != null", "val switchingGuard = privacyEditInProgress || privacy || (vpn != null")
replace(box_service, "if (switchingGuard && !privacy) vpn!!.establishSmartGuard()", "if (switchingGuard && !privacy && !privacyEditInProgress) vpn!!.establishSmartGuard()")
replace(box_service, "if (privacy && previous != null) commandServer.closeService()", "if ((privacy || privacyEditInProgress) && previous != null) commandServer.closeService()")
replace(box_service, '''            check(!vpnRevoked) { "VPN permission revoked" }
            if (privacy) PrivacyGuard.verifyGate''', '''            check(!vpnRevoked) { "VPN permission revoked" }
            if (privacyEditInProgress) {
                check(fileDescriptor != null && fileDescriptor !== previous) { "New VPN TUN not established" }
                check(Settings.selectedProfile == loadedEditProfile) { "VPN profile changed during privacy edit" }
            }
            if (privacy) {
                check(vpn != null && PrivacyGuard.guardedPackages(service).all { vpn.appliedRoute(it) == 1 }) { "Guarded app route not confirmed" }
            }
            if (privacy) PrivacyGuard.verifyGate''')
replace(box_service, "    @Volatile private var privacyEditInProgress = false", "    @Volatile private var privacyEditInProgress = false\n    @Volatile private var loadedEditProfile = -1L")
# A failed connected edit needs a drop tunnel even if the new list is empty
# and the user's ordinary Smart mode is OFF. Do not claim protection after revoke.
replace(box_service, '''        if (!vpnRevoked && vpn != null && (SmartGuardPolicy.mode(service) == GuardMode.SMART || PrivacyGuard.enabled(service))) {
            if (runCatching { vpn.establishSmartGuard() }.isSuccess) {''', '''        if (!vpnRevoked && vpn != null && (privacyEditInProgress || SmartGuardPolicy.mode(service) == GuardMode.SMART || PrivacyGuard.enabled(service))) {
            if (runCatching { vpn.establishSmartGuard(fullCapture = privacyEditInProgress) }.isSuccess) {''')
replace(box_service, "    private suspend fun savePausedPrivacyRules(json: String): String = engineLock.withLock {", '''    private suspend fun saveActivePrivacyRules(expectedProfileId: Long, json: String): String = engineLock.withLock {
        val vpn = service as? VPNService ?: return@withLock "VPN service unavailable"
        if (vpnRevoked || guardPaused || status.value != Status.Started ||
            expectedProfileId < 0L || expectedProfileId != loadedProfileId ||
            expectedProfileId != Settings.selectedProfile)
            return@withLock "VPN state or profile changed. Retry."
        val previous = PrivacyGuard.rules(service)
        // Reject unsupported profiles and missing packages BEFORE disrupting
        // the live connection or writing any settings.
        val next: List<io.nekohasekai.sfa.secure.PrivacyRule>
        val content: String
        try {
            next = PrivacyGuard.decodeInstalledRules(service, json)
            val profile = ProfileManager.get(expectedProfileId) ?: error("Missing profile")
            content = io.nekohasekai.sfa.secure.EnergyPolicy.tune(service,
                io.nekohasekai.sfa.secure.WireConfig.runtimeConfig(File(profile.typed.path).readText()))
            require(content.isNotBlank())
            if (next.isNotEmpty()) {
                require(!Settings.autoRedirect)
                PrivacyGuard.validateProfile(content)
            }
        } catch (_: Exception) {
            return@withLock "Selected apps or active profile are not supported. Previous settings unchanged."
        }

        // All UIDs are captured by the temporary IPv4/IPv6 drop TUN, including
        // apps that were previously bypassed. It is installed before writes,
        // so neither the old nor the requested rules are relaxed during handover.
        val prepared = withContext(Dispatchers.Main) {
            if (vpnRevoked || guardPaused || status.value != Status.Started ||
                loadedProfileId != expectedProfileId || Settings.selectedProfile != expectedProfileId)
                return@withContext false
            if (runCatching { vpn.establishSmartGuard(fullCapture = true) }.isFailure)
                return@withContext false
            privacyEditInProgress = true
            loadedEditProfile = expectedProfileId
            PrivacyGuard.pause()
            loadedProfileId = -1L
            status.value = Status.Starting
            true
        }
        if (!prepared) return@withLock "Could not establish the transition guard. No settings changed."

        var committed = false
        try {
            withContext(Dispatchers.Main) {
                notification.stopDynamic()
                notification.show(lastProfileName, R.string.status_starting)
            }
            check(!vpnRevoked && Settings.selectedProfile == expectedProfileId)
            if (!PrivacyGuard.save(service, next)) {
                runCatching { PrivacyGuard.save(service, previous) }
                error("Privacy settings write failed")
            }
            committed = true
            // Reuse the preflighted content for both native and compatible
            // engines; a concurrent subscription refresh cannot change it.
            serviceReloadLocked(expectedProfileId, content)
            if (!vpnRevoked && status.value == Status.Started && loadedProfileId == expectedProfileId &&
                Settings.selectedProfile == expectedProfileId && PrivacyGuard.rules(service) == next &&
                (next.isEmpty() || (PrivacyGuard.isReady() &&
                    PrivacyGuard.guardedPackages(service).all { vpn.appliedRoute(it) == 1 }))) {
                return@withLock "OK"
            }
            if (status.value != Status.Stopped) {
                stopAndAlert(Alert.CreateService, "Privacy Guard reload not confirmed")
            }
        } catch (_: Exception) {
            if (status.value != Status.Stopped) {
                stopAndAlert(Alert.CreateService, "Privacy Guard live update failed")
            }
        } finally {
            privacyEditInProgress = false
            loadedEditProfile = -1L
        }
        // Never roll back a successfully persisted stricter policy by silently
        // reopening its traffic. A subsequent explicit reconnect applies it.
        val savedMessage = if (committed) "Settings saved, but VPN reload failed." else "Settings write not confirmed."
        if (!vpnRevoked && guardPaused && vpn.smartGuardHeld && status.value == Status.Stopped)
            "$savedMessage Local guard active. Reconnect after reviewing settings."
        else "$savedMessage Protection unavailable or unconfirmed. Review VPN and Android Lockdown before use."
    }

    private suspend fun savePausedPrivacyRules(json: String): String = engineLock.withLock {''')

# Manual stops share an in-process session bound to the displayed VPN generation.
shutil.copy2(overlay / "DisconnectActivity.kt", dest / "DisconnectActivity.kt")
replace(manifest,'<activity android:name=".secure.PrivacyGuardActivity"', '''<activity android:name=".secure.DisconnectActivity" android:exported="false" android:excludeFromRecents="true" android:theme="@style/AppTheme.Translucent" />
        <activity android:name=".secure.PrivacyGuardActivity"''')
replace(box_service, 'import io.nekohasekai.sfa.secure.SmartGuardPolicy', '''import io.nekohasekai.sfa.secure.SmartGuardPolicy
import io.nekohasekai.sfa.secure.StopRoutes
import io.nekohasekai.sfa.secure.StopOptions''')
replace(box_service, '        fun stop() {', '''        // Activity and services run in the same process, on the main thread.
        private var activeBox: BoxService? = null
        internal fun stopOptions(): StopOptions? = activeBox?.manualStopOptions()

        fun stop() {''')
replace(box_service,'        vpnRevoked = false\n        status.value = Status.Starting','        activeBox = this\n        vpnRevoked = false\n        status.value = Status.Starting')
replace(box_service,'    internal fun onDestroy() {','    internal fun onDestroy() {\n        if (activeBox === this) activeBox = null')
replace(box_service, '''    @OptIn(DelicateCoroutinesApi::class)
    private fun stopService(force: Boolean = false) {''','''    private fun manualStopOptions(): StopOptions? {
        if (status.value != Status.Started || vpnRevoked || privacyEditInProgress) return null
        val vpn = service as? VPNService
        val generation = engineGeneration
        val routes = vpn?.stopRoutes()
        val locked = android.os.Build.VERSION.SDK_INT >= 29 && vpn?.isLockdownEnabled() == true
        return StopOptions(routes, locked) { keep ->
            if (activeBox !== this || status.value != Status.Started || vpnRevoked ||
                privacyEditInProgress || engineGeneration != generation ||
                (keep && (routes == null || vpn?.stopRoutes() != routes))) false
            else {
                stopService(force = !keep, selectedRoutes = if (keep) routes else null)
                true
            }
        }
    }

    @OptIn(DelicateCoroutinesApi::class)
    private fun stopService(force: Boolean = false, selectedRoutes: StopRoutes? = null) {''')
replace(box_service,'''        loadedProfileId = -1L
        status.value = Status.Stopping
        val vpn = service as? VPNService
        PrivacyGuard.pause()
        if (!force && vpn != null && (SmartGuardPolicy.mode(service) == GuardMode.SMART || PrivacyGuard.enabled(service))) {''','''        status.value = Status.Stopping
        val vpn = service as? VPNService
        if (!force && vpn != null && (selectedRoutes != null || SmartGuardPolicy.mode(service) == GuardMode.SMART || PrivacyGuard.enabled(service))) {''')
replace(box_service,'''                        vpn.establishSmartGuard()
                    } catch (e: Exception) {''','''                        check(!vpnRevoked && (selectedRoutes == null || vpn.stopRoutes() == selectedRoutes))
                        vpn.establishSmartGuard(selectedRoutes = selectedRoutes)
                    } catch (e: Exception) {
                        if (vpnRevoked) {
                            stopAndAlert(Alert.CreateService, "VPN permission revoked")
                            return@withLock
                        }''')
replace(box_service,'''                    guardPaused = true
                    closeEngineForGuard()''','''                    loadedProfileId = -1L
                    PrivacyGuard.pause()
                    guardPaused = true
                    closeEngineForGuard()''')
replace(box_service,'''            return
        }
        if (receiverRegistered) {
            service.unregisterReceiver(receiver)
            receiverRegistered = false
        }
        notification.close()''','''            return
        }
        loadedProfileId = -1L
        PrivacyGuard.pause()
        if (receiverRegistered) {
            service.unregisterReceiver(receiver)
            receiverRegistered = false
        }
        notification.close()''')
replace(vpn_service,'import io.nekohasekai.sfa.secure.PrivacyGuard','import io.nekohasekai.sfa.secure.PrivacyGuard\nimport io.nekohasekai.sfa.secure.StopRoutes')
replace(vpn_service,'''    @Synchronized
    fun establishSmartGuard(additionalGuardPackages: Set<String> = emptySet(), fullCapture: Boolean = false) {''','''    private var heldRoutes: StopRoutes? = null

    internal fun stopRoutes(): StopRoutes {
        val route = routeSnapshot
        if (route == null || !route.autoRoute) return StopRoutes(false, emptySet())
        return if (route.allowed.isNotEmpty()) StopRoutes(true, route.allowed + packageName)
        else StopRoutes(false, route.excluded - packageName)
    }

    @Synchronized
    internal fun establishSmartGuard(additionalGuardPackages: Set<String> = emptySet(), fullCapture: Boolean = false,
                                    selectedRoutes: StopRoutes? = null) {''')
replace(vpn_service,'''        if (!fullCapture && Settings.perAppProxyEnabled) {''','''        val selected = when {
            fullCapture -> StopRoutes(false, emptySet())
            selectedRoutes != null -> selectedRoutes
            additionalGuardPackages.isNotEmpty() -> heldRoutes
            else -> null
        }?.protect(PrivacyGuard.guardedPackages(this) + additionalGuardPackages)
        if (selected != null) {
            if (selected.include) {
                for (pkg in selected.apps + packageName) builder.addAllowedApplication(pkg)
            } else {
                for (pkg in selected.apps - packageName) builder.addDisallowedApplication(pkg)
            }
        } else if (!fullCapture && Settings.perAppProxyEnabled) {''')
replace(vpn_service,'        guardFd = next','        heldRoutes = selected\n        guardFd = next')
replace(vpn_service,'        guardFd = null','        heldRoutes = null\n        guardFd = null')
prompt='io.nekohasekai.sfa.secure.DisconnectActivity'
for _ in range(2):
    replace(main, 'dashboardViewModel.toggleService()',f'startActivity({prompt}.intent(this@MainActivity))')
replace(base/'ui/ShortcutActivity.kt', 'Status.Started -> BoxService.stop()', f'Status.Started -> startActivity({prompt}.intent(this))')
replace(base/'bg/TileService.kt', 'Status.Started -> BoxService.stop()', f'''Status.Started -> if (android.os.Build.VERSION.SDK_INT >= 34) {{
                startActivityAndCollapse({prompt}.pending(this))
            }} else {{
                @Suppress("DEPRECATION")
                startActivityAndCollapse({prompt}.intent(this).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            }}''')
replace(notifier, '''PendingIntent.getBroadcast(
                            service,
                            0,
                            Intent(Action.SERVICE_CLOSE).setPackage(service.packageName),
                            flags,
                        )''',prompt+'.pending(service)')

# Do not subscribe to live traffic updates while the screen is asleep.
replace(notifier, '''            commandClient.connect()
            withContext(Dispatchers.Main) {
                registerReceiver()
            }''','''            withContext(Dispatchers.Main) {
                registerReceiver()
                if (service.getSystemService(android.os.PowerManager::class.java)?.isInteractive == true) commandClient.connect()
            }''')
replace(notifier,'    override fun updateStatus(status: StatusMessage) {','''    private var lastContent = ""
    override fun updateStatus(status: StatusMessage) {''')
replace(notifier,'        Application.notificationManager.notify(','''        if (content == lastContent) return
        lastContent = content
        Application.notificationManager.notify(''')
replace(notifier,'        service.startForeground(\n            notificationId,','        lastContent = ""\n        service.startForeground(\n            notificationId,')

# Cohesive light/dark palette for the shell and all Compose screens.
def palette(dark):
    colors = {
        "primary": ("2156BF","AFC9FF"), "onPrimary": ("FFFFFF","092D64"),
        "primaryContainer": ("DEEAFF","213D6B"), "onPrimaryContainer": ("143C86","DBE9FF"),
        "secondary": ("006B62","63E0CB"), "onSecondary": ("FFFFFF","063C38"),
        "secondaryContainer": ("C9F5EC","144A46"), "onSecondaryContainer": ("004A40","A3F4E7"),
        "tertiary": ("504AB1","C4C1FF"), "onTertiary": ("FFFFFF","292270"),
        "tertiaryContainer": ("E5E3FF","393478"), "onTertiaryContainer": ("241C62","E4E2FF"),
        "background": ("F2F6FC","080F20"), "onBackground": ("102049","EFF4FF"),
        "surface": ("F2F6FC","080F20"), "onSurface": ("102049","EFF4FF"),
        "surfaceVariant": ("DFE8F7","273953"), "onSurfaceVariant": ("4D607B","BCCBE3"),
        "surfaceContainerLowest": ("FFFFFF","060C19"), "surfaceContainerLow": ("FFFFFF","111F37"),
        "surfaceContainer": ("EAF0FB","162842"), "surfaceContainerHigh": ("E4ECFA","1B304C"),
        "surfaceContainerHighest": ("DEE8F9","213754"), "surfaceTint": ("2156BF","AFC9FF"),
        "outline": ("6B7E9A","8B9FBE"), "outlineVariant": ("CDD9ED","324662"),
        "inverseSurface": ("152A4D","DDE9FF"), "inverseOnSurface": ("EDF3FF","102049"),
        "inversePrimary": ("AFC9FF","2156BF")
    }
    return '\n'.join(f'        {key} = Color(0xFF{pair[int(dark)]}),' for key,pair in colors.items())
for mode in ('light', 'dark'):
    source = theme.read_text()
    start = source.index(mode+'ColorScheme(\n')+len(mode+'ColorScheme(\n')
    end = source.index('    )', start)
    theme.write_text(source[:start]+palette(mode=='dark')+'\n'+source[end:])
for old,new in ((8,12),(12,18),(16,24)):
    shape_file = base / "compose/theme/Shape.kt"
    if shape_file.exists():
        key = {8:"small",12:"medium",16:"large"}[old]
        replace(shape_file, f'{key} = RoundedCornerShape({old}.dp)', f'{key} = RoundedCornerShape({new}.dp)')
