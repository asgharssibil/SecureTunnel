"""Generated-source routing regression assertions; not device traffic tests."""
from pathlib import Path
import sys
base=Path(sys.argv[1])/"app/src/main/java/io/nekohasekai/sfa"
box=(base/"bg/BoxService.kt").read_text()
q=(base/"secure/QuickRouting.kt").read_text()
split=(base/"secure/SplitTunnelingScreen.kt").read_text()
tile=(base/"secure/ChromeRouteTile.kt").read_text()
vpn=(base/"bg/VPNService.kt").read_text()
assert "val runtime = io.nekohasekai.sfa.secure.QuickRouting.runtimeProfile(content)" in box
assert "commandServer.startOrReloadService(if (privacy) PrivacyGuard.compatibleProfile(runtime) else runtime, options)" in box
assert 'if(!Settings.perAppProxyEnabled)return content' in q
assert 'tun.remove("include_package")' in q and 'tun.remove("exclude_package")' in q
assert "require(tuns.size==1)" in q
assert "check(reload(c,active))" in q
assert "Settings.perAppProxyManagedMode=beforeManaged" in q
assert "actualRoutes(c,favorites)" in q
assert "profilePolicy?.route(p)" in split
assert "QuickRouting.reload(context,active)" in split
assert "QuickRouting.refreshTile(context)" in split
assert "flags<0||flags and 2!=0" in split
assert "flags<0 || flags and 2!=0" in q
assert "renderJob?.cancel()" in tile
assert "Settings.getEffectivePerAppProxyList()" in vpn
assert "Settings.getEffectivePerAppProxyMode()" in vpn
print("Routing structural regression checks passed; Android device traffic tests still required")
