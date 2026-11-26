import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Pure Kotlin/JVM: no android.* or androidx.* (CLAUDE.md → Working rules).
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(libs.jetbrains.markdown)
    implementation(libs.diff.match.patch)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(kotlin("test"))
    // JVM stand-in for android.icu in tests (SPEC.md → Architecture).
    testImplementation(libs.icu4j)
}

tasks.test {
    useJUnitPlatform()
}
