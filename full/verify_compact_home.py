from pathlib import Path
import sys
base=Path(sys.argv[1])/"app/src/main/java/io/nekohasekai/sfa"
home=(base/"secure/SecureHome.kt").read_text()
main=(base/"compose/MainActivity.kt").read_text()
settings=(base/"compose/screen/settings/SettingsScreen.kt").read_text()
assert "settingsRoot = currentRootRoute == Screen.Settings.route && !isSubScreen" in main
assert "measuredStatusOverlay.toDp() - bottomOverlayPadding" in main
assert main.count("onSizeChanged { measuredStatusOverlay = it.height }")==2
assert "Modifier.fillMaxSize().padding(bottom = settingsOverlaySpace)" in main
assert settings.index("top = scaffoldPadding.calculateTopPadding()") < settings.index(".verticalScroll(rememberScrollState())")
assert "PrivacyGuardActivity::class.java" in settings
assert 'fun openGuard() { ctx.startActivity(Intent(ctx,PrivacyGuardActivity::class.java)) }' in home
assert 'IconButton(onClick = ::openGuard)' in home
assert 'if (needsForeground && !detectorOnline) item' in home and 'Surface(onClick = ::openGuard' in home
controls=(base/"secure/HomeControls.kt").read_text()
state=(base/"secure/HomeState.kt").read_text()
landing=home.split("HomePage.HOME -> {",1)[1].split("HomePage.TOOLS -> {",1)[0]
assert 'ConnectionControl(action, title, detail, running)' in landing
assert 'HomeAction.CHOOSE -> showProfiles = true' in landing
assert 'HomeAction.ADD -> showAdd = true' in landing
assert 'HomeAction.DISCONNECT -> ctx.startActivity(DisconnectActivity.intent(ctx))' in landing
assert 'status == Status.Started -> HomeAction.DISCONNECT' in state
assert 'BackHandler(enabled = page != HomePage.HOME)' in home
assert 'HomePage.CHROME -> item { QuickRoutingCard' in home
assert 'HomePage.PROTECTION -> item { HomePrivacyCard' in home
assert 'privacy.releaseDialog=true' in landing
assert 'warnings.isNotEmpty()' in landing
assert 'Lockdown may block bypass apps.' in home and 'Timezone mismatch.' in home
assert 'showHandoff=true' in home and 'showHandoff=true' not in landing
assert 'QuickRoutingCard' not in landing and 'HomePrivacyCard' not in landing
assert 'height(228.dp)' not in home and 'liveRegion = LiveRegionMode.Polite' in controls
assert 'if(visible&&running&&!busy)while(isActive)' in home
assert home.count('ActionNotice(message)') == 2
assert 'verticalScroll(rememberScrollState())' in home
assert 'ActionNotice(message)' in (base/"secure/SubscriptionActivity.kt").read_text()
assert 'enabled=running && state.consent' in (base/"secure/HomePrivacy.kt").read_text()
print("Home, tools, feedback and Settings wiring passed. Check layout on Android separately.")
privacy=(base/"secure/HomePrivacy.kt").read_text()
probe=(base/"secure/ExitProbe.kt").read_text()
assert "n.openConnection(url)" in privacy and "activeTunnel(cm) == n" in privacy
assert "state.exitRequest++" in privacy and "!state.checking" in privacy
assert "state.backup &&" in privacy and "state.consent && sameVpn()" in privacy
assert "state.confirmBackup=true" in privacy
assert "instanceFollowRedirects = false" in probe and "withTimeoutOrNull" in probe
assert "Exit check unavailable. Tap Refresh" not in privacy
assert not (base/"secure/ExitProbeTest.kt").exists()
stop=(base/"secure/DisconnectActivity.kt").read_text()
assert "session.submit(keep)" in stop and "confirmFull = true" in stop
assert 'HomeAction.CONNECT -> dashboard.toggleService()' in landing
assert 'dashboardViewModel.toggleService()' not in main
assert main.count('DisconnectActivity.intent(this@MainActivity)')==2
for path in ('bg/TileService.kt','bg/ServiceNotification.kt','ui/ShortcutActivity.kt'):
    source=(base/path).read_text()
    assert "DisconnectActivity." in source and "BoxService.stop()" not in source
box=(base/'bg/BoxService.kt').read_text()
assert 'engineGeneration != generation' in box
assert 'stopService(force = !keep' in box
stop_path=box.split('private fun stopService(force:',1)[1].split('private suspend fun closeEngineForGuard',1)[0]
assert stop_path.index('vpn.establishSmartGuard(selectedRoutes') < stop_path.index('PrivacyGuard.pause()') < stop_path.index('closeEngineForGuard()')
assert 'StopRoutes(true, route.allowed + packageName)' in (base/'bg/VPNService.kt').read_text()
assert 'Passage(active)' in controls and 'tunnel_mark' in home
print("Manual stop, route snapshot and refreshed Home wiring passed.")
