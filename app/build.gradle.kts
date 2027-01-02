import java.security.MessageDigest
import java.util.zip.ZipFile
import org.gradle.api.tasks.testing.Test

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}
val appVersion = (findProperty("appVersion") as String?) ?: "1.0"
require(Regex("""\d+\.\d""").matches(appVersion)) { "Version must be one decimal place" }
val appVersionCode = (findProperty("appVersionCode") as String?)?.toIntOrNull()
    ?: appVersion.split('.').let { it[0].toInt() * 10 + it[1].toInt() }
val appVersionSuffix = (findProperty("appVersionSuffix") as String?) ?: ""

val generatedShizukuPolicy = layout.buildDirectory.dir("generated/shizuku-policy-jni")
val generatedSupervisorAssets = layout.buildDirectory.dir("generated/shizuku-supervisor-assets")

android {
    namespace = "dev.n2k02.localadb"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }
    defaultConfig {
        applicationId = "dev.n2k02.localadb"
        minSdk = 26
        targetSdk = 37
        versionCode = appVersionCode
        versionName = appVersion + appVersionSuffix
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    buildTypes {
        getByName("debug") { versionNameSuffix = "-debug" }
        getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    // The library ships stripped, verified JNI bytes; do not re-strip them.
    packaging.jniLibs.keepDebugSymbols += "**/libadb_frame_scan.so"
    packaging.jniLibs.keepDebugSymbols += "**/liblocaladb_shizuku_lifecycle.so"
    // Lightweight NetworkCore transitive native library ships exactly as verified.
    packaging.jniLibs.keepDebugSymbols += "**/libn2k02_network_jni.so"
    sourceSets.getByName("main").jniLibs.srcDir(generatedShizukuPolicy.get().asFile)
    sourceSets.getByName("main").assets.srcDir(generatedSupervisorAssets.get().asFile)

    buildFeatures { compose = true; buildConfig = true; aidl = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions { unitTests.isReturnDefaultValues = true }
}
dependencies {
    implementation("dev.n2k02:theme:0.1.21")
    implementation("dev.n2k02:updater:0.1.0-exp-3de2e7f2c331")
    implementation("dev.n2k02:adb-core:0.1.0-exp-c99288d07829")
    implementation("androidx.compose.material3:material3:1.6.0-alpha03")
    implementation("androidx.compose.material:material-icons-extended:1.7.8")
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("com.github.MuntashirAkon:libadb-android:3.1.1")
    implementation("org.bouncycastle:bcprov-jdk15to18:1.87")
    implementation("org.bouncycastle:bcpkix-jdk15to18:1.87")
    implementation("org.conscrypt:conscrypt-android:2.10.0")
    implementation("androidx.work:work-runtime-ktx:2.12.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
}
// LocalADB uses its separate ADB transport; NetworkCore is updater-only.
configurations.configureEach {
    resolutionStrategy.dependencySubstitution {
        substitute(module("dev.n2k02:networkcore:0.1.0-exp-504f687a4a62"))
            .using(module("dev.n2k02:networkcore-updater:0.1.0-exp-504f687a4a62"))
    }
}
val verifyComposeMaterial3RuntimeAbi = tasks.register("verifyComposeMaterial3RuntimeAbi") {
    group = "verification"
    description = "Fail the build if Material 3's compile and runtime versions diverge"
    doLast {
        val expected = "1.6.0-alpha03"
        val sharedPins = mapOf("theme" to "0.1.21", "updater" to "0.1.0-exp-3de2e7f2c331", "adb-core" to "0.1.0-exp-c99288d07829")
        listOf("debugCompileClasspath", "debugRuntimeClasspath", "releaseCompileClasspath", "releaseRuntimeClasspath").forEach { configurationName ->
            val resolution = configurations.getByName(configurationName).incoming.resolutionResult
            val resolvedModules = resolution.allComponents.mapNotNull { it.moduleVersion }
            val selectedVersions = resolvedModules
                .filter { it.group == "androidx.compose.material3" && it.name == "material3" }
                .map { it.version }
                .distinct()
            check(selectedVersions == listOf(expected)) {
                "$configurationName resolved Material 3 $selectedVersions instead of $expected; " +
                    "this can crash ModalBottomSheet with NoSuchMethodError."
            }
            sharedPins.forEach { (name, pin) ->
                val versions = resolvedModules.filter { it.group == "dev.n2k02" && it.name == name }
                    .map { it.version }.distinct()
                check(versions == listOf(pin)) {
                    "$configurationName resolved dev.n2k02:$name $versions instead of $pin"
                }
            }
            // Updater's lightweight NetworkCore is a runtime-only implementation,
            // not a LocalADB API. Verify the exact selected runtime component
            // and actual published updater dependency edge; don't introduce
            // a redundant app-level dependency to satisfy a compile check.
            val networkCoreVersion = "0.1.0-exp-504f687a4a62"
            check(resolvedModules.none { it.group == "dev.n2k02" && it.name == "networkcore" }) { "$configurationName contains incompatible full NetworkCore" }
            val core = resolvedModules.filter { it.group == "dev.n2k02" && it.name == "networkcore-updater" }
            check(core.all { it.version == networkCoreVersion }) {
                "$configurationName resolved unexpected NetworkCore $core"
            }
            if (configurationName.endsWith("RuntimeClasspath")) {
                check(core.size == 1) { "$configurationName missing updater's transitive NetworkCore" }
                check(resolution.allDependencies.filterIsInstance<org.gradle.api.artifacts.result.ResolvedDependencyResult>().any { edge ->
                    val parent = edge.from.moduleVersion
                    val selected = edge.selected.moduleVersion
                    val requested = edge.requested as? org.gradle.api.artifacts.component.ModuleComponentSelector
                    parent?.group == "dev.n2k02" && parent.name == "updater" &&
                        parent.version == "0.1.0-exp-3de2e7f2c331" &&
                        requested?.group == "dev.n2k02" && requested.module == "networkcore" &&
                        requested.version == networkCoreVersion &&
                        selected?.group == "dev.n2k02" && selected.name == "networkcore-updater" &&
                        selected.version == networkCoreVersion
                }) { "$configurationName missing exact updater -> NetworkCore runtime dependency" }
                logger.lifecycle("$configurationName verified updater runtime edge to NetworkCore $networkCoreVersion")
            }
        }
        println("Compose Material 3 compile/runtime ABI verified at $expected; shared pins $sharedPins")
    }
}

val verifySharedUpdaterVersion = tasks.register("verifySharedUpdaterVersion") {
    group = "verification"
    doLast {
        val versions = configurations.filter { it.name == "implementation" }
            .flatMap { it.dependencies }
            .filter { it.group == "dev.n2k02" && it.name == "updater" }
            .mapNotNull { it.version }
        check(versions.isNotEmpty() && versions.all {
            if (it == "0.1.0-exp-3de2e7f2c331") {
                // Explicit owner-approved immutable experimental package, with
                // exact external artifact verification before all app builds.
                System.getenv("GITHUB_REF_NAME") != "main"
            } else {
                val v = it.split('.').map(String::toIntOrNull)
                v.size == 3 && v.all { n -> n != null } &&
                    (v[0]!! > 0 || v[1]!! > 1 || (v[1] == 1 && v[2]!! >= 19))
            }
        }) { "Use pinned updater >= 0.1.19 or exact approved experimental package outside main" }
    }
}
tasks.matching { it.name == "preBuild" || it.name == "check" }.configureEach {
    dependsOn(verifySharedUpdaterVersion)
    dependsOn(verifyComposeMaterial3RuntimeAbi)
}


// Bundle the upstream Apache-2.0 server inside LocalAdb; no companion install.
val prepareEmbeddedShizuku = tasks.register<Exec>("prepareEmbeddedShizuku") {
    group = "build setup"
    description = "Download checksum-pinned Shizuku-Next server payload"
    workingDir = rootProject.projectDir
    commandLine("bash", "scripts/fetch-embedded-shizuku.sh")
    outputs.file(layout.projectDirectory.file("src/main/assets/embedded-shizuku-server.apk"))
}
tasks.matching { it.name == "preBuild" }.configureEach {
    dependsOn(prepareEmbeddedShizuku)
}


// Exact immutable experimental AAR: reject a substituted package before app builds.
// The library publication checked the same tested artifact and real minified JNI.
val verifyAdbCoreArtifact = tasks.register("verifyAdbCoreArtifact") {
    group = "verification"
    val library = configurations.detachedConfiguration(
        dependencies.create("dev.n2k02:adb-core:0.1.0-exp-c99288d07829@aar"))
    library.isTransitive = false
    inputs.files(library)
    doLast {
        val digest = MessageDigest.getInstance("SHA-256").digest(library.singleFile.readBytes())
            .joinToString("") { "%02x".format(it) }
        check(digest == "53b55fa53c24112894153e83449d17e35fbdc2fb29f5e1175ff91a7ddd858168") { "Shared adb-core package checksum mismatch: $digest" }
        println("Verified pinned adb-core AAR sha256=$digest")
    }
}
tasks.matching { it.name == "preBuild" || it.name == "check" }.configureEach {
    dependsOn(verifyAdbCoreArtifact)
}


// The Rust lifecycle library adds no Android permissions or dependencies. Build
// the exact pinned four-ABI library before packaging; no release may omit it.
val buildShizukuLifecycle = tasks.register<Exec>("buildShizukuLifecycle") {
    group = "build setup"
    workingDir = rootProject.projectDir
    commandLine("bash", "scripts/build-shizuku-policy.sh", generatedShizukuPolicy.get().asFile.absolutePath)
    inputs.dir(rootProject.file("native/shizuku-lifecycle/src"))
    inputs.files(rootProject.file("native/shizuku-lifecycle/Cargo.toml"),
        rootProject.file("native/shizuku-lifecycle/Cargo.lock"),
        rootProject.file("scripts/build-shizuku-policy.sh"))
    outputs.dir(generatedShizukuPolicy)
}
tasks.matching { it.name == "preBuild" || it.name.endsWith("JniLibFolders") }.configureEach {
    dependsOn(buildShizukuLifecycle)
}
// Signed original Rust supervisor executables and exact per-ABI digests.
val buildShizukuSupervisor = tasks.register<Exec>("buildShizukuSupervisor") {
    group = "build setup"
    dependsOn(prepareEmbeddedShizuku)
    workingDir = rootProject.projectDir
    commandLine("bash", "scripts/build-shizuku-supervisor.sh", generatedSupervisorAssets.get().asFile.absolutePath)
    inputs.dir(rootProject.file("native/shizuku-supervisor/src"))
    inputs.files(rootProject.file("native/shizuku-supervisor/Cargo.toml"),
        rootProject.file("native/shizuku-supervisor/Cargo.lock"),
        rootProject.file("scripts/build-shizuku-supervisor.sh"),
        rootProject.file("scripts/verify-shizuku-supervisor.py"),
        layout.projectDirectory.file("src/main/assets/embedded-shizuku-server.apk"))
    outputs.dir(generatedSupervisorAssets)
}
tasks.matching { it.name == "preBuild" || (it.name.startsWith("merge") && it.name.endsWith("Assets")) }.configureEach {
    dependsOn(buildShizukuSupervisor)
}
providers.gradleProperty("shizukuHostNativeDir").orNull?.let { directory ->
    tasks.withType<Test>().configureEach {
        systemProperty("java.library.path", project.file(directory).absolutePath)
        systemProperty("localadb.shizuku.native.required", "true")
    }
}


// Immutable reviewed updater + its exact verified lightweight NetworkCore AAR.
// The sole allowed substitution is the exact full edge to the matching slim module.
val verifiedNetworkCoreAar = layout.buildDirectory.file("verified-shared-packages/networkcore.aar")
val verifyExperimentalUpdaterArtifacts = tasks.register("verifyExperimentalUpdaterArtifacts") {
    group = "verification"
    val updaterAar = configurations.detachedConfiguration(
        dependencies.create("dev.n2k02:updater:0.1.0-exp-3de2e7f2c331@aar"))
    updaterAar.isTransitive = false
    val networkAar = configurations.detachedConfiguration(
        dependencies.create("dev.n2k02:networkcore-updater:0.1.0-exp-504f687a4a62@aar"))
    networkAar.isTransitive = false
    inputs.files(updaterAar, networkAar)
    outputs.file(verifiedNetworkCoreAar)
    doLast {
        fun verify(file: java.io.File, expected: String, label: String) {
            val actual = MessageDigest.getInstance("SHA-256").digest(file.readBytes())
                .joinToString("") { "%02x".format(it) }
            check(actual == expected) { "$label AAR checksum mismatch: $actual" }
            println("Verified $label AAR sha256=$actual")
        }
        verify(updaterAar.singleFile, "e43e422e92539bf870eb2dd0bd4e2c20a121e082e5e4bb79f49e06c5e6b4451f", "updater")
        verify(networkAar.singleFile, "298842d3409e41eabb88a9b21e39bf59fed641d81588f48f4f8a75f93d39d8ed", "lightweight NetworkCore")
        ZipFile(updaterAar.singleFile).use { aar ->
            check(aar.entries().asSequence().none { it.name.endsWith("/libn2k02_updater_metadata.so") }) { "Obsolete updater metadata JNI present" }
        }
        val target = verifiedNetworkCoreAar.get().asFile
        target.parentFile.mkdirs()
        networkAar.singleFile.copyTo(target, overwrite = true)
        verify(target, "298842d3409e41eabb88a9b21e39bf59fed641d81588f48f4f8a75f93d39d8ed", "packaging source NetworkCore")
    }
}
tasks.matching { it.name == "preBuild" || it.name == "check" }.configureEach {
    dependsOn(verifyExperimentalUpdaterArtifacts)
}
