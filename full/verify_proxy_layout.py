"""Structural regression check only; actual scroll and inset behavior needs a device."""
from pathlib import Path
import sys

home = (Path(sys.argv[1]) / "app/src/main/java/io/nekohasekai/sfa/secure/SecureHome.kt").read_text()
assert home.count("if(showProxies) Dialog(") == 1
proxy = home.split("if(showProxies) Dialog(", 1)[1]
for expected in (
    "onDismissRequest={showProxies=false}",
    "usePlatformDefaultWidth=false",
    "decorFitsSystemWindows=false",
    "Modifier.fillMaxSize().safeDrawingPadding()",
    'TextButton(onClick={showProxies=false}){Text("Close")}',
    "LazyColumn(Modifier.fillMaxWidth().weight(1f)",
    "items(modes+servers,key={it.tag})",
    "groupsVm.urlTestGroup(liveGroup.tag)",
    "groupsVm.urlTest(r.tag)",
    "pick(r.tag)",
):
    assert expected in proxy, expected
assert "ModalBottomSheet" not in proxy
assert "fillMaxHeight" not in proxy
assert proxy.count("LazyColumn(") == 1
assert proxy.index('Text("Proxies"') < proxy.index("LazyColumn(")
assert proxy.index('Text("Test all")') < proxy.index("LazyColumn(")
print("Proxy layout structure verified (not a device UI test)")
