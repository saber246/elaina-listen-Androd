import java.io.IOException
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.HexFormat
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

val matchaAbi = providers.gradleProperty("elainaAbi").orElse("arm64-v8a").get()
require(matchaAbi in setOf("arm64-v8a", "x86_64")) { "Use -PelainaAbi=arm64-v8a or x86_64" }

val releaseSigningFile = file(
    providers.environmentVariable("ELAINA_RELEASE_SIGNING_FILE")
        .orElse(providers.systemProperty("user.home").map { "$it/.elaina-listen/release-signing.properties" }).get(),
)
val releaseSigning = Properties().apply {
    if (releaseSigningFile.isFile) releaseSigningFile.inputStream().use(::load)
}

android {
    namespace = "com.elainalisten"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.elainalisten"
        minSdk = 26
        targetSdk = 37
        versionCode = 36
        versionName = "1.3.12"
        ndk.abiFilters += matchaAbi
        testInstrumentationRunner = "com.elainalisten.ElainaTestRunner"
    }

    if (releaseSigning.isNotEmpty()) {
        signingConfigs.create("elainaRelease") {
            storeFile = releaseSigningFile.parentFile.resolve(releaseSigning.getProperty("storeFile"))
            storePassword = releaseSigning.getProperty("storePassword")
            keyAlias = releaseSigning.getProperty("keyAlias")
            keyPassword = releaseSigning.getProperty("keyPassword")
            storeType = "PKCS12"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("elainaRelease")
        }
    }

    sourceSets.getByName("androidTest").assets.srcDir("schemas")

    buildFeatures {
        compose = true
    }

    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging.jniLibs.useLegacyPackaging = true
}

ksp { arg("room.schemaLocation", "${projectDir}/schemas") }

abstract class PrepareMatcha : DefaultTask() {
    @get:Input
    abstract val pinnedFiles: MapProperty<String, String>

    @get:Internal
    abstract val downloadCache: DirectoryProperty

    @get:OutputFile
    abstract val runtime: RegularFileProperty

    @TaskAction
    fun prepare() {
        val cache = downloadCache.get().asFile.apply { mkdirs() }
        pinnedFiles.get().forEach { (name, descriptor) ->
            val (url, sha256) = descriptor.split('|', limit = 2)
            val cached = cache.resolve(name)
            if (!cached.isFile || hash(cached) != sha256) {
                val temporary = File.createTempFile("matcha-", ".part", cache)
                try {
                    try {
                        URI.create(url).toURL().openConnection().apply {
                            connectTimeout = 20_000
                            readTimeout = 120_000
                        }.getInputStream().use { input ->
                            temporary.outputStream().use { output -> input.copyTo(output) }
                        }
                    } catch (error: IOException) {
                        throw GradleException("Cannot download $name. Put the verified file in $cache.", error)
                    }
                    check(hash(temporary) == sha256) { "SHA-256 mismatch for $name" }
                    Files.move(temporary.toPath(), cached.toPath(), StandardCopyOption.REPLACE_EXISTING)
                } finally {
                    temporary.delete()
                }
            }
            val target = runtime.get().asFile
            target.parentFile.mkdirs()
            Files.copy(cached.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun hash(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(128 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return HexFormat.of().formatHex(digest.digest())
    }
}

val prepareMatcha by tasks.registering(PrepareMatcha::class) {
    val release = "https://github.com/k2-fsa/sherpa-onnx/releases/download/v1.12.21"
    pinnedFiles.set(mapOf(
        "sherpa-onnx-1.12.21.aar" to "$release/sherpa-onnx-1.12.21.aar|aaf81ccfe4d019e493e0bcf4b579f01115af092aa61800b79a6d09a9fcd10dff",
    ))
    downloadCache.set(rootProject.layout.projectDirectory.dir(".gradle/matcha"))
    runtime.set(layout.buildDirectory.file("generated/matcha/runtime/sherpa-onnx-1.12.21.aar"))
}

dependencies {
    implementation(files(prepareMatcha.flatMap { it.runtime }).builtBy(prepareMatcha))
    coreLibraryDesugaring(libs.android.desugar.nio)
    implementation(libs.jsoup)
    implementation(libs.coil.compose)
    implementation(libs.guava)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.session)
    implementation(libs.androidx.room.runtime)
    ksp(libs.androidx.room.compiler)
    implementation(libs.kotlinx.coroutines.android)

    testImplementation("junit:junit:4.13.2")
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.runner)
    // Older Espresso versions use an input API removed in Android 17.
    androidTestImplementation(libs.androidx.test.espresso.core)
}
