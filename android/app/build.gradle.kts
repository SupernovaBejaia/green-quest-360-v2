plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "org.supernova.gq360"
    compileSdk = 37

    defaultConfig {
        applicationId = "org.supernova.gq360"
        minSdk = 29
        targetSdk = 37
        versionCode = 1
        versionName = "1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

// L'interface (accueil, conseils, assemblage, envoi Drive) est la web app du dossier ../../app,
// copiée dans l'APK pour fonctionner hors ligne. Seule la prise de vue est native.
val copyWebApp by tasks.registering(Sync::class) {
    from("../../app") {
        exclude("test/**", "sw.js")
    }
    into("src/main/assets/www")
}
tasks.named("preBuild") { dependsOn(copyWebApp) }

dependencies {
    val camerax = "1.7.0"
    implementation("androidx.camera:camera-core:$camerax")
    implementation("androidx.camera:camera-camera2:$camerax")
    implementation("androidx.camera:camera-lifecycle:$camerax")
    implementation("androidx.camera:camera-view:$camerax")
    implementation("androidx.activity:activity-ktx:1.11.0")
    implementation("androidx.appcompat:appcompat:1.7.1")
    implementation("androidx.webkit:webkit:1.14.0")
    implementation("androidx.exifinterface:exifinterface:1.4.1")
}
