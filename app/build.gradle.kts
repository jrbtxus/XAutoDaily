@file:Suppress("UnstableApiUsage")

import com.android.build.api.artifact.ArtifactTransformationRequest
import com.android.build.api.artifact.SingleArtifact
import com.android.build.api.variant.BuiltArtifact
import com.android.build.gradle.internal.services.getAapt2Executable
import com.android.build.gradle.internal.tasks.OptimizeResourcesTask
import org.gradle.internal.os.OperatingSystem
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Paths
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.text.SimpleDateFormat
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale
import java.util.Properties
import java.util.zip.ZipFile

fun findInPath(executable: String): String? {
    val pathEnv = System.getenv("PATH")
    return pathEnv.split(File.pathSeparator).map { folder ->
        Paths.get("${folder}${File.separator}${executable}${if (OperatingSystem.current().isWindows) ".exe" else ""}")
            .toFile()
    }.firstOrNull { path ->
        path.exists()
    }?.absolutePath
}

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("org.jetbrains.kotlin.plugin.compose")
}
// 固定的 JNI 校验目标，不能按本机签名动态改写。
val moduleSignatureMd5 = "9079A57C08651EE56CBDDE1239F64DC1"
val signingPropFile = file("signing.properties")
val signingProperties = runCatching {
    Properties().apply { signingPropFile.reader().use { load(it) } }
}.getOrNull()
val missingSigningFields = listOf("storeFilePath", "storePassword", "keyAlias", "keyPassword")
    .filter { signingProperties?.getProperty(it).isNullOrBlank() }
val signingStore = signingProperties?.getProperty("storeFilePath")?.let { projectDir.resolve(it) }

val verifyReleaseSigning = tasks.register("verifyReleaseSigning") {
    group = "verification"
    description = "检查发布专签及其与原生库固定证书指纹的一致性"
    doLast {
        val props = signingProperties ?: throw GradleException("发布专签缺失或无法读取：app/signing.properties")
        if (missingSigningFields.isNotEmpty()) {
            throw GradleException("发布专签配置缺少非空字段：${missingSigningFields.joinToString()}")
        }
        val store = signingStore?.takeIf { it.isFile && it.canRead() }
            ?: throw GradleException("发布密钥库不存在或不可读，请检查 storeFilePath")
        val alias = props.getProperty("keyAlias")
        val keyStore = try {
            KeyStore.getInstance(store, props.getProperty("storePassword").toCharArray())
        } catch (_: Exception) {
            throw GradleException("无法打开发布密钥库，请检查文件格式及 storePassword")
        }
        val cert = keyStore.getCertificate(alias)
            ?: throw GradleException("发布密钥库中找不到证书，请检查 keyAlias")
        val md5 = MessageDigest.getInstance("MD5").digest(cert.encoded)
            .joinToString("") { "%02X".format(it) }
        if (md5 != moduleSignatureMd5) {
            throw GradleException("发布证书与原生库 MODULE_SIGNATURE 不匹配，拒绝构建")
        }
        val key = runCatching { keyStore.getKey(alias, props.getProperty("keyPassword").toCharArray()) }
        if (key.getOrNull() !is PrivateKey) {
            throw GradleException("无法读取发布私钥，请检查 keyAlias 和 keyPassword")
        }
        logger.lifecycle("发布专签预检通过，证书与原生库校验目标一致")
    }
}

val appVerCode: Int by lazy {
    val versionCode = SimpleDateFormat("yyMMddHH", Locale.ENGLISH).format(Date())
    println("versionCode: $versionCode")
    versionCode.toInt()
}
val buildNum: String get() = SimpleDateFormat("MMddHH", Locale.ENGLISH).format(Date())
val appVerName: String = "3.0.37"
val updateLog = """
【功能】
- 修复 a16+ 插件加载失败的问题
- 修复 旧版 QQ cookie 获取兼容问题
""".trimIndent()

android {
    namespace = "me.teble.xposed.autodaily"

    compileSdk = 35
    buildToolsVersion = "35.0.0"
    ndkVersion = "31.0.16996043"

    defaultConfig {
        applicationId = "me.teble.xposed.autodaily"
        minSdk = 24
        targetSdk = 35
        versionCode = appVerCode
        versionName = appVerName

        externalNativeBuild {
            cmake {
                targets("xa_native")
                abiFilters("armeabi-v7a", "arm64-v8a")
                arguments("-DANDROID_STL=c++_static")
                val flags = arrayOf(
                    "-Wall",
                    "-Qunused-arguments",
                    "-fno-rtti",
                    "-fvisibility=hidden",
                    "-fvisibility-inlines-hidden",
                    "-Wno-unused-value",
                    "-Wno-unused-variable",
                    "-Wno-unused-command-line-argument",
                    "-DMMKV_DISABLE_CRYPT",
                )
                cppFlags("-std=c++20", *flags)
                cFlags("-std=c18", *flags)
                findInPath("ccache")?.let {
                    println("Using ccache $it")
                    arguments += "-DANDROID_CCACHE=$it"
                }
            }
        }
    }

    signingConfigs {
        create("config") {
            if (signingProperties != null && missingSigningFields.isEmpty()) {
                storeFile = signingStore
                storePassword = signingProperties.getProperty("storePassword")
                keyAlias = signingProperties.getProperty("keyAlias")
                keyPassword = signingProperties.getProperty("keyPassword")
            }
        }
    }

    buildFeatures {
        prefab = true
    }

    buildTypes {
        val debug by getting {
            if (missingSigningFields.isEmpty() && signingStore?.isFile == true) {
                signingConfig = signingConfigs.getByName("config")
            }
            versionNameSuffix = ".$buildNum-debug"
            val debugFlags = arrayOf<String>(
                "-DMODULE_SIGNATURE=$moduleSignatureMd5",
                "-DPKG_NAME=${namespace}",
//                "-DTEST_SIGNATURE",
            )
            externalNativeBuild {
                cmake {
                    cppFlags += debugFlags
                    cFlags += debugFlags
                    arguments(
                        "-DCMAKE_CXX_FLAGS_DEBUG=-Og",
                        "-DCMAKE_C_FLAGS_DEBUG=-Og",
                    )
                }
            }
        }
        val release by getting {
            signingConfig = signingConfigs.getByName("config")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles("proguard-rules.pro")
            externalNativeBuild {
                cmake {
                    val releaseFlags = arrayOf<String>(
                        "-ffunction-sections",
                        "-fdata-sections",
                        "-Wl,--gc-sections",
                        "-Oz",
                        "-Wl,--exclude-libs,ALL",
                        "-flto=full",
                    )
                    cppFlags += releaseFlags
                    cFlags += releaseFlags
                    val configFlags = arrayOf(
                        "-Oz",
                        "-DNDEBUG",
                        "-DPKG_NAME=${namespace}",
                        "-DMODULE_SIGNATURE=$moduleSignatureMd5"
                    ).joinToString(" ")
                    arguments(
                        "-DCMAKE_BUILD_TYPE=Release",
                        "-DCMAKE_CXX_FLAGS_RELEASE=$configFlags",
                        "-DCMAKE_C_FLAGS_RELEASE=$configFlags",
                    )
                }
            }
        }
    }

    compileOptions {
        sourceCompatibility(JavaVersion.VERSION_17)
        targetCompatibility(JavaVersion.VERSION_17)
        isCoreLibraryDesugaringEnabled = true
    }

    kotlinOptions {
        jvmTarget = "17"
        freeCompilerArgs = listOf(
            "-Xno-param-assertions",
            "-Xno-call-assertions",
            "-Xno-receiver-assertions",
            "-opt-in=kotlin.RequiresOptIn",
        )
    }

    packagingOptions {
        resources {
            excludes += arrayOf("**")
        }
    }


    lint {
        abortOnError = false
    }

    dependenciesInfo {
        includeInApk = false
    }
    androidResources {
        additionalParameters += arrayOf("--allow-reserved-package-id", "--package-id", "0x62")
    }
    buildFeatures {
        compose = true
        buildConfig = true
        aidl = true
    }

    externalNativeBuild {
        cmake {
            path("src/main/cpp/CMakeLists.txt")
            version = "3.22.1+"
        }
    }
    packagingOptions {
        jniLibs.excludes += arrayOf("lib/**/liblog.so", "lib/**/libz.so")
    }
}

abstract class CopyApksTask : DefaultTask() {
    @get:Internal
    abstract val transformer: Property<(input: BuiltArtifact) -> File>

    @get:InputDirectory
    abstract val apkFolder: DirectoryProperty

    @get:OutputDirectory
    abstract val outFolder: DirectoryProperty

    @get:Internal
    abstract val transformationRequest: Property<ArtifactTransformationRequest<CopyApksTask>>

    @TaskAction
    fun taskAction() = transformationRequest.get().submit(this) { builtArtifact ->
        File(builtArtifact.outputFile).copyTo(transformer.get()(builtArtifact), true)
    }
}

androidComponents.onVariants { variant ->
    if (variant.name != "release") return@onVariants
    val updateArtifact = project.tasks.register<CopyApksTask>("copy${variant.name.capitalize()}Apk")
    val transformationRequest = variant.artifacts.use(updateArtifact)
        .wiredWithDirectories(CopyApksTask::apkFolder, CopyApksTask::outFolder)
        .toTransformMany(SingleArtifact.APK)
    updateArtifact.configure {
        this.transformationRequest.set(transformationRequest)
        transformer.set { builtArtifact ->
            File(projectDir, "${variant.name}/XAutoDaily_${builtArtifact.versionName}.apk")
        }
    }
    // update version.json
    findInPath("git")?.let {
        val stdout = ByteArrayOutputStream()
        val appGradlePath = "app/build.gradle.kts"
        val cmd = exec {
            workingDir = project.rootDir

            val cmdLine = if (OperatingSystem.current().isWindows) {
                arrayOf("cmd", "/c", "for /f usebackq^ tokens^=2^ delims^=^\" %G in (`git diff $appGradlePath ^| findstr /r /c:\"^+val[ ]appVerName\"`) do @echo %G")
            } else {
                arrayOf("sh", "-c", "git diff $appGradlePath | grep -e '^+val appVerName' | awk -F '\"' '{print \$2}'")
            }
            commandLine(*cmdLine)
            standardOutput = stdout
            // 没有更新版本号，会返回非0导致构建失败
            isIgnoreExitValue = true
        }
        if (cmd.exitValue == 0 && stdout.size() > 0) {
            println("version be updated to ${stdout.toString().trim()}")
            val versionJson = File(project.rootDir, "app-meta.json")
            val formatTime = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
                .format(LocalDateTime.now())
            versionJson.writeText("""
                {
                    "versionName": "$appVerName",
                    "versionCode": $appVerCode,
                    "updateTime": "$formatTime",
                    "updateLog": "${updateLog.replace("\n", "\\n")}"
                }
            """.trimIndent())
        }
    }
}

configurations.all {
    exclude("org.jetbrains.kotlin", "kotlin-stdlib-jdk7")
    exclude("org.jetbrains.kotlin", "kotlin-stdlib-jdk8")
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    // 本地回执测试使用仓库内的消息模型，正式应用仍只编译引用宿主接口。
    testImplementation(project(":stub"))
    implementation(project(":dexkit"))
    implementation(project(":mmkv"))
    compileOnly(project(":stub"))

    compileOnly("de.robv.android.xposed:api:82")
    implementation("com.github.kyuubiran:EzXHelper:1.0.3")

    implementation("com.google.protobuf:protobuf-kotlin-lite:3.21.2")
    compileOnly("com.google.protobuf:protoc:3.21.2")
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")

    // jetpack compose
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.compose.ui:ui:${rootProject.extra["composeVersion"]}")
    implementation("androidx.compose.ui:ui-tooling:${rootProject.extra["composeVersion"]}")
    implementation("androidx.compose.material:material:${rootProject.extra["composeVersion"]}")
    implementation("androidx.compose.material:material-icons-core:1.7.8")
    implementation("androidx.navigation:navigation-compose:2.8.9")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("cn.hutool:hutool-core:5.8.0.M1")
    implementation("com.squareup.okhttp3:okhttp:4.9.3")
    // Other
    implementation("com.hankcs:aho-corasick-double-array-trie:1.2.3")
    implementation("net.bytebuddy:byte-buddy-android:1.18.8")
    implementation("com.charleskorn.kaml:kaml:0.44.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1")
    // implementation ("org.apache-extras.beanshell:bsh:2.0b6")
    // shizuku
    implementation("dev.rikka.shizuku:api:13.1.3")
    implementation("dev.rikka.shizuku:provider:13.1.3")
}

val adbExecutable: String = androidComponents.sdkComponents.adb.get().asFile.absolutePath

val restartQQ = task("restartQQ").doLast {
    exec {
        commandLine(adbExecutable, "shell", "am", "force-stop", "com.tencent.mobileqq")
    }
    exec {
        commandLine(
            adbExecutable, "shell", "am", "start",
            "$(pm resolve-activity --components com.tencent.mobileqq)"
        )
    }
}

// 在 AGP 的资源任务完成后、产物交给打包任务前处理；复用其实际 AAPT2（含 override）和输出目录。
tasks.withType<OptimizeResourcesTask>().configureEach {
    if (name != "optimizeReleaseResources") return@configureEach
    val skip = providers.gradleProperty("skipReleaseResOptimization").orNull?.toBooleanStrict() ?: false
    inputs.property("skipReleaseResOptimization", skip)
    doLast {
        if (skip) {
            logger.lifecycle("已明确跳过发布资源名称压缩（skipReleaseResOptimization=true）")
            return@doLast
        }
        val tool = aapt2.getAapt2Executable().toFile()
        val archives = optimizedProcessedRes.asFileTree.matching { include("**/*.ap_") }.files
        if (archives.isEmpty()) throw GradleException("发布资源名称压缩失败：未找到 AGP 输出的资源包")
        for (archive in archives) {
            val tmp = Files.createTempFile(archive.parentFile.toPath(), archive.name, ".opt")
            try {
                exec { commandLine(tool, "optimize", "--collapse-resource-names", "-o", tmp, archive) }
                ZipFile(tmp.toFile()).use {
                    check(it.getEntry("resources.arsc") != null) { "优化结果缺少 resources.arsc" }
                }
                Files.move(tmp, archive.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
                logger.lifecycle("发布资源名称已压缩：${archive.name}（$tool）")
            } catch (e: Exception) {
                throw GradleException("发布资源名称压缩失败：${archive.name}（$tool）", e)
            } finally {
                Files.deleteIfExists(tmp)
            }
        }
    }
}
tasks.register("optimizeReleaseRes") {
    dependsOn("optimizeReleaseResources")
}
tasks.configureEach {
    when (name) {
        "preReleaseBuild", "validateSigningRelease" -> dependsOn(verifyReleaseSigning)
        "installDebug" -> {
            finalizedBy(restartQQ)
        }
    }
}
