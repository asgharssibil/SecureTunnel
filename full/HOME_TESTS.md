# Android Home redesign

This branch is based on main at 3616a2b. Use the Android overlay in full/. The standalone companion app is outside this build. The engine, release number, signing setup and update channel are unchanged.

## Navigation

- The main control adds a first profile, opens existing profiles if none is selected, or controls the service. When the service is running, a missing profile never turns Disconnect into Add.
- Profile opens selection, sharing, deletion and refresh for remote subscriptions. Server opens offline selection or the live proxy list. A profile without a selector can still connect.
- The shield opens App Privacy Guard. Tools & diagnostics contains VPN protection, routing, connection details, monitoring, battery settings, sharing, subscription management and the privacy center.
- The connection label describes service state. Internet reachability and a matching exit address require independent checks.

## JVM and source checks

From the repository root, set CLIENT to a fresh checkout of sing-box-for-android at f8d872366f15945f2bde7ebd2f8c47079ff36494. Applying the overlay modifies that checkout. Use Kotlin 2.2 or newer and a JDK.

```sh
set -e
kotlinc full/HomeState.kt full/HomeStateTest.kt \
    "$CLIENT/app/src/main/java/io/nekohasekai/sfa/constant/Status.kt" \
    -include-runtime -d /tmp/secure-home-tests.jar
java -jar /tmp/secure-home-tests.jar
python3 full/apply.py "$CLIENT"
for check in full/verify_*.py; do python3 "$check" "$CLIENT"; done
```

## Pending device checks

1. On a clean install, try link, paste, QR and file import. Cancel each picker and verify that it can reopen. With an empty clipboard, verify that a typed configuration survives Paste.
2. On a small screen with enlarged fonts and in landscape, reach every profile action and import option. Check long names and rotate with Tools open. Back should return from a detail page to Tools and then Home.
3. Switch profiles, select a server offline and reconnect. Verify the actual server on connection. Check group latency tests and a single native server test. Confirm that stale servers and rates disappear on profile changes.
4. Trigger a refresh failure while scrolled down. Check that the message is visible, can be dismissed, and contains no subscription data. Try manual and daily refresh separately.
5. Check native and compatible engines, screen lock and return, network changes, failed connection, system VPN permission denial, Smart Guard pause and explicit release. Check warnings with lockdown and a bypass list. Follow PRIVACY_GUARD_DEVICE_TESTS.md before a release.
6. Verify that exit checks require consent. Check the VPN handoff confirmation and cancel it. Verify the existing app upgrade path with saved profiles before publishing.

## 0.13.11 candidate

- The Home warning opens App Privacy Guard when a foreground-only rule exists without a connected detector. Check the selected app card for the settings shortcut. Verify off, enabled but not connected, and connected states. Returning from Settings should update both screens. No permission is granted by the app.
- A manual exit refresh should start a new measurement without re-binding VPN controls. Check the visible progress, final result and time. A configured backup is used only if IPinfo fails on the same active VPN. The default is off. Turning off automatic checks also clears backup consent.
- Use only a non-sensitive test profile for device checks. Confirm no request without a VPN. Change networks while checking and verify stale results disappear. Cloudflare sees the request IP if the user opts in. This backup reports only IP and country, so city and timezone may be unavailable.
- ExitProbeTest.kt uses local fixtures. Compile it with ExitProbe.kt and the Kotlin coroutines and org.json JVM dependencies, then run io.nekohasekai.sfa.secure.ExitProbeTestKt. It does not need a network connection.
