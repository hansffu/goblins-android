plugins {
    id("com.google.devtools.ksp") version "2.1.20-2.0.1"
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

val externalProbe = providers.gradleProperty("externalProbe").orNull == "true"

abstract class BuildTerminal : Exec() {
    @get:OutputDirectory abstract val destination: DirectoryProperty
}

android {
    packaging.jniLibs.keepDebugSymbols += "**/libklethron_tsnet.so"
    packaging.resources.excludes += "META-INF/versions/9/OSGI-INF/MANIFEST.MF"
    namespace = "io.github.hansffu.goblins"
    compileSdk = 36
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "io.github.hansffu.goblins"
        minSdk = 36
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    flavorDimensions += "backend"
    productFlavors {
        create("mock") {
            dimension = "backend"
            applicationIdSuffix = ".mock"
            buildConfigField("boolean", "EXTERNAL_PROBE", externalProbe.toString())
            buildConfigField("boolean", "BACKGROUND_PROBE", (providers.gradleProperty("backgroundProbe").orNull == "true").toString())
        }
        create("real") {
            dimension = "backend"
        }
    }
    if (externalProbe) sourceSets.getByName("mock").manifest.srcFile("src/externalProbe/AndroidManifest.xml")
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_21)
    }
}

androidComponents {
    onVariants { variant ->
        val buildTerminal = tasks.register<BuildTerminal>("build${variant.name.replaceFirstChar { it.uppercase() }}Terminal") {
            inputs.files("build-vt.py", "src/main/cpp/terminal.c")
            commandLine("python3", "build-vt.py")
            argumentProviders.add(CommandLineArgumentProvider { listOf(destination.get().asFile.path) })
        }
        variant.sources.jniLibs?.addGeneratedSourceDirectory(buildTerminal, BuildTerminal::destination)
    }

    beforeVariants(selector().withBuildType("release").withFlavor("backend" to "mock")) {
        it.enable = false
    }
}

// The 0.18.0 binary runs on API 34+. Its only API 37 reference is an inlined
// permission name gated on targetSdk >= 37. Keep its native code, manifest,
// consumer rules and licenses intact until we compile against 37.2.
val tsnetBinary by configurations.creating { isTransitive = false }
val tsnetForApi36 by tasks.registering(Zip::class) {
    from(tsnetBinary.elements.map { zipTree(it.single().asFile) })
    exclude("META-INF/com/android/build/gradle/aar-metadata.properties")
    archiveFileName.set("tsnet-api36.aar")
    destinationDirectory.set(layout.buildDirectory.dir("tsnet"))
}

dependencies {
    implementation("androidx.datastore:datastore-preferences:1.1.7")
    implementation("androidx.room:room-runtime:2.7.2")
    ksp("androidx.room:room-compiler:2.7.2")
    tsnetBinary("com.klethron:tsnet:0.18.0@aar")
    "realImplementation"(files(tsnetForApi36))
    "realImplementation"("org.jspecify:jspecify:1.0.1")
    "realImplementation"("com.github.mwiede:jsch:2.28.9")
    "realImplementation"("org.bouncycastle:bcprov-jdk15to18:1.87")
    implementation(project(":core"))
    implementation(project(":protocol"))
    "mockImplementation"(project(":fake-server"))

    val composeBom = platform("androidx.compose:compose-bom:2025.04.01")
    implementation(composeBom)
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.navigation:navigation-compose:2.8.9")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-core:1.8.1")

    testImplementation(kotlin("test-junit"))
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.0")
    androidTestImplementation(composeBom)
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test:runner:1.6.2")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
