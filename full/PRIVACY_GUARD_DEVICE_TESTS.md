# App Privacy Guard — release validation matrix

Do not mark device protection certified from compilation, source assertions, or simulated packet relay tests. Use an owned test server with timestamps and non-sensitive traffic. Use a second control app that is not selected.

- Android 12, 13, 14, 15, 16, 17 / One UI including S25 FE, VPN permission granted and Accessibility disabled/enabled/revoked.
- Generated VLESS/VMess/Trojan/Shadowsocks/Hysteria2, compatible WireGuard, native AmneziaWG. Include/Exclude/Off split modes, shared UID, Chrome direct toggle, custom profile rejection.
- Foreground TCP streaming and UDP/QUIC exchange; Home, app switch, Recents, notification panel, screen lock/off, reopen, detector force stop/permission revoke. Measure server arrivals and packet gate counts. Test both directions. A socket remaining open with no app packets is distinct from closed proxy associations.
- Wi-Fi, cellular, Wi-Fi-to-cellular and cellular-to-Wi-Fi; server change, subscription refresh, profile reload, both engine handovers; VPN crash, process death, restart, reboot, VPN revoke. Validate protected apps never go direct with Android Lockdown. Test without Lockdown to document OS-level gaps; never mark that mode fail-closed after a full VPN stop.
- System resolver, encrypted DNS, ambiguous UDP owner, IPv4/IPv6, malformed/fragments; monitor unrelated app behavior. Unknown ownership is deliberately denied, so do not claim perfect isolation if resolver attribution is shared.
- Location fine/coarse/background/nearby permissions: compare UI to Android Settings, manually revoke permissions, verify no false assertion of GPS blocking.
- Test signed upgrade from v0.12.14, import/share QR, Proxies scrolling, quick Chrome routing for unguarded Chrome, Smart and Strict Kill Switch, subscription refresh, selection and update.
- Verify battery impact and throughput under sustained traffic. No network endpoints or payloads are retained by the guard diagnostics.

Stable release gate: successful CI + actual device evidence of supported behavior; unresolved limitations are displayed and documented.

## Foreground sending regression on the Android test branch

1. Confirm detector connected, VPN connected and gate attached. Use a single test app with foreground-only access. Note the UID counters before the test.
2. Open that app, bring up the keyboard, type and send one non-sensitive test message. Keep the app in focus. Repeat after hiding the keyboard. Existing connections should survive an ordinary same-app window refresh.
3. Switch to another app, lock the screen, open Recents and the notification shade. Verify traffic is denied in each case. Test keyboard interaction with the second app. Confirm that the first app stays blocked.
4. Return to the Guard panel. Its own window has focus, so the protected app should now show a background block. Check the previous foreground and allow timestamps and window check timeouts. A policy allow decision does not prove delivery to the server.
5. Repeat with a second protected app. Compare device-wide owner lookup failures and system DNS port blocks. These totals cannot identify an originating app. Unknown owners and ambiguous delegated traffic remain restricted.
