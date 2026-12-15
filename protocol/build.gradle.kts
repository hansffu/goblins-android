plugins {
    id("org.jetbrains.kotlin.jvm")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    api("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1")
    api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.8.0")
    implementation("com.google.code.gson:gson:2.11.0")
    testImplementation(kotlin("test-junit"))
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.0")
}

val generatedRpc = layout.buildDirectory.dir("generated/goblinsRpc")
val generateGoblinsRpc by tasks.registering(Exec::class) {
    val script = rootProject.file("build-logic/generate_rpc.py")
    inputs.file(script)
    inputs.dir("schema")
    outputs.dir(generatedRpc)
    commandLine("python3", script, "schema", generatedRpc.get().asFile)
}

kotlin.sourceSets.main {
    kotlin.srcDir(generateGoblinsRpc)
}

val testGoblinsGenerator by tasks.registering(Exec::class) {
    commandLine("python3", "-B", rootProject.file("build-logic/test_generator.py"))
}

tasks.test {
    dependsOn(testGoblinsGenerator)
}
