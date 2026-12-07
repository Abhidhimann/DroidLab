import java.net.URI
import java.security.MessageDigest

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "dev.droidlab.app"
    compileSdk = 37

    defaultConfig {
        applicationId = "dev.droidlab.app"
        // AccessibilityService.takeScreenshot needs API 30.
        minSdk = 30
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // AGPL-3.0 §13: the server offers its users the source of the version they talk to. A fork that changes
        // the code must point this at its own source.
        buildConfigField("String", "SOURCE_URL", "\"https://github.com/Abhidhimann/Pocket-Lab\"")
        buildConfigField("String", "LICENSE", "\"AGPL-3.0-only\"")
    }

    // Release signing comes from the environment (CI secrets or a local shell), never from a file in the repo.
    val keystorePath = System.getenv("DROIDLAB_KEYSTORE")
    if (keystorePath != null) {
        signingConfigs {
            create("release") {
                storeFile = file(keystorePath)
                storePassword = System.getenv("DROIDLAB_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("DROIDLAB_KEY_ALIAS")
                keyPassword = System.getenv("DROIDLAB_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            if (keystorePath != null) signingConfig = signingConfigs.getByName("release")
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
    packaging {
        resources {
            excludes += setOf("META-INF/INDEX.LIST", "META-INF/io.netty.versions.properties", "META-INF/*.kotlin_module")
        }
        jniLibs {
            // cloudflared must be extracted to nativeLibraryDir: it's the only app-owned place Android lets us exec from.
            useLegacyPackaging = true
            // It's an executable, not a JNI library: don't let the build try to strip it.
            keepDebugSymbols += "**/libcloudflared.so"
        }
    }
}

/**
 * Downloads the official cloudflared linux-arm64 release (Apache-2.0), checks its SHA-256 and
 * packages it as lib/arm64-v8a/libcloudflared.so. Cached in the Gradle user home, so a clean build
 * doesn't download 37 MB again. Bump both values together; the digest is on the GitHub release page.
 */
abstract class DownloadCloudflared : DefaultTask() {
    @get:Input abstract val version: Property<String>
    @get:Input abstract val sha256: Property<String>
    @get:Internal abstract val cacheDir: DirectoryProperty
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction
    fun download() {
        val cached = cacheDir.get().file("cloudflared-linux-arm64-${version.get()}").asFile
        if (!cached.isFile || sha256Of(cached) != sha256.get()) {
            cached.parentFile.mkdirs()
            val url = "https://github.com/cloudflare/cloudflared/releases/download/${version.get()}/cloudflared-linux-arm64"
            logger.lifecycle("Downloading $url")
            val part = File(cached.path + ".part")
            URI(url).toURL().openStream().use { input -> part.outputStream().use { input.copyTo(it) } }
            val actual = sha256Of(part)
            if (actual != sha256.get()) {
                part.delete()
                throw GradleException("cloudflared ${version.get()} checksum mismatch: expected ${sha256.get()}, got $actual")
            }
            part.renameTo(cached)
        }
        val target = outputDir.get().dir("arm64-v8a").file("libcloudflared.so").asFile
        target.parentFile.mkdirs()
        cached.copyTo(target, overwrite = true)
    }

    private fun sha256Of(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}

val downloadCloudflared = tasks.register<DownloadCloudflared>("downloadCloudflared") {
    version = "2026.10.4"
    sha256 = "2b7203b4fb0ba28a0c1e12f8855ce2c25f76d266a8d5edafac5540b6812acff6"
    cacheDir = layout.dir(provider { gradle.gradleUserHomeDir.resolve("caches/droidlab") })
    outputDir = layout.buildDirectory.dir("generated/cloudflared/jniLibs")
}

androidComponents {
    onVariants { variant ->
        variant.sources.jniLibs?.addGeneratedSourceDirectory(downloadCloudflared, DownloadCloudflared::outputDir)
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.ktor.server.core)
    implementation(libs.ktor.server.cio)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.snakeyaml.engine)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}
