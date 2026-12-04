plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.ciftbalon.reader"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.ciftbalon.reader"
        minSdk = 26
        targetSdk = 35
        versionCode = 2
        versionName = "0.2"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    packaging {
        resources {
            excludes += "META-INF/versions/9/module-info.class"
        }
    }
}

dependencies {
    // CBR (RAR4) desteği
    implementation("com.github.junrar:junrar:7.5.5")
    // Telefonda çalışan yazı tanıma (balondaki İngilizce metni okumak için)
    implementation("com.google.mlkit:text-recognition:16.0.1")
    // Telefonda çalışan İngilizce→Türkçe çeviri (model ilk kullanımda bir kez iner)
    implementation("com.google.mlkit:translate:17.0.3")
}
