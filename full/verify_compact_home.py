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
assert home.count("PrivacyGuardActivity::class.java")==2
assert home.index('Text("App Privacy Guard"') < home.index("height(228.dp)")
assert "if(showRoutingDetails)item { QuickRoutingCard" in home
assert "if(showPrivacyDetails)item { HomePrivacyCard" in home
assert "privacy.releaseDialog=true" in home
assert "Lockdown may block bypass apps." in home
assert "Timezone mismatch · see Details" in home
assert "if(showConnectionDetails)TextButton(onClick={showHandoff=true}" in home
print("Settings viewport and compact Home wiring checks passed; physical scroll test required")
