plugins {
    alias(libs.plugins.androidApplication)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.googleServices)
}

val recognizeEnabled = (findProperty("cloudsmithTokenRecognize") as? String).orEmpty().isNotBlank()

android {
    namespace = "com.pingidentity.samples.pingsampleapp"
    compileSdk = libs.versions.compileSdk.get().toInt()

    defaultConfig {
        applicationId = "com.pingidentity.samples.pingsampleapp"
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        manifestPlaceholders["appRedirectUriScheme"] = "com.pingidentity.demo"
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

    signingConfigs {
        getByName("debug") {
            storeFile = file("debug.jks")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    buildFeatures {
        compose = true
    }
    composeOptions {
        kotlinCompilerExtensionVersion = "1.5.9"
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            pickFirsts += "META-INF/LICENSE.md"
        }
        jniLibs {
            pickFirsts += "lib/*/libtool-file.so"
        }
    }

    sourceSets {
        named("main") {
            kotlin.directories.add(if (recognizeEnabled) "src/recognizeEnabled/kotlin" else "src/recognizeDisabled/kotlin")
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_21)
    }
}

configurations.all {
    resolutionStrategy {
        // GMS platform artifacts must stay mutually consistent: play-services-identity-credentials
        // 16.0.0-alpha08 (transitive of credentials-play-services-auth 1.6.0) requires
        // basement >= 18.5.0, the first version shipping
        // com.google.android.gms.common.api.ComplianceOptions. Forcing an older basement crashes
        // FIDO registration with NoClassDefFoundError on API 33 emulators/devices.
        // Versions are managed centrally in gradle/libs.versions.toml.
        force(libs.play.services.basement)
        force(libs.play.services.tasks)
        force(libs.play.services.base)
    }
}

dependencies {
    // Local Ping SDK module sources for branch verification. Keep these consistent:
    // mixing local and published copies of shared foundation modules causes duplicate
    // Android namespaces during manifest merging.
    implementation(projects.foundation.android)
    implementation(projects.foundation.device.deviceId)
    implementation(projects.foundation.device.deviceProfile)
    implementation(projects.foundation.device.deviceClient)
    implementation(projects.foundation.device.deviceRoot)
    implementation(projects.foundation.oidc)
    val composeBom = platform(libs.androidx.compose.bom)
    implementation(composeBom)

    implementation(projects.davinci)
    implementation(projects.journey)
    if (recognizeEnabled) implementation(projects.recognize)
    //Protect
    implementation(projects.protect)

    // MFA and Binding
    implementation(projects.mfa.binding)
    implementation(projects.mfa.bindingUi)
    implementation(projects.mfa.bindingMigration)
    implementation(projects.mfa.fido)
    implementation(projects.mfa.oath)
    implementation(projects.mfa.push)
    implementation(projects.mfa.authMigration)
    implementation(projects.foundation.migration)

    // PingOne MFA
    implementation(projects.pingonemfa)

    //Application Pin
    implementation(libs.bcpkix.jdk18on)

    // Recaptcha
    implementation(projects.recaptchaEnterprise)
    implementation(libs.androidx.datastore.preferences)

    //To enable Native Google Sign-In and Facebook Login
    implementation(libs.googleid)
    implementation(libs.facebook.login)

    // Social Login
    implementation(projects.externalIdp)

    // FIDO2
    //To Support nod-discoverable fido2 credential
    implementation(libs.play.services.fido)
    implementation(libs.play.services.auth)

    // Core dependencies
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.compose.material3)
    implementation(libs.material)
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)

    // Android Studio Preview support
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.core.splashscreen)
    debugImplementation(libs.androidx.ui.tooling)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.material.icons.extended)

    implementation(libs.coil.compose)
    implementation(libs.coil.svg)
    // For fetching Device location
    implementation(libs.play.services.location)
    implementation(libs.kotlinx.coroutines.play.services)

    // CameraX dependencies for QR scanning
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.barcode.scanning)
    // QR code generation
    implementation(libs.zxing.qr.generator)

    // HTTP client for reverse geocoding API calls
    implementation(libs.ktor.client.cio)
    implementation(libs.ktor.client.core)
    implementation(libs.ktor.client.content.negotiation)
    implementation(libs.ktor.serialization.kotlinx.json)

    // Firebase Cloud Messaging for push notifications
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.messaging)

    // Maps for location display - using free OpenStreetMap
    implementation(libs.osmdroid.android)

    // Biometric
    implementation(libs.androidx.biometric)

    // Testing
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
}