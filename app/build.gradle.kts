plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.androidx.baselineprofile)
}

android {
    namespace = "com.radium.inkwell"
    compileSdk = 37
    // Miuix 的 AAR 元数据要求 37.2。CI 三条工作流安装同一平台。
    compileSdkMinor = 2

    defaultConfig {
        applicationId = "com.radium.inkwell"
        manifestPlaceholders["translationEnginePackage"] = "com.radium.inkwell.translationengine"
        minSdk = 30
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        targetSdk = 37
        // 版本号单点配置在 gradle/libs.versions.toml 的 [versions] inkwell
        // versionCode = 基础版本 × 1000 + 预发布序号，正式版记 999：
        //   0.3.12-beta.1 → 312001，0.3.12-beta.2 → 312002，0.3.12 → 312999
        // 从前预发布后缀被忽略，同一基础版本的所有 beta 与正式版同码。同码允许覆盖安装，于是
        // beta.3 上装回 beta.1 系统也不拦 —— 旧包的数据库版本更低时，Room 走降级兜底
        // （fallbackToDestructiveMigrationOnDowngrade）把整个书库静默清空。现在每一版严格递增，
        // 装回旧包会被系统按降级拒掉。旧方案发出过的最大码是 0.3.11 → 311，新方案任何一版都远大于它。
        val appVersion = libs.versions.inkwell.get()
        versionName = appVersion
        val baseCode = appVersion.substringBefore("-").split(".").let { (major, minor, patch) ->
            major.toInt() * 10000 + minor.toInt() * 100 + patch.toInt()
        }
        val preRelease = appVersion.substringAfter("-", missingDelimiterValue = "")
        val preNumber = if (preRelease.isEmpty()) {
            999
        } else {
            // tag 历史里只有 beta.N 一种写法；别的后缀在配置期直接报错，免得悄悄算出一个不递增的码
            Regex("""beta\.(\d+)""").matchEntire(preRelease)?.groupValues?.get(1)?.toInt()
                ?.takeIf { it in 1..998 }
                ?: error("预发布后缀只支持 beta.1 ~ beta.998，实际是「$preRelease」")
        }
        versionCode = baseCode * 1000 + preNumber
    }

    // 正式签名从环境变量注入（CI 用）；未配置时回落 debug 签名，本地开发无感
    val hasReleaseSigning = !System.getenv("SIGNING_KEYSTORE_PATH").isNullOrBlank()
    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = file(System.getenv("SIGNING_KEYSTORE_PATH"))
                storePassword = System.getenv("SIGNING_STORE_PASSWORD")
                keyAlias = System.getenv("SIGNING_KEY_ALIAS")
                keyPassword = System.getenv("SIGNING_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            // Debug builds use the dedicated debug signature and package ID so they can be
            // installed beside a signed beta without touching the user's production data.
            applicationIdSuffix = ".debug"
            manifestPlaceholders["translationEnginePackage"] = "com.radium.inkwell.translationengine.debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = if (hasReleaseSigning) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    packaging {
        resources.excludes += "META-INF/{AL2.0,LGPL2.1}"
    }
}

kotlin {
    jvmToolchain(21)
}

// Baseline Profile 夹具（ProfileSeed）只在生成器跑的那两个变体里开。
// MainActivity 认启动 extra 导入一本「Benchmark」txt；而桌面 alias 是 exported 的，任何应用都能带着
// 这个 extra 拉起我们 —— 正式包里放着它，就是谁都能往用户书架上塞一本书，再经 WebDAV 扩散到所有设备。
// 不能按 debuggable 判：baselineprofile 插件生成的 nonMinifiedRelease / benchmarkRelease 都不可调试，
// 按它关掉，profile 就生成不出来了。默认值 false 在 res/values/profile_seed.xml。
val sourceShareOrigin = providers.environmentVariable("INKWELL_SOURCE_ORIGIN")
    .orElse("").map { it.trim().trimEnd('/') }

androidComponents {
    onVariants(selector().withBuildType("release")) {
        it.packaging.jniLibs.useLegacyPackaging.set(true)
    }

    // AGP 9 起 resValues 默认关闭，关着时下面的 put 只换来一句警告、什么都不生成
    finalizeDsl { android -> android.buildFeatures.resValues = true }
    onVariants { variant ->
        variant.resValues.put(
            variant.makeResValueKey("string", "source_share_origin"),
            sourceShareOrigin.map { origin ->
                require(origin.isEmpty() || Regex("""https://[a-z0-9.-]+(?::[0-9]+)?""").matches(origin)) {
                    "INKWELL_SOURCE_ORIGIN 必须是 HTTPS origin"
                }
                com.android.build.api.variant.ResValue(origin, "允许直接预览书源的分享站 origin")
            },
        )
        if (variant.buildType == "nonMinifiedRelease" || variant.buildType == "benchmarkRelease") {
            variant.resValues.put(
                variant.makeResValueKey("bool", "profile_seed_enabled"),
                com.android.build.api.variant.ResValue("true", "Baseline Profile 生成器专用变体"),
            )
        }
    }
}

// 只筛选生成的 Baseline Profile，Startup Profile 仍保留完整的启动布局规则。
baselineProfile {
    filter { include("com.radium.inkwell.**") }
}

// Compose 编译器指标：哪些 composable 不可跳过（non-skippable）、哪些入参类型不稳定。
// 默认关闭 —— 开着会给每次编译多写一批报告文件，平时不需要。要看时：
//   ./gradlew :app:assembleRelease -PcomposeMetrics
// 产物在 app/build/compose_metrics/，*-composables.txt 是逐函数的 skippable/restartable 结论。
composeCompiler {
    if (project.hasProperty("composeMetrics")) {
        reportsDestination = layout.buildDirectory.dir("compose_metrics")
        metricsDestination = layout.buildDirectory.dir("compose_metrics")
    }
}

// 留存数据库结构，升级测试将历史迁移结果与 Room 当前生成的结构逐表核对。
ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

tasks.withType<Test>().configureEach {
    inputs.dir(layout.projectDirectory.dir("schemas")).withPropertyName("roomSchemas")
}

dependencies {
    // Miuix 负责界面。仅禁止 Material 控件和图标包，保留双栏导航和窗口尺寸计算。
    // 使用约束让意外引入的传递依赖在解析时明确报错，避免静默排除后运行时缺类。
    constraints {
        listOf(
            "androidx.compose.material3:material3",
            "androidx.compose.material:material",
            "androidx.compose.material:material-icons-core",
            "androidx.compose.material:material-icons-extended",
        ).forEach { module ->
            for (suffix in listOf("", "-android")) {
                add("implementation", module + suffix) {
                    version { rejectAll() }
                    because("Inkwell 使用 Miuix 控件和 Miuix Symbol 图标")
                }
            }
        }
    }
    implementation(project(":core"))
    implementation(project(":reader"))

    // 装包时把 Baseline Profile 交给 ART 去 AOT 编译。**没有它 profile 进了包也不生效**
    // （Play 会自己装，但我们走的是 GitHub Release + 自建中转，只能自己装）
    implementation(libs.androidx.profileinstaller)
    // 生成器模块的产物由此并进 :app 的包
    baselineProfile(project(":baselineprofile"))

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(project(":translation-ipc"))

    val composeBom = platform(libs.compose.bom)
    implementation(composeBom)
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.foundation)
    implementation(libs.miuix.ui)
    implementation(libs.miuix.preference)
    implementation(libs.miuix.icons.symbol)
    implementation(libs.miuix.blur)
    implementation(libs.miuix.material)
    implementation(libs.miuix.glass)

    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.webkit)
    implementation(libs.androidx.navigation3.runtime)
    implementation(libs.androidx.navigation3.ui)
    implementation(libs.androidx.lifecycle.viewmodel.navigation3)
    implementation(libs.androidx.material3.adaptive)
    implementation(libs.androidx.material3.adaptive.layout)
    implementation(libs.androidx.material3.adaptive.navigation3)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.biometric)
    implementation(libs.androidx.lifecycle.viewmodel.compose)

    implementation(libs.room.runtime)
    ksp(libs.room.compiler)
    implementation(libs.datastore.preferences)

    implementation(libs.koin.android)
    implementation(libs.koin.compose.viewmodel)

    implementation(libs.okhttp)
    implementation(libs.zxing.embedded)
    implementation(libs.zxing.core)
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
    // 金标联盟（ITGSA）SharedView Kit：一镜到底跨 Activity 转场（运行期由支持协议的厂商 ROM 承接，
    // AAR 自带 consumer proguard 规则，本地集成免引入明文 HTTP Nexus 仓库）。
    implementation(files("libs/sharedview-kit-1.0.0.5.aar"))

    testImplementation(libs.junit)
    testImplementation(libs.kotlin.test)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
    // 迁移 SQL 在电脑上跑真 SQLite（DropColumnsTest）
    testImplementation(libs.sqlite.bundled.jvm)

    // WebView 渲染只能在真机/模拟器上验证，JVM 单测覆盖不到
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(libs.okhttp.mockwebserver)
}
