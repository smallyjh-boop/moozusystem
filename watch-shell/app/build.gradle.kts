plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// 手表版页面默认地址：编译时可覆盖 ./gradlew assembleDebug -PwatchUrl=http://192.168.1.10:48098/#/pages-tech/watch
val defaultWatchUrl = (findProperty("watchUrl") as String?) ?: ""

android {
    namespace = "com.moozu.watchshell"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.moozu.watchshell"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
        buildConfigField("String", "DEFAULT_WATCH_URL", "\"" + defaultWatchUrl.replace("\"", "") + "\"")
    }

    buildFeatures {
        buildConfig = true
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
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    // 只用 androidx.activity（扫码结果回调）和 zxing 嵌入式扫码（不依赖 Google Play 服务）
    implementation("androidx.activity:activity-ktx:1.10.1")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
    testImplementation("junit:junit:4.13.2")
}
