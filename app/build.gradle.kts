import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.hallan.hotmanager"
    compileSdk = 35
    ndkVersion = "26.1.10909125"

    defaultConfig {
        applicationId = "com.hallan.hotmanager"
        minSdk = 23
        targetSdk = 35
        versionCode = 26
        versionName = "7.0"

        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
        }
        externalNativeBuild {
            cmake {
                cppFlags += "-std=c++17"
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    signingConfigs {
        create("release") {
            val envStoreFile = System.getenv("HALLAN_STORE_FILE")?.takeIf { it.isNotBlank() }
            if (envStoreFile != null) {
                storeFile = file(envStoreFile)
                storePassword = System.getenv("HALLAN_STORE_PASS")
                keyAlias = System.getenv("HALLAN_KEY_ALIAS")
                keyPassword = System.getenv("HALLAN_KEY_PASS")
            } else {
                val ks = rootProject.file("keystore.properties")
                if (ks.exists()) {
                    val props = Properties().apply {
                        ks.inputStream().use { load(it) }
                    }
                    val sf = props.getProperty("storeFile")
                    if (!sf.isNullOrBlank()) {
                        storeFile = file(sf)
                        storePassword = props.getProperty("storePassword")
                        keyAlias = props.getProperty("keyAlias")
                        keyPassword = props.getProperty("keyPassword")
                    }
                }
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            val relSigning = signingConfigs.getByName("release")
            if (relSigning.storeFile != null) {
                signingConfig = relSigning
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = true
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
            excludes += setOf("**/.gitkeep", "**/README_JNILIBS.txt")
        }
        resources {
            excludes += setOf(
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE*",
                "META-INF/NOTICE*",
                "META-INF/INDEX.LIST",
                "META-INF/*.kotlin_module"
            )
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation(fileTree(mapOf("dir" to "libs", "include" to listOf("*.aar", "*.jar"))))
    implementation("androidx.media3:media3-exoplayer:1.4.1")
    implementation("androidx.media3:media3-ui:1.4.1")
    implementation("androidx.media3:media3-session:1.4.1")
    implementation("androidx.media3:media3-common:1.4.1")
    implementation("androidx.media3:media3-transformer:1.4.1")
    implementation("androidx.media3:media3-effect:1.4.1")
    implementation("org.apache.commons:commons-compress:1.26.2") // 7z, tar, gz, bz2, xz
    implementation("org.tukaani:xz:1.9")
    implementation("com.github.junrar:junrar:7.5.5") // rar
    implementation("com.google.android.gms:play-services-ads:23.6.0") // Google AdMob
    implementation("com.google.zxing:core:3.5.3") // QR code for MWC SHARE
    implementation("com.google.android.gms:play-services-code-scanner:16.1.0") // QR scanner for MWC SHARE
    implementation("com.google.android.ump:user-messaging-platform:2.2.0") // Google consent form (EU/UK)
    implementation("commons-net:commons-net:3.11.1") // FTP / FTPS
    implementation("com.github.mwiede:jsch:0.2.20") // SFTP (SSH)
    implementation("com.hierynomus:smbj:0.13.0") // SMB2 / SMB3 (Windows & LAN shares)
    implementation("com.google.android.gms:play-services-auth:21.2.0") // Google sign-in for Drive
    implementation("net.lingala.zip4j:zip4j:2.11.5") // password-protected zip (ZipCrypto + AES)
    implementation("com.android.tools.build:apksig:8.5.0")
    // Offline On-Device AI (ML Kit bundled models — no internet, no API keys)
    implementation("com.google.mlkit:segmentation-selfie:16.0.0-beta6")
    implementation("com.google.mlkit:text-recognition:16.0.1")
    implementation("com.google.mlkit:image-labeling:17.0.9")
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.4")
    testImplementation("junit:junit:4.13.2")
}
