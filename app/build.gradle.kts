plugins {
    id("com.android.application")
}

android {
    namespace = "com.bon.dryer"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.bon.dryer"
        minSdk = 26
        targetSdk = 34
        versionCode = 12
        versionName = "1.5.1"
    }

    // 서명 키는 저장소에 두지 않는다. GitHub Actions가 시크릿(KEYSTORE_BASE64, KEYSTORE_PASSWORD)에서
    // app/release.p12 를 만들고 비밀번호는 환경 변수로 넘겨준다.
    signingConfigs {
        create("release") {
            storeFile = file("release.p12")
            storeType = "PKCS12"
            storePassword = System.getenv("KEYSTORE_PASSWORD") ?: ""
            keyAlias = "dryer"
            keyPassword = System.getenv("KEYSTORE_PASSWORD") ?: ""
        }
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.getByName("release")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}
