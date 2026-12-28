import java.util.Properties
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI
import java.security.MessageDigest
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

// 互传任意文件：测试版（versionName 带 -beta.N 之类后缀）开，正式版关，与主仓桌面端同一条规则。
// 核心侧由 scripts/build-rust.sh 读同一个 versionName 决定；要强制开关时两边一起给：
// -PanyFile=true|false 与 ANY_FILE=1|0 scripts/build-rust.sh。
// 关时接收页、前台服务、通知按钮与前台服务权限都不进清单，任意文件的分享入口保持禁用
val anyFileOverride = (findProperty("anyFile") as String?)?.trim()?.toBooleanStrict()

android {
    namespace = "com.windinput.ime"
    // miuix 0.9.3 要求 compileSdk ≥ 37；AGP 8.13 官方推荐上限 36，
    // 已在 gradle.properties 里 suppressUnsupportedCompileSdk 抑制告警
    //
    // ⚠ API 37 起 SDK 平台包带**小版本号**（platforms;android-37.0 / 37.1 / 37.2），
    // 光写 compileSdk = 37 时 AGP 去找 hash "android-37"，新装的 SDK 里没有这个目录，
    // 报的是「Failed to find target with hash string 'android-37'」——看着像 SDK 没装全，
    // 其实是命名变了。compileSdkMinor 把 hash 补成 "android-37.0"。
    compileSdk = 37
    compileSdkMinor = 0

    defaultConfig {
        applicationId = "com.windinput.ime"
        minSdk = 26
        targetSdk = 36
        versionCode = 133
        versionName = "0.6.0-beta.1"
        // 仪器测试（androidTest）：自绘控件的无障碍动作等要在真实 Android 运行时里验
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    val anyFile = anyFileOverride ?: defaultConfig.versionName!!.contains('-')
    defaultConfig.buildConfigField("boolean", "ANY_FILE", anyFile.toString())

    // 互传任意文件的清单片段（前台服务权限、接收页、服务、通知按钮）只在开关开时合入：
    // 作为 debug / release 源集的清单叠加到 main 上，关着的构建里一项都没有
    if (anyFile) {
        sourceSets.getByName("debug").manifest.srcFile("src/anyFile/AndroidManifest.xml")
        sourceSets.getByName("release").manifest.srcFile("src/anyFile/AndroidManifest.xml")
    }

    // ── 签名 ─────────────────────────────────────────────────────────
    // 一把密钥签**所有**包（debug 与 release 不分），任何机器构出来的包互相都能覆盖安装。
    // 密钥文件与密码放 local.properties（已 gitignore）的 signing.* 四项，绝不进仓库。
    // 没给这四项（别人 clone、CI）：debug 回退到仓库里公开的 keystore/debug.keystore，
    // release 保持未签名——宁可装不上，也不能悄悄签出一个"看着像正式包"的东西。
    val localProps = Properties().apply {
        val f = rootProject.file("local.properties")
        if (f.isFile) f.inputStream().use { load(it) }
    }
    val personalSigning = listOf(
        "signing.storeFile", "signing.storePassword", "signing.keyAlias", "signing.keyPassword",
    ).map { localProps.getProperty(it) }.takeIf { values -> values.all { it != null } }

    signingConfigs {
        getByName("debug") {
            if (personalSigning != null) {
                val (store, storePass, alias, keyPass) = personalSigning
                storeFile = rootProject.file(store!!)
                storePassword = storePass
                keyAlias = alias
                keyPassword = keyPass
            } else {
                storeFile = rootProject.file("keystore/debug.keystore")
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
    }

    // 官方同步测试地址：只进 debug 包，-PsyncApi=… 或 local.properties 的 sync.api 指定，启动时写入 WIND_SYNC_API
    val syncApi = ((findProperty("syncApi") as String?) ?: localProps.getProperty("sync.api") ?: "").trim()
    require(syncApi.isEmpty() || Regex("^https?://[^\\s\"\\\\]+$").matches(syncApi)) { "syncApi 须为 http(s) 地址: $syncApi" }

    buildTypes {
        debug {
            buildConfigField("String", "SYNC_API", "\"$syncApi\"")
        }
        release {
            buildConfigField("String", "SYNC_API", "\"\"")
            // R8：dex 由约 25MB 缩到约 4MB，类少了冷启动也少加载；JNA / UniFFI 的反射入口在 proguard-rules.pro
            isMinifyEnabled = true
            isShrinkResources = true
            // 正式包只给真机：x86_64 核心 .so 有 21MB，只有模拟器用（模拟器测试走 debug 包）
            ndk { abiFilters += "arm64-v8a" }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            // 同一把：有个人密钥才签 release
            if (personalSigning != null) signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    // release 包直接带版本号命名（WindInputAndroid-0.3.0-dev.N.apk），发出去的文件一眼可辨、
    // 多个版本放一起不互相覆盖；与发版工作流 dist/ 里的命名一致。debug 包名不动，测试脚本照用
    applicationVariants.all {
        val variant = this
        if (variant.buildType.name == "release") {
            outputs.all {
                (this as com.android.build.gradle.internal.api.BaseVariantOutputImpl).outputFileName =
                    "WindInputAndroid-${variant.versionName}.apk"
            }
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

// 单测直接读 src/main/assets 下的清单、布局、词库（BundledSchemasTest、LayoutParserTest…），
// 不声明为输入的话只改资源时 Gradle 判定测试 up-to-date、跳过不跑，缺文件也照样「通过」
tasks.withType<Test>().configureEach {
    inputs.dir("src/main/assets").withPathSensitivity(PathSensitivity.RELATIVE)
    // FactoryConfigSyncTest 对照主仓出厂配置：主仓改了也要重跑（单独 clone 本仓时没有，不声明）
    rootProject.file("../WindInput/data/config.toml").takeIf { it.isFile }?.let {
        inputs.file(it).withPathSensitivity(PathSensitivity.NONE)
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    // 官方同步登录用 Custom Tab 打开授权页
    implementation(libs.androidx.browser)
    // ExploreByTouchHelper：自绘键盘 / 候选栏的无障碍虚拟节点（TalkBack、uiautomator 都靠它看见键）
    implementation(libs.androidx.customview)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.ui.tooling.preview)
    debugImplementation(libs.androidx.compose.ui.tooling)
    implementation(libs.miuix.ui)
    implementation(libs.miuix.icons)
    // 设置行（ArrowPreference / SwitchPreference / SliderPreference …），自带图标位与 miuix 的行高、分隔与点按反馈
    implementation(libs.miuix.preference)
    // TOML 解析（布局/设置清单；正式配置链路由 Rust wind-config 负责）
    implementation(libs.tomlj)
    implementation(libs.androidx.recyclerview)
    // UniFFI 生成绑定的运行时依赖（JNA 需 @aar 变体）
    implementation(libs.jna) { artifact { type = "aar" } }
    implementation(libs.kotlinx.coroutines)

    testImplementation(libs.junit)
    // android.jar 里的 org.json 在 JVM 单测中只是桩（方法全抛异常）；词库统计的格式化要真解析
    testImplementation(libs.org.json)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
}

// ── 联想小模型 assoc_nn.bin ─────────────────────────────────────────
// 约 37 MB 的二进制，不入库：发布在公开仓 WindInputModels 的 Release，地址 / sha256 钉在主仓
// scripts/lib/models.env（模型格式随核心代码走，以核心检出为准，两仓不各钉一份）。
// 构建时下载到 Gradle 用户目录的缓存（clean 不丢、多个工作树共用），校验 sha256 后放进
// build/generated/ 下作为额外的 assets 源目录，打包进 assets/data/assoc/。
// 主仓不在旁边或 models.env 里没有这一项（老版本核心不认模型）：debug 包只告警、不带模型（联想照出，
// 只是不重排）；release 包直接失败——模型是正式功能，不能悄悄发出一个没带的包。
@org.gradle.work.DisableCachingByDefault(because = "大文件下载，放进构建缓存只是多存一份")
abstract class FetchAssocModel : DefaultTask() {
    @get:Input abstract val url: Property<String>
    @get:Input abstract val sha256: Property<String>
    @get:Internal abstract val cacheDir: DirectoryProperty
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    private fun sha256Of(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input ->
            val buf = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    @TaskAction
    fun fetch() {
        val want = sha256.get().lowercase()
        val cached = cacheDir.get().dir(want).file("assoc_nn.bin").asFile
        if (!(cached.isFile && sha256Of(cached) == want)) {
            cached.parentFile.mkdirs()
            val part = File.createTempFile("assoc_nn", ".part", cached.parentFile)   // 两个变体可能并行下载
            logger.lifecycle("下载联想小模型: ${url.get()}")
            // JVM 不认 HTTPS_PROXY 环境变量（curl / PowerShell 都认）；没用 -Dhttps.proxyHost 显式指定时照它走
            val envProxy = (System.getenv("HTTPS_PROXY") ?: System.getenv("https_proxy"))
                ?.takeIf { System.getProperty("https.proxyHost") == null && it.isNotBlank() }
                ?.let { URI(if ("://" in it) it else "http://$it") }
            val conn = if (envProxy != null) {
                URI(url.get()).toURL().openConnection(
                    Proxy(Proxy.Type.HTTP, InetSocketAddress(envProxy.host, envProxy.port.takeIf { it > 0 } ?: 80)),
                )
            } else {
                URI(url.get()).toURL().openConnection()
            }
            conn.getInputStream().use { input ->
                part.outputStream().use { input.copyTo(it) }
            }
            val got = sha256Of(part)
            if (got != want) {
                part.delete()
                throw GradleException("联想小模型 sha256 不符: 期望 $want，实得 $got（${url.get()}）")
            }
            part.renameTo(cached) || throw GradleException("无法写入 $cached")
        }
        val out = outputDir.get().dir("data/assoc").asFile
        out.mkdirs()
        cached.copyTo(File(out, "assoc_nn.bin"), overwrite = true)
    }
}

val modelsEnv: Map<String, String> = rootProject.file("../WindInput/scripts/lib/models.env")
    .takeIf { it.isFile }
    ?.readLines()
    ?.mapNotNull { Regex("""^\s*([A-Z0-9_]+)=(\S+)\s*$""").find(it)?.destructured }
    ?.associate { (k, v) -> k to v }
    .orEmpty()

val assocNnUrl = modelsEnv["ASSOC_NN_URL"]
val assocNnSha = modelsEnv["ASSOC_NN_SHA256"]
if (assocNnUrl != null && assocNnSha != null) {
    // 必须走 addGeneratedSourceDirectory：sourceSets 的 assets.srcDir(provider) 不会带上任务依赖，
    // 下载任务根本不跑，包里悄悄少了模型也不报错
    androidComponents.onVariants { variant ->
        val fetch = tasks.register<FetchAssocModel>("fetch${variant.name.replaceFirstChar { it.uppercase() }}AssocModel") {
            url.set(assocNnUrl)
            sha256.set(assocNnSha)
            cacheDir.set(File(gradle.gradleUserHomeDir, "caches/windinput-models/assoc_nn"))
        }
        variant.sources.assets?.addGeneratedSourceDirectory(fetch, FetchAssocModel::outputDir)
    }
} else {
    val missing = "未找到主仓 scripts/lib/models.env 的 ASSOC_NN_URL / ASSOC_NN_SHA256"
    logger.warn("$missing：APK 不带联想小模型")
    tasks.matching { it.name == "preReleaseBuild" }.configureEach {
        doFirst { throw GradleException("$missing，release 包必须带联想小模型：核心换成含 models.env 的版本") }
    }
}
