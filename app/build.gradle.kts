import java.io.File
import java.net.URI
import java.security.MessageDigest

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
val asrAssets = layout.buildDirectory.dir("generated/noxAsrAssets")
val asrZip = asrAssets.map { it.file("vosk-ru-0.22.zip") }

val prepareRussianAsr by tasks.registering {
    outputs.file(asrZip)
    doLast {
        val out = asrZip.get().asFile
        out.parentFile.mkdirs()
        val temp = File(out.parentFile, "vosk-ru-0.22.part")
        val expected = "961d5ff98a17f4aa6de69864d0aa71fa5bac682301d2b5d17a3f24c5c99a46d4"
        try {
            val connection = URI("https://alphacephei.com/vosk/models/vosk-model-small-ru-0.22.zip").toURL().openConnection()
            connection.connectTimeout = 20000
            connection.readTimeout = 60000
            connection.getInputStream().use { input -> temp.outputStream().use { input.copyTo(it) } }
            val digest = MessageDigest.getInstance("SHA-256")
            temp.inputStream().use { input ->
                val bytes = ByteArray(65536)
                while (true) {
                    val count = input.read(bytes)
                    if (count < 0) break
                    digest.update(bytes, 0, count)
                }
            }
            val actual = digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
            check(actual == expected) { "Vosk Russian model checksum mismatch" }
            check(temp.renameTo(out)) { "Could not prepare bundled speech model" }
        } finally { temp.delete() }
    }
}

android {
    sourceSets.getByName("main").assets.srcDir(asrAssets)
    namespace = "dev.nox.local"
    compileSdk = 36
    defaultConfig {
        applicationId = "dev.nox.local"
        minSdk = 31
        targetSdk = 36
        versionCode = 52
        versionName = "0.4.47"
        manifestPlaceholders["noxAppLabel"] = "N.O.X."
        manifestPlaceholders["noxNavigationLabel"] = "Нокс — навигация"
        ndk { abiFilters += "arm64-v8a" }
    }
    buildTypes {
        create("dev") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".dev"
            versionNameSuffix = "-parallel"
            manifestPlaceholders["noxAppLabel"] = "N.O.X. Dev"
            manifestPlaceholders["noxNavigationLabel"] = "Нокс Dev — навигация"
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
tasks.named("preBuild") { dependsOn(prepareRussianAsr) }
kotlin { jvmToolchain(17) }
dependencies {
    implementation(project(":program"))
    implementation("androidx.activity:activity:1.11.0")
    implementation("net.java.dev.jna:jna:5.18.1@aar")
    implementation("com.alphacephei:vosk-android:0.3.75@aar")
    implementation("com.google.ai.edge.litertlm:litertlm-android:0.18.0")
    implementation("com.google.mlkit:genai-prompt:1.0.0-beta4")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
 
// Keep CI workflow unchanged; exercise the standalone synthetic fixture alongside the prototype.
// Preserve the synthetic QA APK as an explicit attachment in the existing CI reports artifact.
val proceduralQaSource = project(":proceduralapp").layout.buildDirectory.file("outputs/apk/debug/proceduralapp-debug.apk")
val proceduralQaAttachment = layout.buildDirectory.file("reports/proceduralapp/proceduralapp-debug.apk")
val stageProceduralQaApk by tasks.registering {
    dependsOn(":proceduralapp:assembleDebug")
    inputs.file(proceduralQaSource)
    outputs.file(proceduralQaAttachment)
    doLast {
        val target = proceduralQaAttachment.get().asFile
        target.parentFile.mkdirs()
        proceduralQaSource.get().asFile.copyTo(target, overwrite = true)
    }
}
tasks.matching { it.name == "assembleDebug" }.configureEach { dependsOn(stageProceduralQaApk) }
tasks.matching { it.name == "testDebugUnitTest" }.configureEach { dependsOn(":proceduralapp:testDebugUnitTest", ":program:test") }
// Supply the source root explicitly; tests must not depend on the runner's working directory.
tasks.withType<Test>().configureEach {
    systemProperty("nox.mainSourceDir", layout.projectDirectory.dir("src/main").asFile.absolutePath)
}
