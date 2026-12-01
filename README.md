# SecureTunnel Companion v0.1.1

This is a VPN diagnostic companion, not a VPN client. It uses no third-party Android dependencies. An existing VPN such as sing-box is required. The IP check contacts ipinfo.io; it may receive the actual IP if the VPN is inactive or excludes this app. The explicit direct-connection probe may expose the real IP to ipinfo.io. Failure is inconclusive, and even a successful connection only indicates possible bypass for this app. This does not certify DNS/IPv6 leak protection or system-wide lockdown. Locale suggestions are heuristic, not security requirements. Location status is only the device toggle, not physical location.

The WebView denies location/camera/microphone permissions, disables cookies and DOM storage, requests no cache, and attempts to clear stored data on normal exit. It is not a guaranteed private or anonymous browser; process termination may prevent cleanup and websites can fingerprint it. Its optional Accept-Language header is only applied to explicitly loaded URLs, not guaranteed for all requests.

## GitHub Releases
The workflow builds using JDK 17, Gradle 8.9, AGP 8.5.2, Kotlin 1.9.24 and Android SDK 34. On a main-branch push or manual main-branch run, it verifies the debug APK signature, computes a SHA-256 checksum, uploads artifacts and creates a prerelease with the APK and checksum. Repository Actions and release creation must be allowed. Install only after a successful workflow and download app-debug.apk from Releases. Standard ephemeral CI debug signing keys may vary between runs; upgrading may require uninstalling the previous debug APK (loses local data). No production signing is configured.

## Phase 2
Not implemented. A separate fork of official sing-box-for-android, license compliance, verified libbox integration and device leak testing are required.
