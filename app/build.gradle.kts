plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.example.tourguide2"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.example.tourguide2"
        minSdk = 24
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"

        // 仅当需要 androidTest 时，必须有 runner
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // ArcGIS 100.x 需要 Java 8+；minSdk 24 不需要额外 multidex 依赖
        multiDexEnabled = true
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    kotlinOptions {
        jvmTarget = "11"
    }

    buildFeatures {
        viewBinding = true
    }

    // 解决 httpcore5 带来的 META-INF 冲突
    packaging {
        resources {
            excludes += "META-INF/DEPENDENCIES"
            excludes += setOf(
                "META-INF/LICENSE",
                "META-INF/LICENSE.txt",
                "META-INF/NOTICE",
                "META-INF/NOTICE.txt",
                "META-INF/ASL2.0"
            )
            // 若仍冲突可改用：
            // pickFirsts += "META-INF/DEPENDENCIES"
        }
    }
}

dependencies {
    // AndroidX 基础
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.4")
    implementation("androidx.activity:activity-ktx:1.9.2") // ← 替代 activity-compose

    // ArcGIS Runtime for Android (100.x)
    implementation("com.esri.arcgisruntime:arcgis-android:100.15.0")

    // OkHttp + Gson
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.squareup.okhttp3:logging-interceptor:4.12.0")
    implementation("com.google.code.gson:gson:2.11.0")

    // Coroutines
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // ===== 测试依赖（解决你 androidTest 的 Unresolved reference）=====
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test.ext:junit:1.1.5")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.5.1")
}
