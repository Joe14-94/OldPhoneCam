import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

/** Cle de signature lue dans signature.properties, jamais publie. Sans ce fichier : cle d'essai de ce PC, a ne pas distribuer. */
val signature = rootProject.file("signature.properties").takeIf { it.exists() }?.let { f -> Properties().apply { f.inputStream().use(::load) } }

android {
    namespace = "local.sentinelle.alertes"
    compileSdk = 36
    defaultConfig {
        applicationId = "local.sentinelle.alertes"
        minSdk = 30
        targetSdk = 34
        versionCode = 24
        versionName = "0.17.0"
        ndk { abiFilters += "arm64-v8a" }
    }
    signingConfigs {
        if (signature != null) create("publication") {
            storeFile = rootProject.file(signature.getProperty("fichier"))
            storePassword = signature.getProperty("motDePasse")
            keyAlias = signature.getProperty("alias")
            keyPassword = signature.getProperty("motDePasseCle") ?: signature.getProperty("motDePasse")
        }
    }
    // Version installee : non debogable, donc illisible par « adb run-as ». Changer de cle oblige a desinstaller, donc a tout perdre.
    buildTypes { release { isDebuggable = false; isMinifyEnabled = false; signingConfig = signingConfigs.findByName("publication") ?: signingConfigs.getByName("debug") } }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    // Meme chiffrement et meme logique que la camera, sans copie du code.
    sourceSets["main"].kotlin.srcDir("../app/src/main/java/local/sentinelle/camera/coeur")
    sourceSets["main"].kotlin.srcDir("../commun")
    sourceSets["main"].res.srcDir("../commun-res")
    // Tor 0.4.x du projet Tor, signature verifiee. Extrait a l'installation : Android l'execute comme un programme.
    sourceSets["main"].jniLibs.srcDir("../natif")
    packaging { jniLibs { useLegacyPackaging = true; keepDebugSymbols += "**/libTor.so" } }
    // BatteryLife : l'exemption est necessaire pour recevoir une alerte en veille (hors Play Store).
    // CustomX509TrustManager : le certificat est verifie par son empreinte exacte.
    lint { disable += listOf("ExpiredTargetSdkVersion", "BatteryLife", "CustomX509TrustManager", "BadHostnameVerifier") }
}

// ZXing (Apache 2.0) : dessine et lit les QR codes, sans rien envoyer.
dependencies { implementation("com.google.zxing:core:3.5.3") }
