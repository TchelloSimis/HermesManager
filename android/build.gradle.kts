import java.security.MessageDigest
import javax.xml.parsers.DocumentBuilderFactory

plugins {
    id("com.android.application") version "8.7.3"
    id("org.jetbrains.kotlin.android") version "2.0.21"
}

val rootManifest = DocumentBuilderFactory.newInstance().newDocumentBuilder()
    .parse(file("AndroidManifest.xml")).documentElement
val depsRoot = file(providers.environmentVariable("PACE_DEPS").getOrElse(
    "${System.getProperty("user.home")}/.cache/pace-android/1.32.0"))
val mini = providers.gradleProperty("mini").orNull?.let { file(it) }
val notices = layout.buildDirectory.dir("generated/managerAssets")
fun verified(input: File, expected: String) {
    val digest = MessageDigest.getInstance("SHA-256")
    input.inputStream().buffered().use { src ->
        val buf = ByteArray(65536)
        while (true) {
            val length = src.read(buf)
            if (length < 0) break
            digest.update(buf, 0, length)
        }
    }
    require(digest.digest().joinToString("") { "%02x".format(it) } == expected) { "SHA-256: ${input.name}" }
}
val assetsTask = tasks.register<Sync>("prepareManagerAssets") {
    from(depsRoot) { include("LICENSE", "ThirdPartyNotices.txt") }
    from("../THIRD_PARTY.md", "../NOTICE")
    if (mini != null) from(mini) { rename { "mini.onnx" } }
    into(notices)
    inputs.file(depsRoot.resolve("ort.aar"))
    inputs.property("variant", if (mini == null) "history" else "mini")
    doFirst {
        verified(depsRoot.resolve("ort.aar"), "8e8dbb412ed4939675a157702f0c1e3621b436a645af7f7244536ac20bfad628")
        verified(depsRoot.resolve("LICENSE"), "2f07c72751aed99790b8a4869cf2311df85a860b22ded05fa22803587a48922c")
        verified(depsRoot.resolve("ThirdPartyNotices.txt"), "d8696258afcf9df7827a5e01d6b6d55ee9b461b4e82020f5f48242deb9cc2270")
        mini?.let { verified(it, "271f12a8b614293404b7a936ab56a9658c352966a0c13eac15f936cf68930cd7") }
    }
}

android {
    namespace = "br.com.tchello.pace"
    compileSdk = 36
    defaultConfig {
        applicationId = "br.com.tchello.pace"
        minSdk = 30
        targetSdk = 36
        versionCode = rootManifest.getAttribute("android:versionCode").toInt()
        versionName = rootManifest.getAttribute("android:versionName")
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
    }
    buildTypes {
        debug { applicationIdSuffix = ".bench" }
        release { isMinifyEnabled = false }
    }
    sourceSets {
        getByName("main") {
            manifest.srcFile("AndroidManifest.xml")
            java.setSrcDirs(listOf("kotlin"))
            res.setSrcDirs(listOf("res"))
            assets.srcDir(notices)
        }
        getByName("debug") { manifest.srcFile("bench.xml") }
        getByName("test") { java.setSrcDirs(listOf("../tests/forecast", "../tests/activity", "../tests/android")) }
    }
    testOptions { unitTests.isIncludeAndroidResources = true }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    androidResources { noCompress += "onnx" }
    packaging { jniLibs { useLegacyPackaging = true; keepDebugSymbols += "**/*.so" } }
}

tasks.named("preBuild").configure { dependsOn(assetsTask) }
tasks.withType<Test>().configureEach {
    maxHeapSize = "1050m"
    jvmArgs("-XX:ActiveProcessorCount=2")
    val frames = layout.buildDirectory.dir("frames").get().asFile
    systemProperty("pace.motion.dir", frames.absolutePath)
    systemProperty("pace.queries", layout.buildDirectory.file("queries.txt").get().asFile.absolutePath)
    outputs.dir(frames)
    outputs.file(layout.buildDirectory.file("queries.txt"))
    // Capture a new set of synthetic UI frames for every verification run.
    outputs.upToDateWhen { false }
    outputs.doNotCacheIf("Native UI and SQLite verification") { true }
    doFirst { frames.deleteRecursively(); frames.mkdirs() }
    environment("TZ", "UTC")
    System.getenv("MANAGER_ROBO_SDK")?.let {
        systemProperty("robolectric.offline", "true")
        systemProperty("robolectric.dependency.dir", it)
    }
    testLogging { events("passed", "skipped", "failed"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}
// The JDK 7/8 extensions are included in kotlin-stdlib since Kotlin 1.8.
configurations.configureEach {
    exclude(group = "org.jetbrains.kotlin", module = "kotlin-stdlib-jdk7")
    exclude(group = "org.jetbrains.kotlin", module = "kotlin-stdlib-jdk8")
}
dependencies {
    implementation(files(depsRoot.resolve("ort.aar")))
    implementation("com.google.android.material:material:1.14.0")
    implementation("androidx.activity:activity-ktx:1.10.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3")
    implementation("androidx.recyclerview:recyclerview:1.2.1")
    implementation("androidx.viewpager2:viewpager2:1.0.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
}
