plugins {
    kotlin("jvm")
    kotlin("plugin.serialization")
    `java-test-fixtures`
    id("ru.vyarus.animalsniffer")
}

// What every host of the plugins needs: catalog, links, the stream proxy, plugin repos, settings and history. Each host
// (`:server` on the desktop) adds the Cloudstream library in its own variant, how plugins are opened, and a database
// driver. Nothing here may use `compat/*` or anything else only one host has.
dependencies {
    api(project(":shared"))
    api(libs.coroutines.core)
    api(libs.okhttp)
    api(libs.ktor.server.core)
    api(libs.ktor.server.status.pages)
    implementation(libs.ktor.server.content.negotiation)
    implementation(libs.ktor.server.partial.content)
    implementation(libs.ktor.serialization.json)
    api(libs.slf4j.api)
    compileOnly(libs.cloudstream.library)
    compileOnly(libs.nicehttp)

    signature(variantOf(libs.android.api.min) { artifactType("signature") })

    // The fixtures don't use the library, but the opt-ins below name its annotations.
    testFixturesCompileOnly(libs.cloudstream.library)

    testImplementation(kotlin("test"))
    testImplementation(libs.cloudstream.library)
    testImplementation(libs.nicehttp)
    testImplementation(libs.jackson.kotlin)
    testImplementation(libs.ktor.server.test.host)
    testImplementation(libs.ktor.server.cio)
    testRuntimeOnly(libs.sqlite.jdbc)
}

kotlin {
    compilerOptions {
        optIn.add("com.lagradost.cloudstream3.Prerelease")
        optIn.add("com.lagradost.cloudstream3.InternalAPI")
    }
}

// The Android app runs this on Android 8 too, where a newer Java call would only fail once it's reached.
animalsniffer {
    sourceSets = listOf(project.sourceSets.main.get())
    // How Kotlin compiles strings and lambdas; the Android build turns both into plain code.
    ignore("java.lang.invoke.StringConcatFactory", "java.lang.invoke.LambdaMetafactory", "java.lang.invoke.MethodHandles", "java.lang.invoke.MethodHandles\$Lookup")
}

// The key for TMDB that the library of files uses until somebody enters their own: -PtmdbApiKey or TMDB_API_KEY. A build without one
// uses Tmdb.SITE_KEY.
val tmdbKey = tasks.register("tmdbKey") {
    val key = providers.gradleProperty("tmdbApiKey").orElse(providers.environmentVariable("TMDB_API_KEY")).orElse("")
    val out = layout.buildDirectory.dir("generated/tmdb")
    inputs.property("key", key)
    outputs.dir(out)
    doLast {
        out.get().file("desktop/local/tmdb.key").asFile.apply { parentFile.mkdirs() }.writeText(key.get().trim())
    }
}
sourceSets.main { resources.srcDir(tmdbKey) }

tasks.test {
    useJUnitPlatform()
}
