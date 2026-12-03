# TripleLink 0.3.0 — Android local multi-network routing

This version replaces the prior remote TLS relay in the default app with a local VPN / authenticated SOCKS5 forwarding engine. No remote server or server credentials are required. The old Python relay remains only as a legacy source reference.

- Android 13+; arm64-v8a and x86_64. Native TUN engine: [HevSocks5Tunnel](https://github.com/heiher/hev-socks5-tunnel), pinned to release 2.20.0 commit 75dbc1e9ace6c70d3d1b94df7c283efe1de7effc, MIT license. Recursive submodules are pinned by that commit; notices are included in the APK.
- TCP connections and UDP associations rotate among actual validated, distinct underlying cellular/Wi-Fi interfaces using Android network-bound sockets. Failed TCP connection attempts try other available routes. Existing flows cannot migrate seamlessly across IP changes.
- No fake traffic or link-count claims; the interface shows available links, recent real payload traffic, active sessions and byte counters. This is per-flow load balancing, not per-packet remote bandwidth bonding. It does not encrypt otherwise unencrypted traffic or hide the client's public IP.
- The SOCKS5 listener is loopback-only with a random per-service credential. DNS uses Cloudflare public resolvers. Normal TLS connections remain end-to-end.
- Start once in the app, grant Android VPN and nearby Wi-Fi permissions, connect the two saved Wi-Fi networks if supported, and turn on the system's dual-WLAN / network-acceleration mode. Enable Android always-on VPN and the OEM autostart/background permission as appropriate. The user can stop the app and disable always-on VPN. Boot events and device-protected preference storage support restarting; early-boot availability still depends on Android, network availability, and vendor policies. An app cannot enable the privileged Wi-Fi multi-internet mode by itself.
- Independent HTTPS speed test remains available when local routing is stopped. The current route speed test measures actual throughput, not a sum of advertised link speeds.
- Mobile data and battery consumption may increase. All paths unavailable: release local tunnel and retry. System lockdown VPN can independently block fallback.
- Build with GitHub Actions using Google SDK and NDK. SDK 37 if obtainable, else API 36. The public CI produces an unsigned release for offline signing. Never upload private signing keys or passwords. Debug builds use a separate package name; unsigned artifacts are not installable.
- Host tests cover SOCKS authentication, route assignment, TCP/UDP payload forwarding and byte counters; prior speed and relay tests remain. Passing host tests and compiling native code does NOT prove Android VPN connectivity, reboot persistence or simultaneous three-interface routing on physical hardware. Those must be validated on a real device before calling this a production-verified release.

Official documentation:
- https://source.android.com/docs/core/connect/wifi-sta-sta-concurrency
- https://developer.android.com/develop/connectivity/vpn
