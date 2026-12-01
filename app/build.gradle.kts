plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Release signing from env (CI secrets ED22_KEYSTORE_B64 / ED22_KEYSTORE_PASSWORD / ED22_KEY_ALIAS / ED22_KEY_PASSWORD, same names as 22 Web and Messages). Never printed.
fun env(name: String): String? = System.getenv(name)?.takeIf { it.isNotBlank() }

android {
    namespace = "org.ed22.tvremote"
    compileSdk = 35

    defaultConfig {
        applicationId = "org.ed22.tvremote"
        minSdk = 26
        targetSdk = 34
        versionCode = env("TVREMOTE_VERSION_CODE")?.toInt() ?: 1
        versionName = env("TVREMOTE_VERSION_NAME") ?: "0.1.0"
        // Where the Ed22 TV app (HOL Kiosk) comes from: the public releases repo's latest manifest.
        val tvManifest = env("TVREMOTE_TV_MANIFEST_URL") ?: "https://github.com/apex2060/ed22-hol-kiosk-releases/releases/latest/download/update.json"
        buildConfigField("String", "TV_MANIFEST_URL", "\"$tvManifest\"")
    }

    signingConfigs {
        val store = env("ED22_KEYSTORE")
        if (store != null) {
            create("release") {
                storeFile = file(store)
                storePassword = env("ED22_KEYSTORE_PASSWORD")
                keyAlias = env("ED22_KEY_ALIAS")
                keyPassword = env("ED22_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { buildConfig = true }
    testOptions { unitTests.isReturnDefaultValues = true }
    packaging { resources { excludes += setOf("META-INF/*.kotlin_module", "META-INF/versions/**") } }
}

dependencies {
    implementation("dev.mobile:dadb:2.0.0")   // adb over Wi-Fi without a PC (Apache-2.0)

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
