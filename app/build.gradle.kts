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
        versionCode = 1
        versionName = "0.1"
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
}
