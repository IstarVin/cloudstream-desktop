plugins {
    kotlin("jvm")
}

// A plugin for `:android-host`'s tests on a device, packed there as a `.cs3`. The shim only lends it the shapes of Context and
// Plugin to compile against.
dependencies {
    compileOnly(project(":compat:android-shim"))
    compileOnly(libs.cloudstream.library)
    compileOnly(libs.nicehttp)
}
