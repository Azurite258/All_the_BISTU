plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

android {
    namespace = "com.bistu.allthebistu"
    compileSdk {
        version = release(37)
    }

    // Debug 保留演示账号；Release 默认关闭，仅明确制作内部演示包时可显式开启。
    // 只接受 true / false（不认 1 / 0 / TRUE）：写错了要当场报错，不能悄悄当成 false，
    // 否则「以为关掉了演示账号、其实没关」或反之，都要等装机才发现。
    val testAccountOverride = providers.gradleProperty("testAccount").orNull?.let { raw ->
        raw.trim().toBooleanStrictOrNull()
            ?: error("-PtestAccount 只接受 true 或 false，收到的是 \"$raw\"")
    }

    defaultConfig {
        applicationId = "com.bistu.allthebistu"
        minSdk = 33
        targetSdk = 37
        versionCode = 65
        versionName = "alpha-0.29-a"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

    }

    buildTypes {
        debug {
            buildConfigField("boolean", "TEST_ACCOUNT_ENABLED", (testAccountOverride ?: true).toString())
        }
        release {
            buildConfigField("boolean", "TEST_ACCOUNT_ENABLED", (testAccountOverride ?: false).toString())
            optimization {
                enable = true
                // 注意：不要把 kotlin.** 放进 packageScope。
                // kotlin-stdlib 的内部类（如 kotlin.sequences.d）被混淆后，
                // 会破坏类继承关系，运行时抛 IllegalAccessError 直接闪退。
                packageScope = setOf("androidx.**", "kotlinx.**")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        compose = true
        // AGP 8+ 默认不生成 BuildConfig，这里显式打开
        buildConfig = true
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation("androidx.compose.material:material-icons-core")
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)

    // JSON 解析
    implementation(libs.kotlinx.serialization.json)

    // 网络请求（用 Cookie 调教务系统接口）
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // 超星学习通只有网页端接口，作业/课程都是 HTML，用 jsoup 解析比正则稳
    implementation("org.jsoup:jsoup:1.18.2")
    implementation("androidx.webkit:webkit:1.12.1")

    // SM2 国密加密（学校登录用）
    implementation("com.tencent.kona:kona-crypto:1.0.14")
    implementation("com.tencent.kona:kona-provider:1.0.14")

    // 本地数据库（缓存课表）
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    // 偏好存储
    implementation(libs.androidx.datastore.preferences)

    // 后台定时任务：课程提醒的每日兜底重排
    implementation("androidx.work:work-runtime-ktx:2.10.0")

    testImplementation(libs.junit)
    // JVM 单元测试需要真实的 org.json 实现（Android SDK 里只有 stub，调用即抛异常）
    testImplementation("org.json:json:20240303")
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)
}