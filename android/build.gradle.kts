import java.util.Properties

plugins {
    id("com.android.application")
    kotlin("plugin.compose")
    kotlin("plugin.serialization")
}

// Release signing: keystore.properties (storeFile, storePassword, keyAlias, keyPassword)
// in the android/ or root dir, with env vars (ANDROID_KEYSTORE_FILE, ANDROID_KEYSTORE_PASSWORD,
// ANDROID_KEY_ALIAS, ANDROID_KEY_PASSWORD) taking precedence.
val keystoreProps = Properties().apply {
    listOf(file("keystore.properties"), rootProject.file("keystore.properties"))
        .firstOrNull { it.isFile }
        ?.inputStream()?.use { load(it) }
}

fun signingValue(env: String, prop: String): String? =
    System.getenv(env)?.takeIf { it.isNotBlank() } ?: keystoreProps.getProperty(prop)

val releaseStoreFile = signingValue("ANDROID_KEYSTORE_FILE", "storeFile")
val jvmVersion = libs.versions.jvm.get().toInt()

android {
    namespace = "com.istarvin.cloudstream"
    compileSdk = 37
    ndkVersion = "30.0.16248370"

    defaultConfig {
        applicationId = "com.istarvin.cloudstream"
        minSdk = 26
        targetSdk = 37
        versionCode = providers.gradleProperty("androidVersionCode").orElse("1").get().toInt()
        versionName = providers.gradleProperty("androidVersionName").orElse("0.1").get()
        testInstrumentationRunner = "com.istarvin.cloudstream.TvTestRunner"
    }

    signingConfigs {
        if (releaseStoreFile != null) {
            create("release") {
                storeFile = file(releaseStoreFile)
                storePassword = signingValue("ANDROID_KEYSTORE_PASSWORD", "storePassword")
                keyAlias = signingValue("ANDROID_KEY_ALIAS", "keyAlias")
                keyPassword = signingValue("ANDROID_KEY_PASSWORD", "keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            // Its own app, named in src/debug/res, so it installs beside a release (signed with another key).
            applicationIdSuffix = ".debug"
        }
        release {
            // AGP 9.3+ DSL: R8 code + resource optimization with the default Android keep rules.
            // App-specific keep rules go in src/main/keepRules/*.keep.
            optimization {
                enable = false
            }
            // Falls back to the debug key when no release keystore is configured.
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.toVersion(jvmVersion)
        targetCompatibility = JavaVersion.toVersion(jvmVersion)
        // For the plugin runtime, see `:android-host`.
        isCoreLibraryDesugaringEnabled = true
    }

    packaging { resources.excludes += setOf("META-INF/INDEX.LIST", "META-INF/DEPENDENCIES", "META-INF/versions/9/OSGI-INF/MANIFEST.MF") }

    buildFeatures {
        compose = true
    }

    // Logging does nothing in unit tests, instead of throwing.
    testOptions { unitTests.isReturnDefaultValues = true }
}

apply(from = rootProject.file("gradle/notices.gradle.kts"))

/** Puts the Android release notes in the app, for the changelog under Settings > App updates, and the licenses it is under. */
abstract class BundleTexts : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val notes: ConfigurableFileCollection

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val licenses: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val output: DirectoryProperty

    @get:Inject
    abstract val files: FileSystemOperations

    @TaskAction
    fun bundle() {
        files.sync {
            into(output)
            from(notes) { into("release-notes") }
            from(licenses) { into("licenses") }
        }
    }
}

val bundleTexts = tasks.register<BundleTexts>("bundleTexts") {
    licenses.from(tasks.named("licenseTexts"))
    notes.from(rootProject.fileTree("release-notes") { include("android-v*.md") })
}

androidComponents {
    onVariants { it.sources.assets?.addGeneratedSourceDirectory(bundleTexts, BundleTexts::output) }
}

kotlin {
    jvmToolchain(jvmVersion)
    compilerOptions {
        optIn.add("androidx.compose.material3.ExperimentalMaterial3Api")
    }
}

dependencies {
    testImplementation(libs.junit)
    testImplementation(libs.okhttp.mockwebserver)
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.okhttp.mockwebserver)
    debugImplementation(libs.compose.ui.test.manifest)
    implementation(project(":shared"))
    implementation(project(":android-host"))
    coreLibraryDesugaring(libs.desugar.jdk.libs.nio)

    implementation(libs.androidx.core)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.datastore)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    debugImplementation(libs.compose.ui.tooling)

    implementation(libs.media3.exoplayer)
    implementation(libs.media3.hls)
    implementation(libs.media3.dash)
    implementation(libs.media3.okhttp)
    implementation(libs.media3.ui)
    implementation(libs.media3.session)
    implementation(libs.ass.media)
    implementation(libs.ass.kt)

    implementation(libs.okhttp)
    implementation(libs.okhttp.sse)
    implementation(libs.coil.compose)
    implementation(libs.coil.okhttp)
    implementation(libs.coroutines.core)

    implementation(libs.zxing.core)
    implementation(libs.camerax.camera2)
    implementation(libs.camerax.lifecycle)
    implementation(libs.camerax.view)
}
