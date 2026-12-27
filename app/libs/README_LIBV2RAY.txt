Built-in V2Ray / Xray Core Setup (Optional Binary)
==================================================

MWCvpn already includes the full V2Ray/Xray protocol parser (VMess, VLESS,
Trojan, Shadowsocks), Reality/TLS/WebSocket/gRPC JSON generator, QR code
import/export, subscription fetcher, live speed meter, logs page, and
background VpnService bridge.

To activate the native embedded Xray-core tunnel engine inside the APK:
1. Download `libv2ray.aar` from the official AndroidLibXrayLite releases:
   https://github.com/2dust/AndroidLibXrayLite/releases
2. Place `libv2ray.aar` into this folder:
   app/libs/libv2ray.aar
3. Sync Gradle and rebuild the app in Android Studio.

The GitHub Actions workflow downloads the latest official `libv2ray.aar`
automatically. It also builds bundled `libtun2socks.so` and `libdnstt.so`
executables for arm64-v8a, armeabi-v7a, and x86_64.

app/build.gradle.kts is already configured to automatically bundle any
*.aar and *.jar files placed in app/libs/.

Note: Without libv2ray.aar, the app still compiles and runs cleanly:
- DNS Shield (No VPS) and App Firewall (No VPS) work fully out of the box.
- V2Ray config import, QR scan/image import, QR save, ping test, JSON export,
  and one-tap launch into v2rayNG / Hiddify / NekoBox all work immediately.
