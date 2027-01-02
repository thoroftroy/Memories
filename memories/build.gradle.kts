plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }

// Keep the newest installable APK in the repo root (BlissPlayer-style) so it
// can be attached to a release; older versioned APKs in the root are pruned.
tasks.register("collectRootApk") {
    dependsOn("assembleDebug")
    doLast {
        val outDir = layout.buildDirectory.dir("outputs/apk/debug").get().asFile
        @Suppress("unchecked_cast")
        val meta = groovy.json.JsonSlurper().parse(outDir.resolve("output-metadata.json")) as Map<*, *>
        @Suppress("unchecked_cast")
        val element = (meta["elements"] as List<*>).first() as Map<*, *>
        val version = element["versionName"] as String
        val built = outDir.resolve(element["outputFile"] as String)
        val name = "${rootDir.name.replace(' ', '-')}-v$version-debug.apk"
        val keep = rootDir.resolve(name)
        if (built.canonicalPath != keep.canonicalPath) built.copyTo(keep, overwrite = true)
        rootDir.listFiles { file: java.io.File -> file.isFile && file.name.startsWith("Wonderdesk-") && file.name.endsWith("-debug.apk") && file.name != name }?.forEach { it.delete() }
    }
}
afterEvaluate {
    tasks.named("assembleDebug") { finalizedBy("collectRootApk") }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    implementation("androidx.exifinterface:exifinterface:1.3.6")
    // The video editor, network streams (HLS and DASH) and playback that came from Cinema.
    implementation("androidx.media3:media3-transformer:1.4.1")
    implementation("androidx.media3:media3-effect:1.4.1")
    implementation("androidx.media3:media3-common:1.4.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.4.1")
    implementation("androidx.media3:media3-exoplayer-dash:1.4.1")
    // Reads text in photos so search can find it. The model ships inside the app: it works offline and needs no Google services.
    implementation("com.google.mlkit:text-recognition:16.0.1")
    // Reads QR codes in photos, also inside the app and offline.
    implementation("com.google.mlkit:barcode-scanning:17.3.0")
}

// The text reader in photos brings a native library per processor type. Old 32-bit Intel phones can't run Android 10, so
// that copy is left out, and the libraries are stored compressed to keep the download small.
android {
    defaultConfig { ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") } }
    packaging { jniLibs { useLegacyPackaging = true } }
}
