import org.gradle.api.tasks.Exec
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("com.google.devtools.ksp")
}

android {
    namespace = "com.maitouch.dx"
    // targetSdk stays 35 (contract); compileSdk 36 is required by the 2026 AndroidX/Compose
    // artifacts (core-ktx 1.17.0 etc.) and is available in the local SDK (platforms/android-36).
    compileSdk = 36

    defaultConfig {
        applicationId = "com.maitouch.dx"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.0.0"

        ndk {
            // Only the two ABIs requested for the Rust engine.
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            excludes += "/META-INF/DEPENDENCIES"
        }
    }

    // Prebuilt Rust engine libraries (built by cargo-ndk or supplied manually).
    sourceSets["main"].jniLibs.srcDirs("src/main/jniLibs")

    lint {
        abortOnError = false
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        freeCompilerArgs.addAll("-Xjvm-default=all")
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.06.01"))
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.4")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.4")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material3:material3-window-size-class")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")

    // Serialization / network / audio / persistence (application layer: android-app)
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("androidx.media3:media3-exoplayer:1.8.0")
    implementation("androidx.media3:media3-ui:1.8.0")
    implementation("androidx.room:room-runtime:2.7.2")
    implementation("androidx.room:room-ktx:2.7.2")
    ksp("androidx.room:room-compiler:2.7.2")
    implementation("androidx.datastore:datastore-preferences:1.1.7")

    testImplementation("junit:junit:4.13.2")
}

// ---------------------------------------------------------------------------
// Rust engine (crates/maimai-engine) -> app/src/main/jniLibs/<abi>/libmaimai_engine.so
// ---------------------------------------------------------------------------
// The crate is a `cdylib` (see crates/maimai-engine/Cargo.toml, built by rust-bridge).
val maimaiCrateDir: File = rootProject.layout.projectDirectory.dir("../crates/maimai-engine").asFile
val jniLibsDir: File = layout.projectDirectory.dir("src/main/jniLibs").asFile
val buildRust: Boolean = (project.findProperty("maitouch.buildRust") as String?)?.toBoolean() ?: false

val cargoNdkBuild by tasks.registering(Exec::class) {
    group = "rust"
    description = "Builds libmaimai_engine.so for arm64-v8a + armeabi-v7a with cargo-ndk into src/main/jniLibs"
    // cargo-ndk 4.x runs `cargo metadata` in its working directory, so run inside the crate dir.
    workingDir = maimaiCrateDir
    val ndkOverride = project.findProperty("maitouch.ndkDir") as String?
    if (ndkOverride.isNullOrBlank()) {
        val envNdk = System.getenv("ANDROID_NDK_HOME")
        if (!envNdk.isNullOrBlank()) {
            environment("ANDROID_NDK_HOME", envNdk)
        } else {
            // Last resort: derive from local.properties sdk.dir + the installed NDK version.
            val sdkDir = (project.findProperty("android.sdkDirectory") as String?)
                ?: System.getenv("ANDROID_HOME")
                ?: System.getenv("ANDROID_SDK_ROOT")
            if (!sdkDir.isNullOrBlank()) {
                val guessed = File(sdkDir, "ndk/28.2.13676358")
                if (guessed.isDirectory) environment("ANDROID_NDK_HOME", guessed.absolutePath)
            }
        }
    } else {
        environment("ANDROID_NDK_HOME", ndkOverride)
    }
    commandLine(
        listOf(
            "cargo", "ndk",
            "-t", "arm64-v8a",
            "-t", "armeabi-v7a",
            "-o", jniLibsDir.absolutePath,
            "build", "--release",
            "--features", "android"
        )
    )
    doFirst {
        if (!maimaiCrateDir.isDirectory) {
            throw GradleException("Rust crate not found: ${maimaiCrateDir.absolutePath}")
        }
        logger.lifecycle("cargo ndk: building maimai-engine for arm64-v8a + armeabi-v7a -> ${jniLibsDir.absolutePath}")
    }
}

// Convenience alias so `./gradlew rust` works.
tasks.register("rust") {
    group = "rust"
    description = "Alias for cargoNdkBuild"
    dependsOn(cargoNdkBuild)
}

// Hook the native build into preBuild only when explicitly requested, because simple
// Kotlin/Compose builds must work on machines without an NDK/Rust Android toolchain.
if (buildRust) {
    tasks.named("preBuild") {
        dependsOn(cargoNdkBuild)
    }
}
