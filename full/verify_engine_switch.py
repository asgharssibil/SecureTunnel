"""Static integration regression checks on the actual generated Android source.
These checks do not replace physical Android handover tests."""
from pathlib import Path
import sys
root=Path(sys.argv[1])/"app/src/main"
base=root/"java/io/nekohasekai/sfa"
box=(base/"bg/BoxService.kt").read_text()
aidl=(root/"aidl/io/nekohasekai/sfa/aidl/IService.aidl").read_text()
binder=(base/"bg/ServiceBinder.kt").read_text()
routing=(base/"secure/QuickRouting.kt").read_text()
store=(base/"secure/SubscriptionStore.kt").read_text()
dashboard=(base/"compose/screen/dashboard/DashboardViewModel.kt").read_text()
home=(base/"secure/SecureHome.kt").read_text()
command=(base/"utils/CommandClient.kt").read_text()
groups=(base/"compose/screen/dashboard/groups/GroupsViewModel.kt").read_text()
assert "boolean reloadSelectedProfile(long expectedProfileId);" in aidl
assert "override fun reloadSelectedProfile(expectedProfileId: Long): Boolean" in binder
assert "runBlocking(Dispatchers.IO) { serviceReload0(expected) }" in box
assert "expectedProfileId != Settings.selectedProfile" in box
assert "guardPaused || vpnRevoked || status.value != Status.Started" in box
assert "status.value = Status.Starting" in box
assert "leavingDirect && !directMode" in box and "fileDescriptor !== previous" in box
assert box.count("engineGeneration = android.os.SystemClock.elapsedRealtimeNanos()")==2
assert 'put("generation", engineGeneration).put("direct", directMode)' in box
assert "withContext(Dispatchers.IO){runCatching{work(binder)}" in routing
assert "QuickRouting.reload(context,id)&&QuickRouting.verifyProfile(context,id)" in store
assert "Libbox.newStandaloneCommandClient().serviceReload()" not in store
assert "status == Status.Started && !engine.direct" in dashboard
assert "engineGeneration = if (remoteServer == null) engine.generation else 0L" in dashboard
assert "dashboard.updateSecureEngine(generation,engine.optBoolean(" in home
assert command.count("cachedGroups = null")>=2
assert "sequence != groupSequence.get()" in groups
print("Engine switching generated-source integration checks passed")

main=(base/"compose/MainActivity.kt").read_text()
assert "compatibleEngineGeneration(this@MainActivity)" in main
assert "if (generation != null) subscribeStatus(generation)" in main
assert "val statusTargetActive = remoteServer != null || currentServiceStatus == Status.Started" not in main
assert 'engine.optBoolean("direct",true)' in routing
for name,folder in (("Tailscale","tools"),("USBIP","usbip"),("OpenConnect","tools"),("OpenVPN","tools")):
    status_vm=(base/f"compose/screen/{folder}/{name}StatusViewModel.kt").read_text()
    assert "matchesAuxiliaryEngine(expectedGeneration)" in status_vm
    assert "statusSubscription.isCurrent(token)" in status_vm
    assert "if (sameEngine) sendErrorMessage(message)" in status_vm
    assert "statusSubscription.store(token, session)" in status_vm
print("Auxiliary stream generation checks passed")

activity=(base/"secure/SubscriptionActivity.kt").read_text()
assert "ProfileManager.delete(profile)" in store
assert "ProfileManager.get(id)!=null" in store
assert "save(list().filterNot{it.profileId==id})" in store
assert "AtomicFile(file).delete()" in store
assert "file.parentFile==directory" in store
assert "current.second==id||selected==id" in store
assert "Settings.selectedProfile=-1L" in store
assert "store.removeProfile(target.first)" in home
assert "store.removeProfile(p.id)" in activity
assert "Local profiles" in activity
assert "The imported VPN profile remains in Profiles" not in activity
assert "SubscriptionStore(Application.application).removeProfile(profile.id)" in dashboard
print("Profile deletion generated-source checks passed")
