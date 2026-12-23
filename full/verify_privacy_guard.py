"""Verify the generated Android and native overlay wiring before compilation."""
from pathlib import Path
import sys
root=Path(sys.argv[1])/"app/src/main"
base=root/"java/io/nekohasekai/sfa"
box=(base/"bg/BoxService.kt").read_text()
vpn=(base/"bg/VPNService.kt").read_text()
quick=(base/"secure/QuickRouting.kt").read_text()
split=(base/"secure/SplitTunnelingScreen.kt").read_text()
guard=(base/"secure/PrivacyGuard.kt").read_text()
focus=(base/"secure/PrivacyFocusService.kt").read_text()
manifest=(root/"AndroidManifest.xml").read_text()
assert box.count("PrivacyGuard.activate()")==2
assert "PrivacyGuard.prepare(service)" in box and "PrivacyGuard.verifyGate(" in box
assert "PrivacyGuard.compatibleProfile(runtime)" in box
assert "PrivacyGuard.validateProfile(content)" in box
assert "PrivacyGuard.pause()" in box
assert "PrivacyGuard.effectivePackages" in vpn
assert "!PrivacyGuard.enabled(this)" in vpn
assert "excludeNames.removeAll(PrivacyGuard.guardedPackages(this))" in vpn
assert "PrivacyGuard.isGuarded(c,pkg)" in quick
assert "PrivacyGuard.isGuarded(context,p)" in split
assert "getConnectionOwnerUid" in guard and "LEASE_MS=550L" in guard
assert "active_filters" in guard and 'tun.put("stack","gvisor")' in guard
assert "w.isActive" in focus and "w.isFocused" not in focus and "it.isFocused" in focus
assert "TYPE_APPLICATION" in focus and "root.packageName" in focus and "root.windowId != w.id" in focus
assert 'android:permission="android.permission.BIND_ACCESSIBILITY_SERVICE"' in manifest
assert manifest.count('android:name=".bg.VPNService"')==1
print("App Privacy Guard generated-source checks passed; no physical-device claim")
ui=(base/"secure/PrivacyGuardActivity.kt").read_text()
assert "Setup & test guide" in ui
assert "Allow restricted settings" in ui
assert "appSettings(packageName)" in ui
assert "Settings.ACTION_ACCESSIBILITY_SETTINGS" in ui
assert "Settings.ACTION_VPN_SETTINGS" in ui
assert "Android's system Download Manager" in ui
assert "do not certify zero leaks" in ui
print("In-app setup and diagnostics guide wiring verified")
assert 'fun reconcileUninstalled(c:Context):Int' in guard
assert 'ApplicationInfo.FLAG_INSTALLED==0' in guard
assert 'isUserUnlocked!=true' in guard
assert 'QUERY_ALL_PACKAGES' in guard
assert 'catch(_:PackageManager.NameNotFoundException)' in guard
assert 'check(save(c,existing.filterNot{it.pkg in removedNames}))' in guard
assert box.index('PrivacyGuard.reconcileUninstalled(service)') < box.index('val privacy = PrivacyGuard.enabled(service)')
assert 'selected application unavailable; review settings' in guard
print("Uninstalled-app reconciliation and fail-closed source checks passed")
assert 'PackageQueryManager.getInstalledPackages(PackageManager.GET_PERMISSIONS)' in ui
assert 'pm.getInstalledApplications(0)' in ui
assert 'guardSearchKey' in ui
assert 'mutableStateOf(false)' in ui and 'var showAll' in ui
assert ui.index('label={Text("Search installed apps")}') < ui.index('LazyColumn(Modifier.weight(1f)')
assert 'if(!loading&&!failed&&shown.isEmpty())' in ui
assert 'enabled=changed&&canEdit' in ui
assert 'val editable=Build.VERSION.SDK_INT>=29&&canEdit' in ui
print("Guard app picker: enumeration, search, visibility, refresh and disconnected-save constraints verified")

assert 'val paused=vpnStatus==Status.Stopped.ordinal' in ui
assert 'QuickRouting.savePausedPrivacyRules(this@PrivacyGuardActivity,draft)' in ui
assert 'fun savePausedPrivacyRules(json: String): String = engineLock.withLock' in box
transaction=box.split('private suspend fun savePausedPrivacyRules(json: String)',1)[1].split('private fun releasePausedGuard()',1)[0]
assert transaction.index('vpn.establishSmartGuard(added)') < transaction.index('PrivacyGuard.save(service, next)')
assert 'closeSmartGuard()' not in transaction
assert 'if (include) existing + additionalGuardPackages else existing - additionalGuardPackages' in vpn
assert 'if (name in additionalGuardPackages) throw e' in vpn
assert 'decodeInstalledRules' in guard
print("Paused Guard selection transaction and keep-protection wiring verified; device tests required")
# A live edit is separate from the paused transaction and cannot release the guard.
live=box.split('private suspend fun saveActivePrivacyRules(expectedProfileId:',1)[1].split('private suspend fun savePausedPrivacyRules(',1)[0]
assert 'engineLock.withLock' in live
assert live.index('PrivacyGuard.validateProfile(content)') < live.index('vpn.establishSmartGuard(fullCapture = true)') < live.index('PrivacyGuard.save(service, next)') < live.index('serviceReloadLocked(expectedProfileId, content)')
assert 'PrivacyGuard.isReady()' in live and 'vpn.appliedRoute(it) == 1' in live
assert 'closeSmartGuard()' not in live
assert 'fullCapture = privacyEditInProgress' in box
assert 'if (!fullCapture && Settings.perAppProxyEnabled)' in vpn
assert 'check(fileDescriptor != null && fileDescriptor !== previous)' in box
assert 'val canEdit=(stopped||vpn)' in ui
assert 'QuickRouting.saveActivePrivacyRules(this@PrivacyGuardActivity,profile,requested)' in ui
assert 'Saved and applied to the active VPN.' in ui
print("Connected Guard edit: preflight, full drop transition, persisted policy, fresh TUN, verified result and fail-closed recovery wiring checked")
# App eligibility is based on installed UID, not potentially stale permission or enabled metadata.
assert 'pm.getInstalledApplications(0).forEach{infos[it.packageName]=it}' in ui
assert 'val eligible=PrivacyGuard.selectable(this@PrivacyGuardActivity,a.pkg,a.uid)&&a.internet' not in ui
assert 'eligible&&a.internet&&a.enabled' not in ui
assert 'if(!eligible)Text("Cannot select: system, invalid or SecureTunnel UID' in ui
assert 'Internet permission not reported as granted. Selection is still allowed' in ui
assert 'require(selectable(c,pkg,u))' in guard
assert 'require(selectable(app,r.pkg,u))' in guard
print("Guard picker: permission metadata is informational; installed UID validation retained in service")

interrupt=focus.split("override fun onInterrupt()",1)[1].split("override fun onUnbind",1)[0]
assert "stopDetection()" not in interrupt
assert interrupt.index("invalidateFocus(true)") < interrupt.index("handler.post(heartbeat)")
assert "w.root ?: rootInActiveWindow" in focus
assert "PrivacyGuard.invalidateFocus(false)" in focus
assert "needsDetectorForNewRules()" in ui and "Enable foreground detection first" in ui
assert "Last confirmed foreground entry" in guard and "Last UID allow decision" in guard
print("Foreground detector recovery and setup wiring passed")

assert "active.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD" in focus
assert "snapshot.singleOrNull { it.isActive }" in focus
assert "PrivacyGuard.beginWindowCheck()" in focus
assert "check.await(40, TimeUnit.MILLISECONDS)" in guard
assert "f.checking == null && f.connected" in guard
assert "s.byUid.keys.all { uidAllowed(s,it) }" in guard
assert "PrivacyGuard.sessionCounters()" in ui
assert "Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES" in ui
assert "ComponentName(this, PrivacyFocusService::class.java)" in ui
assert "if (offline)" in ui and 'Text("Check again")' in ui
assert "Foreground detector offline" in guard
assert "setupNeeded = true" in ui and "Open App info" in ui and "stateSaver=draftSaver" in ui
assert "Intent.ACTION_SCREEN_OFF" in focus and "Intent.ACTION_USER_PRESENT" in focus
assert "!PrivacyGuard.detectorActive()" in focus and "PrivacyGuard.needsRenewal()" in focus
assert "PrivacyGuard.detectorState.collectAsState()" in ui
