import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

plugins {
    id("com.android.library")
}

val jvmVersion = libs.versions.jvm.get().toInt()

// The server the app runs for itself: `:core` on Android, with the Android build of the Cloudstream library. Never add
// `compat/*` as a dependency, its classes stand in for Android's own.
android {
    namespace = "desktop.device"
    compileSdk = 37

    defaultConfig {
        minSdk = 26
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        multiDexEnabled = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.toVersion(jvmVersion)
        targetCompatibility = JavaVersion.toVersion(jvmVersion)
        isCoreLibraryDesugaringEnabled = true
    }
    // The app classes plugins call, the same source as on the desktop but compiled against the real android.content.
    sourceSets.named("main") { kotlin.directories += rootProject.file("compat/android-shim/src/main/kotlin/com/lagradost").path }
    packaging { resources.excludes += setOf("META-INF/INDEX.LIST", "META-INF/DEPENDENCIES", "META-INF/versions/9/OSGI-INF/MANIFEST.MF") }
}

kotlin {
    jvmToolchain(jvmVersion)
    compilerOptions { optIn.addAll("com.lagradost.cloudstream3.Prerelease", "com.lagradost.cloudstream3.InternalAPI") }
}

/** Turns the test plugin into the `.cs3` a repo would publish: its code as dex, with its manifest beside it. */
abstract class PackTestPlugin @Inject constructor(private val exec: ExecOperations, private val files: FileSystemOperations) : DefaultTask() {
    @get:Classpath abstract val plugin: ConfigurableFileCollection
    @get:Classpath abstract val d8: ConfigurableFileCollection
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) abstract val androidJar: RegularFileProperty
    @get:OutputDirectory abstract val output: DirectoryProperty

    @TaskAction
    fun pack() {
        files.delete { delete(output) }
        val dex = temporaryDir.resolve("dex").apply { deleteRecursively(); mkdirs() }
        exec.javaexec {
            classpath = d8
            mainClass.set("com.android.tools.r8.D8")
            // As the Cloudstream build does; the desktop server can convert it, too.
            args("--release", "--min-api", "21", "--lib", androidJar.get().asFile.path, "--output", dex.path)
            args(plugin.files.map { it.path })
        }
        ZipOutputStream(output.file("TestPlugin.cs3").get().asFile.also { it.parentFile.mkdirs() }.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("classes.dex"))
            zip.write(dex.resolve("classes.dex").readBytes())
            zip.putNextEntry(ZipEntry("manifest.json"))
            zip.write(ZipFile(plugin.singleFile).use { jar -> jar.getInputStream(jar.getEntry("manifest.json")).readBytes() })
        }
    }
}

val testPlugin by configurations.creating { isTransitive = false }
val d8 by configurations.creating

val packTestPlugin = tasks.register<PackTestPlugin>("packTestPlugin") {
    plugin.from(testPlugin)
    d8.from(configurations.named("d8"))
    androidJar.fileProvider(androidComponents.sdkComponents.bootClasspath.map { jars -> jars.first { it.asFile.name == "android.jar" }.asFile })
}

androidComponents {
    onVariants { variant ->
        (variant as? com.android.build.api.variant.HasAndroidTest)?.androidTest?.sources?.assets?.addGeneratedSourceDirectory(packTestPlugin, PackTestPlugin::output)
    }
}

dependencies {
    testPlugin(project(":android-host:test-plugin"))
    d8(libs.r8)

    // Newer Java calls in NewPipeExtractor (Android 13's URLDecoder, URLEncoder and Collectors).
    coreLibraryDesugaring(libs.desugar.jdk.libs.nio)

    api(project(":core"))
    implementation(libs.cloudstream.library.android)
    // As on the server: plugins don't bundle what they were built against.
    implementation(libs.nicehttp)
    implementation(libs.jsoup)
    implementation(libs.jackson.kotlin)
    implementation(libs.jackson.databind)
    implementation(libs.rhino)
    implementation(libs.fuzzywuzzy)
    implementation(libs.gson)
    implementation(libs.bcpkix)
    implementation(libs.coroutines.android)
    implementation(libs.ktor.server.cio)
    implementation(libs.androidx.sqlite.bundled)
    // Downloads: reading a stream's playlist and putting its segments into one file.
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.hls)
    implementation(libs.media3.inspector)
    implementation(libs.media3.muxer)

    testImplementation(kotlin("test"))
    testImplementation(libs.junit)
    testImplementation(libs.okhttp.mockwebserver)

    androidTestImplementation(kotlin("test"))
    androidTestImplementation(libs.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.okhttp.mockwebserver)
}
