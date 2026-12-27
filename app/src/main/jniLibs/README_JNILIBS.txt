Native Tunnel Binaries (Optional)
==================================
Native engines matching each device ABI are built automatically by GitHub Actions:

- app/src/main/jniLibs/arm64-v8a/libtun2socks.so
- app/src/main/jniLibs/arm64-v8a/libdnstt.so
- app/src/main/jniLibs/armeabi-v7a/libtun2socks.so
- app/src/main/jniLibs/armeabi-v7a/libdnstt.so
- app/src/main/jniLibs/x86_64/libtun2socks.so
- app/src/main/jniLibs/x86_64/libdnstt.so

If a binary is omitted for your phone ABI, MWCvpn still compiles cleanly and uses DNS Shield, SNI Tunnel, App Firewall, and libv2ray.aar (if placed in app/libs/libv2ray.aar).
