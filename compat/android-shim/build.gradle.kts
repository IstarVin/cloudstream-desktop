// The Android and Cloudstream-app classes that tier B plugins call at runtime: a working Context,
// JSON-backed SharedPreferences, Log, Base64, Uri, Handler/Looper, Dispatchers.Main, plugins.Plugin,
// CloudStreamApp/AcraApplication, CommonActivity and DataStore.
// The app's own classes (accounts, AniList's shapes, plugin manager) answer that there is nothing.
// Everything else Android (views, dialogs, fragments) only has to exist for the bytecode verifier; the server
// puts the SDK's android.jar stubs behind these classes for that.
plugins {
    kotlin("jvm")
}

dependencies {
    implementation(project(":shared"))
    compileOnly(libs.cloudstream.library)
    compileOnly(libs.jackson.kotlin)
    compileOnly(libs.jackson.databind)
    compileOnly(libs.coroutines.core)
}
