import java.net.URI
import java.security.MessageDigest
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

/** Cle de signature lue dans signature.properties, jamais publie. Sans ce fichier : cle d'essai de ce PC, a ne pas distribuer. */
val signature = rootProject.file("signature.properties").takeIf { it.exists() }?.let { f -> Properties().apply { f.inputStream().use(::load) } }

android {
    namespace = "local.sentinelle.camera"
    compileSdk = 36
    defaultConfig {
        applicationId = "local.sentinelle.camera"
        minSdk = 30
        // 34 volontairement : cibler 35 interdit de lancer la camera au demarrage.
        targetSdk = 34
        versionCode = 41
        versionName = "0.29.0"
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
    // Version installee : non debogable, donc illisible par « adb run-as ». Changer de cle sans tout perdre demande une lignee : voir PUBLICATION.md.
    buildTypes { release { isDebuggable = false; isMinifyEnabled = false; signingConfig = signingConfigs.findByName("publication") ?: signingConfigs.getByName("debug") } }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    sourceSets["main"].kotlin.srcDir("../commun")
    sourceSets["main"].res.srcDir("../commun-res")
    // Tor 0.4.x du projet Tor, signature verifiee. Extrait a l'installation : Android l'execute comme un programme.
    sourceSets["main"].jniLibs.srcDir("../natif")
    packaging { jniLibs { useLegacyPackaging = true; keepDebugSymbols += "**/libTor.so" } }
    lint { disable += "ExpiredTargetSdkVersion" }
}

/** Telecharge une seule fois le modele de reconnaissance et refuse tout fichier different de celui qui a ete essaye. */
abstract class Modele : DefaultTask() {
    @get:Input abstract val adresse: Property<String>
    @get:Input abstract val empreinte: Property<String>
    @get:OutputFile abstract val fichier: RegularFileProperty
    private fun sha(o: ByteArray) = MessageDigest.getInstance("SHA-256").digest(o).joinToString("") { "%02x".format(it) }
    @TaskAction fun preparer() {
        val f = fichier.get().asFile
        if (f.exists() && sha(f.readBytes()) == empreinte.get()) return
        val o = URI(adresse.get()).toURL().openStream().use { it.readBytes() }
        check(sha(o) == empreinte.get()) { "Le modele telecharge n'a pas l'empreinte attendue." }
        f.parentFile.mkdirs(); f.writeBytes(o)
    }
}
val modele = tasks.register<Modele>("preparerModele") {
    adresse = "https://storage.googleapis.com/download.tensorflow.org/models/tflite/task_library/object_detection/android/lite-model_efficientdet_lite2_detection_metadata_1.tflite"
    empreinte = "6fd32c84ab1eb0f7e7f3a7a20a20d7df1530daa8378728f7c79571096286bd52"
    fichier = layout.projectDirectory.file("src/main/assets/modele/objets.tflite")
}
tasks.named("preBuild") { dependsOn(modele) }

/** Place l'application Alertes, compilee juste avant, dans les fichiers d'OldPhoneCam. */
abstract class Embarquer : DefaultTask() {
    @get:InputFiles abstract val apk: ConfigurableFileCollection
    @get:OutputDirectory abstract val sortie: DirectoryProperty
    @TaskAction fun copier() { apk.singleFile.copyTo(sortie.get().file("alertes.apk").asFile, overwrite = true) }
}
androidComponents.onVariants { v ->
    val nom = v.name.replaceFirstChar { it.uppercase() }
    val t = tasks.register<Embarquer>("embarquerAlertes$nom") {
        dependsOn(":alertes:assemble$nom")
        // « publier.sh » fournit l'application Alertes deja signee avec la cle de publication.
        val signee = providers.gradleProperty("alertesSignee").orNull
        if (signee != null) apk.from(signee) else apk.from(rootProject.fileTree("alertes/build/outputs/apk/${v.name}") { include("*.apk") })
    }
    v.sources.assets?.addGeneratedSourceDirectory(t, Embarquer::sortie)
}

// Bibliotheques tierces : LiteRT de Google, qui execute sur place le modele de reconnaissance (voir modele-PROVENANCE.txt),
// et ZXing (Apache 2.0), qui dessine et lit les QR codes.
dependencies {
    implementation("com.google.ai.edge.litert:litert:1.4.2")
    implementation("com.google.zxing:core:3.5.3")
    testImplementation("junit:junit:4.13.2")
}

tasks.withType<Test>().configureEach {
    environment("SENTINELLE_DEV", System.getenv("SENTINELLE_DEV") ?: "")
}
