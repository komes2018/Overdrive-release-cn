import java.security.KeyFactory
import java.security.MessageDigest
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

tasks.matching { it.name.contains("CMake") || it.name.contains("ExternalNative") }.configureEach {
    dependsOn("downloadOpenCV", "downloadFastCam")
}

// OpenCV-mobile version for surveillance module (minimal build, ~3MB vs ~20MB)
// https://github.com/nihui/opencv-mobile
val opencvMobileVersion = "4.10.0"
val opencvMobileSha256 = "ddc9d8479f29a978a732826257671a5c28abeb4639b66b899c13dee39710a643"
tasks.register("downloadOpenCV") {
    val opencvDir = file("src/main/cpp/opencv")
    
    doLast {
        val libDir = file("${opencvDir}/lib/arm64-v8a")
        libDir.mkdirs()
        val includeDir = file("${opencvDir}/include")
        
        // opencv-mobile uses static library (.a)
        val staticLib = file("${libDir}/libopencv_core.a")
        
        if (!staticLib.exists()) {
            println("Downloading opencv-mobile ${opencvMobileVersion} for Android...")
            
            // Correct URL format: /releases/download/v29/
            val zipUrl = "https://github.com/nihui/opencv-mobile/releases/download/v29/opencv-mobile-${opencvMobileVersion}-android.zip"
            val zipFile = file("${opencvDir}/opencv-mobile-android.zip")
            
            try {
                // Download opencv-mobile
                println("Downloading from: $zipUrl")
                ant.invokeMethod("get", mapOf(
                    "src" to zipUrl,
                    "dest" to zipFile.absolutePath
                ))
                
                if (zipFile.exists() && zipFile.length() > 100000) {
                    val actualSha256 = MessageDigest.getInstance("SHA-256")
                        .digest(zipFile.readBytes())
                        .joinToString("") { b -> "%02x".format(b) }
                    if (!actualSha256.equals(opencvMobileSha256, ignoreCase = true)) {
                        zipFile.delete()
                        throw GradleException(
                            "opencv-mobile SHA-256 mismatch: expected=$opencvMobileSha256 actual=$actualSha256"
                        )
                    }
                    println("✓ opencv-mobile SHA-256 verified ($actualSha256)")
                    println("Extracting opencv-mobile (${zipFile.length() / 1024 / 1024}MB)...")
                    
                    ant.invokeMethod("unzip", mapOf(
                        "src" to zipFile.absolutePath,
                        "dest" to opencvDir.absolutePath
                    ))
                    
                    // List extracted contents for debugging
                    opencvDir.listFiles()?.forEach { println("  Found: ${it.name}") }
                    
                    // opencv-mobile extracts to opencv-mobile-VERSION-android/
                    val extractedDir = file("${opencvDir}/opencv-mobile-${opencvMobileVersion}-android")
                    
                    if (extractedDir.exists()) {
                        // Copy arm64-v8a static libs
                        val extractedLibDir = file("${extractedDir}/arm64-v8a/lib")
                        if (extractedLibDir.exists()) {
                            extractedLibDir.listFiles()?.forEach { f ->
                                println("  Copying lib: ${f.name}")
                                f.copyTo(file("${libDir}/${f.name}"), overwrite = true)
                            }
                            println("✓ opencv-mobile libraries copied")
                        } else {
                            println("⚠ Lib dir not found: ${extractedLibDir}")
                        }
                        
                        // Copy headers
                        val extractedInclude = file("${extractedDir}/arm64-v8a/include")
                        if (extractedInclude.exists()) {
                            if (includeDir.exists()) includeDir.deleteRecursively()
                            extractedInclude.copyRecursively(includeDir, overwrite = true)
                            println("✓ opencv-mobile headers copied")
                        } else {
                            println("⚠ Include dir not found: ${extractedInclude}")
                        }
                        
                        // Cleanup
                        zipFile.delete()
                        extractedDir.deleteRecursively()
                        
                        println("✓ opencv-mobile ${opencvMobileVersion} installed (~3MB vs ~20MB)")
                    } else {
                        println("⚠ Extracted dir not found: ${extractedDir}")
                        println("  Available: ${opencvDir.listFiles()?.map { it.name }}")
                    }
                } else {
                    println("⚠ Download failed or file too small: ${zipFile.length()} bytes")
                }
            } catch (e: GradleException) {
                throw e
            } catch (e: Exception) {
                if (System.getenv("CI") == "true") {
                    throw GradleException("opencv-mobile download failed in CI: ${e.message}", e)
                }
                println("⚠ opencv-mobile download failed: ${e.message}")
                e.printStackTrace()
            }
        } else {
            println("✓ opencv-mobile found at ${libDir}")
        }
    }
}

// Check surveillance dependencies before build
tasks.register("checkSurveillanceDeps") {
    dependsOn("downloadOpenCV", "downloadFastCam")
}

// Ensure fast_cam precompiled binaries are present before CMake build
tasks.register("downloadFastCam") {
    val jniLib = file("src/main/jniLibs/arm64-v8a/libfast_cam_client.so")
    val assetBin = file("src/main/assets/dilink5/fast_cam_capture")
    val header = file("src/main/cpp/include/fast_cam_bridge.h")

    doLast {
        if (!jniLib.exists() || !assetBin.exists() || !header.exists()) {
            val relArchive = rootProject.file("releases/overdrive_fast_cam_release.tar.gz")
            val localArchive = if (relArchive.exists()) relArchive else rootProject.file("frame_grabber_light/release/overdrive_fast_cam_release.tar.gz")
            val altLocal = rootProject.file("frame_grabber_light/fast_cam_capture")

            if (localArchive.exists()) {
                println("Extracting fast_cam binaries from local release archive: ${localArchive.absolutePath}")
                ant.invokeMethod("untar", mapOf(
                    "src" to localArchive.absolutePath,
                    "dest" to layout.buildDirectory.dir("fast_cam_unpack").get().asFile.absolutePath,
                    "compression" to "gzip"
                ))
                val tempDir = layout.buildDirectory.dir("fast_cam_unpack").get().asFile
                val unpackedLib = file("${tempDir}/jniLibs/arm64-v8a/libfast_cam_client.so")
                if (unpackedLib.exists()) {
                    jniLib.parentFile.mkdirs()
                    unpackedLib.copyTo(jniLib, overwrite = true)
                }
                val unpackedBin = file("${tempDir}/bin/fast_cam_capture")
                if (unpackedBin.exists()) {
                    assetBin.parentFile.mkdirs()
                    unpackedBin.copyTo(assetBin, overwrite = true)
                }
                val unpackedH = file("${tempDir}/include/fast_cam_bridge.h")
                if (unpackedH.exists()) {
                    header.parentFile.mkdirs()
                    unpackedH.copyTo(header, overwrite = true)
                }
                println("✓ fast_cam binaries unpacked and configured successfully")
            } else if (altLocal.exists()) {
                println("Copying fast_cam binaries from local fast_cam_capture directory...")
                val libSrc = file("${altLocal}/jniLibs/arm64-v8a/libfast_cam_client.so")
                val binSrc = file("${altLocal}/bin/fast_cam_capture")
                val hSrc = file("${altLocal}/include/fast_cam_bridge.h")
                if (libSrc.exists()) {
                    jniLib.parentFile.mkdirs()
                    libSrc.copyTo(jniLib, overwrite = true)
                }
                if (binSrc.exists()) {
                    assetBin.parentFile.mkdirs()
                    binSrc.copyTo(assetBin, overwrite = true)
                }
                if (hSrc.exists()) {
                    header.parentFile.mkdirs()
                    hSrc.copyTo(header, overwrite = true)
                }
                println("✓ fast_cam binaries synchronized from source project")
            } else {
                println("Downloading fast_cam binaries from GitHub release...")
                val releaseUrl = "https://github.com/francescodoffizi/Overdrive-release/releases/download/fast_cam_v1.0/overdrive_fast_cam_release.tar.gz"
                val dlFile = layout.buildDirectory.file("overdrive_fast_cam_release.tar.gz").get().asFile
                dlFile.parentFile.mkdirs()
                try {
                    ant.invokeMethod("get", mapOf("src" to releaseUrl, "dest" to dlFile.absolutePath))
                    if (dlFile.exists() && dlFile.length() > 1000) {
                        ant.invokeMethod("untar", mapOf(
                            "src" to dlFile.absolutePath,
                            "dest" to layout.buildDirectory.dir("fast_cam_unpack").get().asFile.absolutePath,
                            "compression" to "gzip"
                        ))
                        val tempDir = layout.buildDirectory.dir("fast_cam_unpack").get().asFile
                        file("${tempDir}/jniLibs/arm64-v8a/libfast_cam_client.so").copyTo(jniLib, overwrite = true)
                        file("${tempDir}/bin/fast_cam_capture").copyTo(assetBin, overwrite = true)
                        file("${tempDir}/include/fast_cam_bridge.h").copyTo(header, overwrite = true)
                        println("✓ fast_cam binaries downloaded and configured successfully")
                    }
                } catch (e: Exception) {
                    println("⚠ Could not download fast_cam binaries: ${e.message}")
                }
            }
        } else {
            println("✓ fast_cam precompiled binaries present")
        }
    }
}


// Task to extract web assets to /data/local/tmp/web on device
// Run: ./gradlew :app:extractWebAssets
tasks.register("extractWebAssets") {
    description = "Extracts web assets from APK to /data/local/tmp/web on connected device"
    group = "deployment"
    
    doLast {
        val webSrcDir = file("src/main/assets/web")
        if (!webSrcDir.exists()) {
            println("⚠ No web assets found at ${webSrcDir}")
            return@doLast
        }
        
        println("Extracting web assets to device...")
        
        // Create target directory
        exec {
            commandLine("adb", "shell", "mkdir", "-p", "/data/local/tmp/web/shared")
        }
        exec {
            commandLine("adb", "shell", "mkdir", "-p", "/data/local/tmp/web/local")
        }
        
        // Push files. The device path has to use forward slashes whatever the
        // host separator is, or a Windows run pushes files literally named
        // "local\live-view.html" and never updates the real nested ones.
        webSrcDir.walkTopDown().filter { it.isFile }.forEach { file ->
            val relativePath = file.relativeTo(webSrcDir).invariantSeparatorsPath
            val targetPath = "/data/local/tmp/web/${relativePath}"
            println("  → ${relativePath}")
            exec {
                commandLine("adb", "push", file.absolutePath, targetPath)
            }
        }
        
        println("✓ Web assets extracted to /data/local/tmp/web/")
    }
}

android {
    signingConfigs {
        // Permanent fixed signing config — used by ALL build types so every CI build
        // produces the same certificate fingerprint, enabling `pm install -r` upgrades
        // without an uninstall/reinstall cycle.
        val ksPath = System.getenv("KEYSTORE_FILE")
        val ksFile = if (!ksPath.isNullOrBlank()) file(ksPath) else file("release.keystore")
        val ksPass = System.getenv("KEYSTORE_PASSWORD")?.takeUnless { it.isBlank() }
        val kAlias = System.getenv("KEY_ALIAS")?.takeUnless { it.isBlank() } ?: "overdrive-release"
        val kPass  = System.getenv("KEY_PASSWORD")?.takeUnless { it.isBlank() }

        val hasSigningConfig = ksFile.exists() && ksPass != null && kPass != null
        println(">>> [AGP Signing] ksFile: ${ksFile.absolutePath} (exists=${ksFile.exists()}, configured=$hasSigningConfig)")
        if (ksFile.exists() && !hasSigningConfig) {
            println("⚠ [AGP Signing] Keystore found, but KEYSTORE_PASSWORD / KEY_PASSWORD env vars are not set; skipping custom signing config.")
        }
        println(">>> [AGP Signing] keyAlias: $kAlias")

        create("release") {
            if (hasSigningConfig) {
                storeFile     = ksFile
                storePassword = ksPass
                keyAlias      = kAlias
                keyPassword   = kPass
            }
        }

        getByName("debug") {
            if (hasSigningConfig) {
                storeFile     = ksFile
                storePassword = ksPass
                keyAlias      = kAlias
                keyPassword   = kPass
            }
        }
    }
    namespace = "com.overdrive.app"
    compileSdk = 36
    buildToolsVersion = "36.0.0"
    ndkVersion = "26.1.10909125"

    defaultConfig {
        applicationId = "com.overdrive.app"
        // minSdk=28 required for Image.getHardwareBuffer() — the ImageReader
        // zero-copy camera path uses it to bypass SurfaceFlinger throttling.
        // targetSdk pinned at 25 to keep app_process daemon behavior stable
        // (newer targetSdks tighten background restrictions).
        minSdk = 28
        targetSdk = 25
        // Release identity is the build's TRUE self-identity (BuildConfig), used
        // by AppUpdater.getInstalledVersion() => "<channel>-v<versionName>" and
        // every surface that falls back to it (About row, post-update toast,
        // /status when VERSION_FILE is absent). It MUST track the real shipped
        // release, otherwise BuildConfig goes stale against the GitHub builds
        // (the "About shows 26.0 / version mismatch" class of bugs). Driven by
        // Gradle properties so the release/braveheart pipeline stamps the real
        // value (e.g. `-PoverdriveVersionName=27.4 -PoverdriveVersionCode=12`)
        // without a source edit per release; the defaults track the current
        // rolling head so a plain local build is still accurate.
        versionCode = (project.findProperty("overdriveVersionCode") as? String)?.toIntOrNull() ?: 51200
        versionName = (project.findProperty("overdriveVersionName") as? String) ?: "51.2.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        resourceConfigurations += listOf("zh", "zh-rCN", "zh-rTW", "en")
        
        // Note: abiFilters removed - using splits.abi instead for size optimization

        externalNativeBuild { cmake { cppFlags += "-std=c++17" } }

        // Default diagnostics fields (overridden per buildType). LOG_CAPTURE gates the
        // in-app file logging; LOG_UPLOAD_URL is the Cloudflare Worker endpoint for
        // one-tap diagnostic bundle uploads. Defaults to overdrive.komes2018.cloud/logs
        // so debug/release/braveheart builds all support retrieval-code uploads; pass
        // -PoverdriveLogUploadUrl="" to opt out.
        val defaultLogUploadUrl = (project.findProperty("overdriveLogUploadUrl") as? String)?.trim()
            ?: "https://overdrive.komes2018.cloud/logs"
        buildConfigField("boolean", "LOG_CAPTURE", "false")
        buildConfigField("String", "LOG_UPLOAD_URL", "\"$defaultLogUploadUrl\"")
    }

    buildFeatures {
        buildConfig = true
        aidl = true
    }

    lint {
        // This stops the build from failing due to the old targetSdk 28
        checkReleaseBuilds = false
        abortOnError = false
        disable += "ExpiredTargetSdkVersion"
    }
    
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    buildTypes {
        release {
            // Enable minification and shrinking for release builds
            isMinifyEnabled = true
            isShrinkResources = true
            
            // Auto-detect if DaemonLogConfig has any logging flags enabled.
            // When ALL flags are false (production): include proguard-rules-strip-logs.pro
            //   → R8 strips all log calls from bytecode
            // When ANY flag is true (debug build): exclude proguard-rules-strip-logs.pro
            //   → log calls stay in bytecode, DaemonLogConfig controls which tags write to disk
            val logConfigFile = file("src/main/java/com/overdrive/app/logging/DaemonLogConfig.java")
            val loggingEnabled = if (logConfigFile.exists()) {
                val content = logConfigFile.readText()
                val enableAllMatch = Regex("""public static final boolean ENABLE_ALL\s*=\s*true""").containsMatchIn(content)
                val anyFlagTrue = Regex("""public static final boolean (?!ANY_LOGGING_ENABLED)\w+\s*=\s*true""").containsMatchIn(content)
                enableAllMatch || anyFlagTrue
            } else false
            
            val proguardFilesList = mutableListOf(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                file("proguard-rules.pro")
            )
            if (loggingEnabled) {
                // Logging enabled: do NOT include strip-logs → log calls survive R8
                println("⚠ DaemonLogConfig: Logging ENABLED — DaemonLogger file logging kept, console still stripped")
            } else {
                // Production: include strip-logs → R8 removes all log calls
                proguardFilesList.add(file("proguard-rules-strip-logs.pro"))
            }
            // Console logging (android.util.Log, System.out/err) is ALWAYS stripped in
            // release builds, independent of the DaemonLogConfig file-logging flags above.
            // (loggingEnabled only governs DaemonLogger FILE logging via strip-logs.)
            // Optional: this ruleset is not part of the open-source tree, so only add it
            // when present. Without it the build still succeeds — console calls simply
            // survive R8 instead of being stripped.
            val stripConsole = file("proguard-rules-strip-console.pro")
            if (stripConsole.exists()) proguardFilesList.add(stripConsole)
            proguardFiles(*proguardFilesList.toTypedArray())
            
            signingConfig = signingConfigs.getByName("release")
            
            // Update channel: "alpha" for release builds (checks alpha tag on GitHub)
            buildConfigField("String", "UPDATE_CHANNEL", "\"alpha\"")
        }
        debug {
            isMinifyEnabled = false

            // Explicitly use the debug signingConfig which has been configured with our permanent keystore
            signingConfig = signingConfigs.getByName("debug")

            // Debug builds match alpha channel by default, customizable via -PoverdriveUpdateChannel
            val debugChannel = (project.findProperty("overdriveUpdateChannel") as? String) ?: "alpha"
            buildConfigField("String", "UPDATE_CHANNEL", "\"$debugChannel\"")
        }
        // Braveheart: the rolling/bleeding-edge channel, shipped as a RELEASE build but
        // with diagnostics ON so braveheart customers can upload complete per-daemon
        // logs. initWith(release) inherits minify/shrink/signing; we reset proguardFiles
        // to the base rules WITHOUT the log-stripping file so logcat + DaemonLogger file
        // calls survive R8 regardless of DaemonLogConfig flags.
        create("braveheart") {
            initWith(getByName("release"))
            // initWith copies release's proguardFiles (which may include strip-logs).
            // Reset and re-add ONLY the base rules — WITHOUT strip-logs — so logging
            // survives R8 in braveheart. (proguard-rules.pro has no log-stripping rules.)
            setProguardFiles(emptyList<Any>())
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                file("proguard-rules.pro")
            )
            // Release signing carries over via initWith; set explicitly so a future
            // release-block change can't silently drop it.
            signingConfig = signingConfigs.getByName("release")
            // Rolling channel + diagnostics on.
            buildConfigField("String", "UPDATE_CHANNEL", "\"braveheart\"")
            buildConfigField("boolean", "LOG_CAPTURE", "true")
            // Cloudflare Worker that stashes an uploaded diagnostic bundle and returns a
            // short retrieval code. Keep in sync with defaultConfig so braveheart does
            // not blank out the default endpoint when no Gradle property is passed.
            val braveheartLogUploadUrl = (project.findProperty("overdriveLogUploadUrl") as? String)?.trim()
                ?: "https://overdrive.komes2018.cloud/logs"
            buildConfigField("String", "LOG_UPLOAD_URL", "\"$braveheartLogUploadUrl\"")
        }
    }
    
    // Split APKs by ABI - creates smaller APKs per architecture
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a")  // Only arm64 for BYD
            isUniversalApk = false  // Don't create universal APK
        }
    }
    
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    kotlinOptions { jvmTarget = "11" }
    
    packaging {
        resources {
            excludes += listOf(
                "META-INF/LICENSE.md",
                "META-INF/LICENSE-notice.md",
                "META-INF/NOTICE.md",
                "META-INF/AL2.0",
                "META-INF/LGPL2.1",
                "META-INF/DEPENDENCIES",
                "META-INF/INDEX.LIST",
                "META-INF/*.kotlin_module"
            )
            // Both paho.mqttv3 and paho.mqttv5 jars ship the same i18n
            // bundle.properties — pick first to silence the merge conflict.
            // The file is OSGi metadata, never read at runtime in our setup.
            pickFirsts += listOf(
                "bundle.properties"
            )
        }
        // Exclude unnecessary native libs from dependencies
        jniLibs {
            // CRITICAL: Compresses .so files in the APK (saves ~20MB+)
            useLegacyPackaging = true

            // libtailscale.so is a UPX-packed Android executable intentionally
            // disguised as a JNI library so PackageManager extracts it. Running
            // llvm-strip after UPX rewrites the tested payload and removes UPX's
            // integrity metadata, so package this one file byte-for-byte.
            keepDebugSymbols += "**/libtailscale.so"
            // libwireguard.so (wgproxy) is UPX-packed the same way
            keepDebugSymbols += "**/libwireguard.so"

            // Keep only arm64-v8a (You already have this, but good to keep)
            excludes += listOf(
                "lib/armeabi-v7a/**",
                "lib/x86/**",
                "lib/x86_64/**"
            )
        }
    }
}

/*
 * BYD SDK Stubs Architecture:
 * 
 * The classes in android.hardware.bydauto.* are compile-time stubs that allow
 * the code to compile without the actual BYD SDK JAR.
 * 
 * At runtime on BYD devices:
 * - The real BYD SDK classes are loaded by the boot classloader (higher priority)
 * - Our managers (RadarManager, BodyworkManager) use REFLECTION to get instances
 * - Class.forName() returns the real class from the system framework, not our stub
 * - The stubs in our APK are never actually instantiated
 * 
 * This works because:
 * 1. Boot classloader classes take precedence over app classes
 * 2. We use reflection: Class.forName("android.hardware.bydauto.radar.BYDAutoRadarDevice")
 * 3. getInstance() is called via reflection on the real class
 */

// ── DiLink BYD Auto compile stubs (built from SOURCE, not bundled into APK) ──────────
val bydautoStubsClasses = layout.buildDirectory.dir("bydauto-stubs/classes")
val compileBydautoStubs = tasks.register<JavaCompile>("compileBydautoStubs") {
    source(fileTree(rootProject.file("stubs-bydauto")) { include("android/**/*.java") })
    classpath = files(android.bootClasspath)
    options.release.set(17)
    destinationDirectory.set(bydautoStubsClasses)
}
val bydautoStubsJar = tasks.register<Jar>("bydautoStubsJar") {
    dependsOn(compileBydautoStubs)
    from(bydautoStubsClasses)
    archiveFileName.set("bydauto-stubs.jar")
    destinationDirectory.set(layout.buildDirectory.dir("bydauto-stubs"))
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)
    
    // Navigation
    implementation(libs.androidx.navigation.fragment.ktx)
    implementation(libs.androidx.navigation.ui.ktx)
    
    // Lifecycle & ViewModel
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(libs.androidx.lifecycle.livedata.ktx)

    // Onboarding overlay motion. Both were transitive-only (pulled by
    // navigation-fragment + material); declared explicitly so a transitive
    // bump can't drop the edge the onboarding guide depends on.
    //   - dynamicanimation: SpringAnimation for the tip-card settle + wizard
    //     success scale-in (Choreographer-driven, no GL — cheap on Adreno 610).
    //   - transition: AutoTransition / MaterialFadeThrough for stepper + card
    //     content swaps (already used by SettingsFragment, was transitive).
    implementation(libs.androidx.dynamicanimation)
    implementation(libs.androidx.transition)
    
    // QR Code generation
    implementation(libs.zxing.core)

    // NOTE: ferrostar:core was evaluated for turn-by-turn guidance and REJECTED —
    // 0.51.0 is compiled with Kotlin 2.3.0 (+ drags kotlin-stdlib 2.3.20, newer
    // okhttp/okio) which is incompatible with this project's Kotlin 2.0.21, and it
    // also requires core-library desugaring + a JNA/Rust .so per ABI. Bumping the
    // app-wide Kotlin toolchain for one feature is an unacceptable regression risk.
    // Instead the guidance state machine (Valhalla route parse, off-route detection,
    // step advancement, ETA) is implemented natively in com.overdrive.app.navmap.nav
    // against the Valhalla JSON — no heavy native dep, no toolchain change.
    
    // ADB client for daemon launching (exclude GraalVM JUnit5 runtime leak in dadb 1.2.8 POM)
    implementation(libs.dadb) {
        exclude(group = "org.graalvm.buildtools", module = "junit-platform-native")
    }
    
    // WebSocket server for zero-latency H.264 streaming
    implementation("org.java-websocket:Java-WebSocket:1.5.4")
    
    // LiteRT (formerly TensorFlow Lite) for AI inference. CPU-only (XNNPACK) — GPU delegate
    // intentionally removed: on Adreno 610 (unified-memory SoC) concurrent
    // OpenCL inference and the H.265 hardware encoder share one DDR bus,
    // producing 200–300 ms eglSwapBuffers stalls during recording. CPU
    // inference is the only physical bypass for the bandwidth contention.
    // See YoloDetector.kt for the full mechanism comment.
    // LiteRT 1.x is the same runtime under its new coordinates (package org.tensorflow.lite
    // unchanged). From this line on, XNNPACK also runs convolutions with INT8 weights and
    // float activations, which is what the shipped yolo26n is made of.
    implementation("com.google.ai.edge.litert:litert:1.4.2")
    implementation("com.google.ai.edge.litert:litert-support:1.4.2")
    
    // OkHttp for Telegram HTTP client with proxy support
    implementation("com.squareup.okhttp3:okhttp:4.12.1")
    
    // H2 Database - Pure Java embedded SQL (no native dependencies, no .so files)
    // Works for UID 2000 because it's 100% Java bytecode - no Android framework needed
    implementation("com.h2database:h2:2.2.224")

    // Eclipse Paho MQTT - Pure Java MQTT client (no native dependencies)
    // mqttv3 used by HA/Mosquitto publish path (MqttPublisherService).
    // mqttv5 used by BydCloudMqttSubscriber — BYD's EMQ broker only pushes
    // vehicleInfo events to MQTT v5 subscribers; v3.1.1 connects fine but
    // gets zero messages.  The two lib jars use different packages so they
    // coexist cleanly.
    implementation("org.eclipse.paho:org.eclipse.paho.client.mqttv3:1.2.5")
    implementation("org.eclipse.paho:org.eclipse.paho.mqttv5.client:1.2.5")

    testImplementation(libs.junit)
    // Android's mockable org.json stubs throw in local JVM tests.
    testImplementation("org.json:json:20231013")
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)

    // Compile against BYD Auto stubs without bundling dummy mocks into APK classes.dex
    compileOnly(files(bydautoStubsJar.flatMap { it.archiveFile }))
    testImplementation(files(bydautoStubsJar.flatMap { it.archiveFile }))
}

abstract class GenerateIdentityKeyMaterialTask : DefaultTask() {
    @get:Input
    abstract val keyId: Property<String>

    @get:Input
    abstract val privateKeyB64: Property<String>

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun generate() {
        val cleanKeyId = keyId.get().trim().ifEmpty { "k1" }
        if (!cleanKeyId.matches(Regex("^[A-Za-z0-9._-]+$"))) {
            throw GradleException("Invalid OVERDRIVE_CN_IDENTITY_KEY_ID: '$cleanKeyId'")
        }
        val rawB64 = privateKeyB64.get().trim()
        val pkgDir = outputDir.get().asFile.resolve("com/overdrive/app/server")
        pkgDir.mkdirs()
        val outFile = pkgDir.resolve("IdentityKeyMaterial.java")

        if (rawB64.isEmpty()) {
            outFile.writeText(
                """
                package com.overdrive.app.server;

                final class IdentityKeyMaterial {
                    private IdentityKeyMaterial() {}

                    static String keyId() {
                        return "$cleanKeyId";
                    }

                    static byte[] decodePrivateKeyDer() {
                        return null;
                    }
                }
                """.trimIndent() + "\n"
            )
            return
        }

        if (!rawB64.matches(Regex("^[A-Za-z0-9+/=]+$"))) {
            throw GradleException(
                "OVERDRIVE_CN_IDENTITY_PRIVATE_KEY_B64 must be single-line raw Base64 (no whitespace or PEM headers)."
            )
        }
        val der = try {
            Base64.getDecoder().decode(rawB64)
        } catch (e: IllegalArgumentException) {
            throw GradleException("OVERDRIVE_CN_IDENTITY_PRIVATE_KEY_B64 is not valid Base64: ${e.message}", e)
        }
        try {
            KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(der))
        } catch (e: Exception) {
            throw GradleException("OVERDRIVE_CN_IDENTITY_PRIVATE_KEY_B64 is not a valid EC PKCS#8 private key: ${e.message}", e)
        }

        val maskSeed = MessageDigest.getInstance("SHA-256").digest(
            der + "od-cn-id-mask-v2".toByteArray(Charsets.UTF_8)
        )
        val chunkSize = (der.size + 3) / 4
        val maskLines = mutableListOf<String>()
        val chunkLines = mutableListOf<String>()
        for (i in 0 until 4) {
            val start = i * chunkSize
            val end = minOf(start + chunkSize, der.size)
            val mask = maskSeed.copyOfRange(i * 8, i * 8 + 8)
            maskLines += "    private static final byte[] M$i = { ${mask.joinToString(", ") { b -> "(byte) 0x%02x".format(b) }} };"
            val encoded = if (start < end) {
                ByteArray(end - start) { j ->
                    val idx = start + j
                    (der[idx].toInt() xor mask[j and 7].toInt() xor ((idx * 31 + 17) and 0xFF)).toByte()
                }
            } else {
                ByteArray(0)
            }
            chunkLines += "    private static final byte[] C$i = { ${encoded.joinToString(", ") { b -> "(byte) 0x%02x".format(b) }} };"
        }
        val sb = StringBuilder()
        sb.appendLine("package com.overdrive.app.server;")
        sb.appendLine()
        sb.appendLine("final class IdentityKeyMaterial {")
        sb.appendLine("    private IdentityKeyMaterial() {}")
        sb.appendLine()
        sb.appendLine("    private static final int TOTAL_LEN = ${der.size};")
        maskLines.forEach { sb.appendLine(it) }
        chunkLines.forEach { sb.appendLine(it) }
        sb.appendLine()
        sb.appendLine("    static String keyId() {")
        sb.appendLine("        return \"$cleanKeyId\";")
        sb.appendLine("    }")
        sb.appendLine()
        sb.appendLine("    static byte[] decodePrivateKeyDer() {")
        sb.appendLine("        byte[] out = new byte[TOTAL_LEN];")
        sb.appendLine("        byte[][] chunks = { C0, C1, C2, C3 };")
        sb.appendLine("        byte[][] masks = { M0, M1, M2, M3 };")
        sb.appendLine("        int off = 0;")
        sb.appendLine("        for (int i = 0; i < 4; i++) {")
        sb.appendLine("            byte[] c = chunks[i];")
        sb.appendLine("            byte[] m = masks[i];")
        sb.appendLine("            for (int j = 0; j < c.length; j++) {")
        sb.appendLine("                out[off] = (byte) ((c[j] & 0xFF) ^ (m[j & 7] & 0xFF) ^ ((off * 31 + 17) & 0xFF));")
        sb.appendLine("                off++;")
        sb.appendLine("            }")
        sb.appendLine("        }")
        sb.appendLine("        return out;")
        sb.appendLine("    }")
        sb.appendLine("}")
        der.fill(0)
        outFile.writeText(sb.toString())
    }
}

val resolvedIdentityKeyId = ((project.findProperty("overdriveIdentityKeyId") as? String)
    ?: System.getenv("OVERDRIVE_CN_IDENTITY_KEY_ID")
    ?: "k1").trim().ifEmpty { "k1" }
val resolvedIdentityPrivB64 = ((project.findProperty("overdriveIdentityPrivateKeyB64") as? String)
    ?: System.getenv("OVERDRIVE_CN_IDENTITY_PRIVATE_KEY_B64")
    ?: "").trim()

androidComponents {
    onVariants { variant ->
        val capName = variant.name.replaceFirstChar { it.uppercaseChar() }
        val genTask = tasks.register<GenerateIdentityKeyMaterialTask>(
            "generate${capName}IdentityKeyMaterial"
        ) {
            keyId.set(resolvedIdentityKeyId)
            privateKeyB64.set(resolvedIdentityPrivB64)
            outputDir.set(layout.buildDirectory.dir("generated/source/identity/${variant.name}"))
        }
        variant.sources.java?.addGeneratedSourceDirectory(
            genTask,
            GenerateIdentityKeyMaterialTask::outputDir,
        )
    }
}

