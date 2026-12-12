plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Versionsnummer = Nummer des GitHub-Laufs, damit jede neue APK sich über die alte installieren lässt
val versionsNummer = (System.getenv("VERSION_CODE") ?: "1").toInt()

android {
    namespace = "de.herdenzentrale.cloud"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.sortaurus"
        minSdk = 26
        targetSdk = 36
        versionCode = versionsNummer
        versionName = "1.0.$versionsNummer"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // TMDB-Schlüssel (Filminfos) kommt beim Bauen aus dem GitHub-Secret; leer = ohne TMDB
        buildConfigField("String", "TMDB_SCHLUESSEL", "\"${System.getenv("TMDB_SCHLUESSEL") ?: ""}\"")
        // App-Kennungen bei Dropbox und Microsoft (öffentlich, kein Geheimnis) – kommen aus GitHub-Variablen; leer = Anbieter ausgegraut
        buildConfigField("String", "DROPBOX_APP_KEY", "\"${System.getenv("DROPBOX_APP_KEY") ?: ""}\"")
        buildConfigField("String", "MICROSOFT_CLIENT_ID", "\"${System.getenv("MICROSOFT_CLIENT_ID") ?: ""}\"")
        buildConfigField("boolean", "GOOGLE_DRIVE", "${System.getenv("GOOGLE_DRIVE") == "1"}")
    }

    // Immer derselbe Schlüssel (GitHub-Secret), sonst ließe sich ein Update nicht über die alte App installieren
    signingConfigs {
        create("release") {
            System.getenv("CLOUD_KEYSTORE")?.let { pfad ->
                storeFile = file(pfad)
                storeType = "pkcs12"
                storePassword = System.getenv("CLOUD_KEYSTORE_PASSWORD")
                keyAlias = "cloud"
                keyPassword = System.getenv("CLOUD_KEYSTORE_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true; buildConfig = true }
    // 32-Bit-x86-Handys gibt es praktisch nicht mehr – spart rund 4 MB (MapLibre, FFmpeg). Der Emulator läuft mit x86_64.
    // Bibliotheken gepackt in der APK (sonst unkomprimiert: Karte + LiteRT machten die APK 87 MB groß); Android entpackt beim Installieren.
    packaging {
        jniLibs { excludes += "lib/x86/**"; useLegacyPackaging = true }
        // Bouncy Castle (für SMB) bringt Begleitdateien mit, die doppelt vorkommen
        resources { excludes += setOf("META-INF/versions/9/OSGI-INF/MANIFEST.MF", "META-INF/DEPENDENCIES", "META-INF/INDEX.LIST") }
    }
}

// Veröffentlichte APK nur für ARM (alle echten Handys); x86_64 braucht nur der Emulator, der die Debug-Fassung testet
androidComponents {
    onVariants(selector().withBuildType("release")) { v -> v.packaging.jniLibs.excludes.add("lib/x86_64/**") }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

// Media3 an einer Stelle: Wiedergabe, Musikdienst, Cast, Video-Oberfläche, Untersuchen (Metadaten/Standbilder), Umrechnen
val media3 = "1.11.1"

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2026.05.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.work:work-runtime-ktx:2.10.0")

    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-ui:$media3")
    // Musik: Hintergrund-Wiedergabe, Sperrbildschirm, Android Auto (MediaLibraryService)
    implementation("androidx.media3:media3-session:$media3")
    implementation("androidx.media3:media3-datasource:$media3")
    implementation("androidx.media3:media3-database:$media3")
    // Videos: Spuren lesen (Ton, Untertitel), Tondecoder für DTS/TrueHD/AC3 (eigener FFmpeg-Bau, LGPL – siehe ffmpeg.yml)
    implementation("androidx.media3:media3-inspector:$media3")
    implementation("androidx.media3:media3-decoder:$media3")
    implementation(files("libs/ffmpeg-decoder-media3-1.11.1.aar"))
    // Kleine Downloads: das Handy rechnet auf 720p um
    implementation("androidx.media3:media3-transformer:$media3")
    implementation("androidx.media3:media3-effect:$media3")
    // Farbe aus dem Albumcover für den Player
    implementation("androidx.palette:palette-ktx:1.0.0")
    implementation("io.coil-kt:coil-compose:2.7.0")
    // Netz für die weiteren Anbieter (WebDAV braucht PROPFIND/MKCOL/MOVE – das kann HttpURLConnection nicht); kommt mit Coil ohnehin mit
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // Netzlaufwerke (SMB 2/3) – Apache 2.0
    implementation("com.hierynomus:smbj:0.14.0")
    // Zusammenpacken: PDFs/Bilder zu einem PDF (mit Passwort) – Bouncy Castle bringt smbj schon mit (neuere Fassung)
    implementation("com.tom-roush:pdfbox-android:2.0.27.0") { exclude(group = "org.bouncycastle") }
    // … und ZIP mit AES-256-Passwort
    implementation("net.lingala.zip4j:zip4j:2.11.5")
    // Fotos auf der Karte: MapLibre (BSD) mit Kartendaten von OpenFreeMap/OpenStreetMap – kein Google, kein Schlüssel
    implementation("org.maplibre.gl:android-sdk:13.7.1")
    // Personen erkennen: LiteRT 1.4 (früher TensorFlow Lite, Apache 2.0; 2.x braucht Kotlin 2.4) mit YuNet (MIT) und SFace (Apache 2.0) in assets/gesichter
    implementation("com.google.ai.edge.litert:litert:1.4.2")
    // Dokumente scannen (Projekte, Dateien): Scanner von Google über die Play-Dienste – das Modul lädt Google selbst nach
    implementation("com.google.android.gms:play-services-mlkit-document-scanner:16.0.0")
    // Google Drive: Anmeldung über die Kontoauswahl der Play-Dienste (Authorization API)
    implementation("com.google.android.gms:play-services-auth:21.5.1")

    // Nur für den Emulator-Test (Workflow „Emulator-Test“), nicht in der APK
    androidTestImplementation(composeBom)
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
