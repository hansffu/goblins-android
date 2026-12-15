plugins {
    id("org.jetbrains.kotlin.jvm")
}

java {
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_21)
    }
}

dependencies {
    implementation(project(":protocol"))
    testImplementation(kotlin("test-junit"))
}

// Standalone test producer for a mock-only connection over adb reverse.
tasks.register<Sync>("backgroundProbe") {
    dependsOn(tasks.testClasses)
    into(layout.buildDirectory.dir("backgroundProbe"))
    from(sourceSets.test.get().output.classesDirs)
    from(tasks.jar)
    from(configurations.testRuntimeClasspath)
}
