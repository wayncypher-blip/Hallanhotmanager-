# Hallan Hot Manager R8 / ProGuard rules
# Keep JNI NativeBridge and progress callback interface invoked from native-lib.cpp
-keep class com.hallan.hotmanager.NativeBridge { *; }
-keep interface com.hallan.hotmanager.Cb { *; }
-keep class * implements com.hallan.hotmanager.Cb { *; }

# Keep archive & network libraries reflection targets
-dontwarn org.apache.commons.compress.**
-dontwarn com.github.junrar.**
-dontwarn com.jcraft.jsch.**
-dontwarn org.apache.commons.net.**
-dontwarn net.lingala.zip4j.**
-keep class com.github.junrar.** { *; }
-keep class com.jcraft.jsch.** { *; }
-keep class net.lingala.zip4j.** { *; }

# Keep Media3 & AdMob/UMP callbacks
-keepclassmembers class * extends androidx.media3.session.MediaSessionService { *; }
-keep class com.google.android.gms.ads.** { *; }
-keep class com.google.android.ump.** { *; }
-dontwarn com.google.android.gms.auth.**

# Keep APK Studio apksig v1/v2/v3 signer & verifier
-dontwarn com.android.apksig.**
-keep class com.android.apksig.** { *; }

# Preserve annotations, generics & WebView JavaScriptInterface bridge (MwcBrowserActivity)
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# Keep optional V2Ray / Go native tunnel library classes if bundled in libs/
-keep class libv2ray.** { *; }
-dontwarn libv2ray.**
-keep class go.** { *; }
-dontwarn go.**

# Keep APPLock & Split APK Receivers / Services / DeviceAdmin / Tile
-keep class com.hallan.hotmanager.MwcDeviceAdminReceiver { *; }
-keep class com.hallan.hotmanager.MwcAppLockAccessibilityService { *; }
-keep class com.hallan.hotmanager.AppLockService { *; }
-keep class com.hallan.hotmanager.AppLockTileService { *; }
-keep class com.hallan.hotmanager.AppLockNewAppReceiver { *; }
-keep class com.hallan.hotmanager.SplitApkStatusReceiver { *; }

# Keep SMBj (Windows / LAN SMB2/SMB3 share client) & its optional crypto/event deps
-keep class com.hierynomus.** { *; }
-dontwarn com.hierynomus.**
-dontwarn org.bouncycastle.**
-dontwarn net.engio.mbassy.**
-dontwarn javax.security.**
-dontwarn org.slf4j.**
