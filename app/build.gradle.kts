plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization") version "2.1.0"
    id("com.google.devtools.ksp")
}

// 百度地图 AK 由用户在软件内自行填写并加密保存在本机，构建时不再注入任何 AK。

android {
    namespace = "com.cx.sign"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.cx.sign"
        minSdk = 26
        targetSdk = 36
        versionCode = 10
        versionName = "1.4"
        // 只保留 64 位 ARM，尽量减小安装包（百度地图 so 体积占大头）
        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            // 复用现有签名证书，保证与已安装版本签名一致（百度地图 AK 绑定的包名 + SHA1 不变）
            signingConfig = signingConfigs.getByName("debug")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            isDebuggable = true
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
        compose = true
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.09.03")
    implementation(composeBom)

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.6")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.6")
    implementation("androidx.navigation:navigation-compose:2.8.2")

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    debugImplementation("androidx.compose.ui:ui-tooling")

    // OkHttp
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // Jsoup 解析 HTML
    implementation("org.jsoup:jsoup:1.17.2")
    // JSON 序列化（kotlinx-serialization-json 纯 JSON 解析，OkHttp 直接用 JSONObject 不依赖 okhttp 扩展）
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")

    // DataStore（替代 SharedPreferences）
    implementation("androidx.datastore:datastore-preferences:1.1.1")

    // Room（签到记录落库）
    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    ksp("androidx.room:room-compiler:2.6.1")

    // 协程
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    // 本地二维码图片识别（离线，不联网、不上传图片）
    implementation(files("libs/zxing-core-3.5.3.jar"))

    // 百度地图 Android SDK：只引入地图 + 检索 + 基础工具，不引入定位/导航以减小包体
    implementation("com.baidu.lbsyun:BaiduMapSDK_Map:7.6.4.1")
    implementation("com.baidu.lbsyun:BaiduMapSDK_Search:7.6.4.1")
    implementation("com.baidu.lbsyun:BaiduMapSDK_Util:7.6.4.1")

    testImplementation("junit:junit:4.13.2")
}
