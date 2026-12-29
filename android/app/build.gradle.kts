plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.hjj.studyguard"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.hjj.studyguard"
        minSdk = 26
        targetSdk = 35
        versionCode = 300
        versionName = "3.0.0"
    }

    signingConfigs {
        create("release") {
            val ksPath = (project.findProperty("SG_KEYSTORE_PATH") as String?)?.let { file(it) }
            if (ksPath != null && ksPath.exists()) {
                storeFile = ksPath
                storePassword = project.findProperty("SG_STORE_PWD") as String? ?: ""
                keyAlias = project.findProperty("SG_KEY_ALIAS") as String? ?: ""
                keyPassword = project.findProperty("SG_KEY_PWD") as String? ?: ""
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            val ksPath = (project.findProperty("SG_KEYSTORE_PATH") as String?)?.let { file(it) }
            if (ksPath != null && ksPath.exists()) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
        debug {
            versionNameSuffix = "-debug"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        buildConfig = true
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
    testOptions {
        unitTests.isIncludeAndroidResources = false
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}
