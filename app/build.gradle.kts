import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

// Release signing: keystore + passwords live OUTSIDE the repo. Lookup order:
// -PwikiedgeKeystoreProps=..., env WIKIEDGE_KEYSTORE_PROPS, ~/.config/wikiedge-keystore/keystore.properties.
// Never commit keystores or signing credentials.
val keystorePropsFile = listOfNotNull(
    project.findProperty("wikiedgeKeystoreProps") as String?,
    System.getenv("WIKIEDGE_KEYSTORE_PROPS"),
    System.getProperty("user.home") + "/.config/wikiedge-keystore/keystore.properties",
).map { file(it) }.firstOrNull { it.exists() } ?: file("/nonexistent/keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.exists()) keystorePropsFile.inputStream().use { load(it) }
}

android {
    namespace = "com.dom.wikiedge"
    compileSdk = 36
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "com.dom.wikiedge"
        minSdk = 31
        targetSdk = 36
        versionCode = 10
        versionName = "0.6.1"

        ndk {
            abiFilters += listOf("arm64-v8a") // Pixel 10 Pro only; keeps the APK small
        }
    }

    signingConfigs {
        if (keystorePropsFile.exists()) {
            create("release") {
                storeFile = file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    flavorDimensions += "distribution"
    productFlavors {
        create("foss") {
            dimension = "distribution"
            // Pure standalone offline build: zero Google Play Services, zero ML Kit, zero AICore IPC.
            // Works on GrapheneOS, LineageOS, de-Googled phones, and any arm64 Android 12+ device.
            buildConfigField("boolean", "AICORE_ENABLED", "false")
        }
        create("pixel") {
            dimension = "distribution"
            // Includes on-device Android System AICore (Gemini Nano 4 E4B/E2B) IPC for stock Pixel phones.
            buildConfigField("boolean", "AICORE_ENABLED", "true")
            proguardFile("proguard-rules-pixel.pro")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.findByName("release")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        jniLibs {
            useLegacyPackaging = false
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.litertlm.android)
    implementation(libs.litert.npu.runtime.google.tensor)
    "pixelImplementation"(libs.mlkit.genai.prompt)
    implementation(libs.libkiwix)
    implementation(libs.jsoup)

    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.org.json)
}

// litertlm 0.20.0 ships Java 25 (class file 69) bytecode, so JVM unit tests that touch the real
// LiteRT-LM Kotlin classes (ToolManager / ReflectionTool) must run on a JDK 25 launcher.
// Compilation (Kotlin jvmTarget / javac) stays on JDK 17.
tasks.withType<Test>().configureEach {
    javaLauncher.set(
        javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(25)) }
    )
}

// Drop Play AI-pack downloader & WorkManager pulled transitively by litert-api.
// Note: play-services-basement/tasks (com.google.android.gms) are kept for ML Kit GenAI Prompt
// IPC with on-device Android System AICore (Gemini Nano 4 E4B/E2B); INTERNET is still stripped
// in AndroidManifest.xml so WikiEdge itself makes zero network requests.
configurations.configureEach {
    exclude(group = "com.google.android.play")
    exclude(group = "androidx.work")
}
