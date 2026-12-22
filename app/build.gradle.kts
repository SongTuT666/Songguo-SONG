import java.io.FileInputStream

import java.util.Properties



plugins {

    alias(libs.plugins.android.application)


    alias(libs.plugins.kotlin.compose)

    alias(libs.plugins.kotlin.serialization)

    alias(libs.plugins.hilt)

    alias(libs.plugins.ksp)

}



// ── 发布签名配置：私有密钥与应用源码分开保存 ──

// 文件内容示例：

//   storeFile=songguo.keystore

//   storePassword=你的密码

//   keyAlias=songguo

//   keyPassword=你的密码

val externalKeystoreProp = providers.gradleProperty("song.keystoreProperties").orNull
val keystorePropertiesFile = if (!externalKeystoreProp.isNullOrBlank()) file(externalKeystoreProp) else rootProject.file(".private/signing/keystore.properties")

val keystoreProperties = Properties()

val hasReleaseSigning = keystorePropertiesFile.exists()

if (hasReleaseSigning) {

    keystorePropertiesFile.inputStream().use { keystoreProperties.load(it) }

}



val localProperties = Properties().apply {

    val file = rootProject.file("local.properties")

    if (file.exists()) load(FileInputStream(file))

}

val spotifyClientId = localProperties.getProperty("spotify.clientId", "")



// Open-source distribution: never embed private playback account credentials by default.
val embedPlaybackAccounts = providers.gradleProperty("song.embedPlaybackAccounts").map(String::toBoolean).getOrElse(false)

val privatePlaybackAssets = tasks.register("preparePrivatePlaybackAssets") {

    val destination = layout.buildDirectory.dir("generated/privatePlaybackAssets")

    val credentials = rootProject.file(".private/signing/private-playback-accounts.json")

    inputs.property("embedPlaybackAccounts", embedPlaybackAccounts)

    outputs.dir(destination)

    if (embedPlaybackAccounts) {

        require(credentials.isFile) { "Private playback account configuration is missing" }

        inputs.file(credentials)

    }

    doLast {

        val directory = destination.get().asFile.apply { mkdirs() }

        val target = directory.resolve("private-playback-accounts.json")

        if (embedPlaybackAccounts) credentials.copyTo(target, overwrite = true)

        else if (target.exists()) check(target.delete())

    }

}

tasks.matching { it.name == "preBuild" }.configureEach { dependsOn(privatePlaybackAssets) }



android {

    namespace = "com.songguomusic.app"

    compileSdk = 37



    defaultConfig {

        applicationId = "com.songguomusic.app"

        minSdk = 26

        targetSdk = 34

        versionCode = 50

        versionName = "1.0.46"

        buildConfigField("boolean", "SONG_RENDER_OBSERVATION",
            providers.gradleProperty("song.renderTracing")
                .orElse(providers.environmentVariable("SONG_RENDER_TRACING"))
                .map(String::toBoolean).getOrElse(false).toString())

        buildConfigField("String", "SPOTIFY_CLIENT_ID", "\"$spotifyClientId\"")



        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        vectorDrawables {

            useSupportLibrary = true

        }

    }



    signingConfigs {

        val developmentKeystore = rootProject.file(".private/signing/debug.keystore")

        if (developmentKeystore.exists()) {

            getByName("debug").storeFile = developmentKeystore

        }

        if (hasReleaseSigning) {

            create("release") {

                keyAlias = keystoreProperties["keyAlias"] as String

                keyPassword = keystoreProperties["keyPassword"] as String

                storeFile = keystorePropertiesFile.parentFile.resolve(keystoreProperties["storeFile"] as String)

                storePassword = keystoreProperties["storePassword"] as String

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

            if (hasReleaseSigning) {

                signingConfig = signingConfigs.getByName("release")

            }

        }

        create("benchmark") {

            initWith(getByName("release"))

            // Unified formal signing so benchmark and release share the same certificate.

            signingConfig = if (hasReleaseSigning) signingConfigs.getByName("release") else signingConfigs.getByName("debug")

            isDebuggable = false

            matchingFallbacks += "release"

        }

    }



    // Allows data-preserving device tests against the development-signed release-like APK.

    testBuildType = providers.gradleProperty("song.testBuildType").getOrElse("debug")

    // The preparation task is already attached to preBuild. AGP 9 requires a
    // concrete directory here instead of a TaskProvider in the SourceSet DSL.
    sourceSets.getByName("main").assets.directories +=
        layout.buildDirectory.dir("generated/privatePlaybackAssets").get().asFile.absolutePath



    compileOptions {

        sourceCompatibility = JavaVersion.VERSION_17

        targetCompatibility = JavaVersion.VERSION_17

    }






    buildFeatures {

        compose = true

        buildConfig = true

    }



    lint {

        checkReleaseBuilds = false

        abortOnError = false

    }



    androidResources {

        localeFilters += listOf("zh", "zh-rCN", "zh-rTW", "en")

    }

    packaging {
        // The optional stem runtime stays compressed in the universal offline APK.
        jniLibs.useLegacyPackaging = true
        jniLibs.excludes += listOf(
            "**/libdatastore_shared_counter.so",
        )

        resources {

            excludes += listOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "/META-INF/*.version",
                "/META-INF/*.kotlin_module",
                "/META-INF/com/android/build/gradle/aar-metadata.properties",
                "/kotlin/**",
                "DebugProbesKt.bin",
                "kotlin-tooling-metadata.json",
            )

        }

    }

}



ksp {

    arg("room.schemaLocation", "$projectDir/schemas")

}

composeCompiler {
    stabilityConfigurationFiles.add(layout.projectDirectory.file("compose_compiler_config.conf"))
}

// Strip redundant Kotlin null-check intrinsic bytecode on hot Compose/draw/shader paths.
tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    compilerOptions {
        freeCompilerArgs.addAll(
            "-Xno-param-assertions",
            "-Xno-call-assertions",
            "-Xno-receiver-assertions",
        )
    }
}

// Keep offline builds self-contained without needing the optional Play Console compose-group-mapping artifact.
tasks.matching { it.name.contains("ComposeMapping") }.configureEach {
    enabled = false
}

// Strip unused OkHttp PublicSuffixDatabase.list (zero Cookie.parse/topPrivateDomain callers)
// and trim non-license comments/whitespace from merged Release/Benchmark JS assets without
// modifying readable GPL-3.0 sources in app/src/main/assets or hash-pinned model weights.
tasks.matching { it.name == "mergeReleaseAssets" || it.name == "mergeBenchmarkAssets" }.configureEach {
    doLast {
        outputs.files.files.forEach { outDir ->
            if (!outDir.isDirectory) return@forEach
            val psl = outDir.resolve("PublicSuffixDatabase.list")
            if (psl.isFile) psl.delete()
            val jsTargets = buildList {
                outDir.resolve("emily").listFiles()?.forEach { f ->
                    if (f.isFile && f.extension == "js" &&
                        f.name != "three.min.js" &&
                        f.name != "song-stage-model.js"
                    ) add(f)
                }
                val cdRenderer = outDir.resolve("daily_cd/renderer.js")
                if (cdRenderer.isFile) add(cdRenderer)
                listOf(
                    "music_plugins_runtime/host.js",
                    "qishui_verification/verify.js",
                ).forEach { rel ->
                    val file = outDir.resolve(rel)
                    if (file.isFile) add(file)
                }
            }
            jsTargets.forEach { jsFile ->
                val raw = jsFile.readText(Charsets.UTF_8)
                val slim = slimMergedJsPreserveLicenses(raw)
                if (slim.length < raw.length) jsFile.writeText(slim, Charsets.UTF_8)
            }
        }
    }
}

fun slimMergedJsPreserveLicenses(source: String): String {
    val lines = source.replace("\r\n", "\n").replace('\r', '\n').split('\n')
    val out = StringBuilder(source.length)
    var inBlock = false
    val blockBuf = StringBuilder()
    fun appendLine(line: String) {
        out.append(line).append('\n')
    }
    for (raw in lines) {
        val t = raw.trim()
        if (inBlock) {
            val endIdx = raw.indexOf("*/")
            if (endIdx >= 0) {
                if (blockBuf.isNotEmpty()) blockBuf.append('\n')
                blockBuf.append(raw.substring(0, endIdx + 2))
                val blockText = blockBuf.toString()
                if (blockText.contains("Copyright", ignoreCase = true) ||
                    blockText.contains("GPL", ignoreCase = true) ||
                    blockText.contains("License", ignoreCase = true)
                ) {
                    appendLine(blockText)
                }
                val trailing = raw.substring(endIdx + 2).trim()
                if (trailing.isNotEmpty()) appendLine(trailing)
                blockBuf.setLength(0)
                inBlock = false
            } else {
                if (blockBuf.isNotEmpty()) blockBuf.append('\n')
                blockBuf.append(raw)
            }
            continue
        }
        if (t.isEmpty() || t.startsWith("//")) continue
        if (t.startsWith("/*")) {
            val endIdx = t.indexOf("*/", 2)
            if (endIdx >= 0) {
                val blockText = t.substring(0, endIdx + 2)
                if (blockText.contains("Copyright", ignoreCase = true) ||
                    blockText.contains("GPL", ignoreCase = true) ||
                    blockText.contains("License", ignoreCase = true)
                ) {
                    appendLine(blockText)
                }
                val trailing = t.substring(endIdx + 2).trim()
                if (trailing.isNotEmpty()) appendLine(trailing)
            } else {
                inBlock = true
                blockBuf.setLength(0)
                blockBuf.append(raw)
            }
            continue
        }
        appendLine(t)
    }
    return out.toString()
}



dependencies {
    implementation(libs.kyant.backdrop)

    implementation(libs.androidx.profileinstaller)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.webkit)

    implementation(libs.androidx.lifecycle.runtime.ktx)

    implementation(libs.androidx.lifecycle.runtime.compose)

    implementation(libs.androidx.lifecycle.viewmodel.compose)

    implementation(libs.androidx.activity.compose)



    implementation(platform(libs.androidx.compose.bom))

    // N200: composition tracing belongs only to an explicitly requested diagnostic
    // benchmark APK. The measurement APK and release exclude this dependency.
    val songRenderTracing = providers.gradleProperty("song.renderTracing")
        .orElse(providers.environmentVariable("SONG_RENDER_TRACING"))
        .map(String::toBoolean).getOrElse(false)
    if (songRenderTracing) {
        add("benchmarkImplementation", "androidx.compose.runtime:runtime-tracing:1.12.1")
    }

    implementation(libs.androidx.ui)

    implementation(libs.androidx.ui.graphics)

    implementation(libs.androidx.material3)

    implementation(libs.androidx.material.icons.extended)

    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.navigationevent.compose)

    debugImplementation(libs.androidx.ui.tooling)



    implementation(libs.hilt.android)

    ksp(libs.hilt.compiler)

    implementation(libs.hilt.navigation.compose)



    implementation(libs.media3.exoplayer)

    implementation(libs.media3.session)
    implementation(libs.media3.datasource.okhttp)



    implementation(libs.room.runtime)

    implementation(libs.room.ktx)

    ksp(libs.room.compiler)



    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)




    implementation(libs.okhttp)

    implementation(libs.kotlinx.serialization.json)




    implementation(libs.androidx.datastore.preferences)

    implementation(libs.androidx.palette)

    implementation(libs.kotlinx.coroutines.android)

    implementation(libs.zxing.core)
    implementation(libs.superlyric.api)



    testImplementation(libs.junit)
    testRuntimeOnly("org.json:json:20240303")

    androidTestImplementation(libs.androidx.test.ext.junit)

    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation("io.coil-kt:coil-base:2.6.0") // Isolated real legacy cache writer oracle only.

}

