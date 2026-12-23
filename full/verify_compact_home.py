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
assert 'HomeAction.CONNECT, HomeAction.DISCONNECT -> dashboard.toggleService()' in landing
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
