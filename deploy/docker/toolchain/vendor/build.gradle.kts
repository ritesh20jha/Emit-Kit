// Build-time only: fetches the Jackson 2 jars that generated Java SDKs import (javac -cp /opt/vendor/*)
// and the google-java-format all-deps jar. Runs in the Dockerfile vendor stage; the image has no network.
val jacksonVersion = "2.17.2" // same jackson-databind pin as backend/generators/java-sdk build.gradle.kts.mustache
val gjfVersion = "2.0.0"

plugins {
    `java-library` // supplies the consumer attributes Gradle needs to resolve transitive jars
}

val vendor by configurations.creating
val tools by configurations.creating {
    isTransitive = false // the all-deps jar already bundles its dependencies
}

repositories {
    mavenCentral()
}

dependencies {
    vendor("com.fasterxml.jackson.core:jackson-databind:$jacksonVersion")
    tools("com.google.googlejavaformat:google-java-format:$gjfVersion:all-deps")
}

tasks.register<Copy>("vendorJars") {
    from(vendor)
    into(layout.buildDirectory.dir("vendor"))
}

tasks.register<Copy>("toolJars") {
    from(tools) {
        rename { "google-java-format-all-deps.jar" }
    }
    into(layout.buildDirectory.dir("tools"))
}

// Kotlin SDK dependencies for /opt/vendor/kotlin. Same pins as GEN-17's build.gradle.kts.mustache.
val ktorVersion = "3.0.3"
val serializationVersion = "1.7.3"

// The -jvm coordinates are plain JVM modules; the attributes make Gradle pick the JVM runtime variant of
// their multiplatform transitives (coroutines, kotlinx-io).
val kotlinVendor by configurations.creating {
    attributes {
        attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
        attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category.LIBRARY))
        attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, objects.named(LibraryElements.JAR))
        attribute(TargetJvmEnvironment.TARGET_JVM_ENVIRONMENT_ATTRIBUTE, objects.named(TargetJvmEnvironment.STANDARD_JVM))
        attribute(Attribute.of("org.jetbrains.kotlin.platform.type", String::class.java), "jvm")
    }
    exclude(group = "org.jetbrains.kotlin") // kotlinc 2.1.0 supplies its own stdlib
}

dependencies {
    kotlinVendor("io.ktor:ktor-client-core-jvm:$ktorVersion")
    kotlinVendor("io.ktor:ktor-client-cio-jvm:$ktorVersion")
    kotlinVendor("io.ktor:ktor-client-content-negotiation-jvm:$ktorVersion")
    kotlinVendor("io.ktor:ktor-serialization-kotlinx-json-jvm:$ktorVersion")
    kotlinVendor("org.jetbrains.kotlinx:kotlinx-serialization-json-jvm:$serializationVersion")
}

tasks.register<Copy>("kotlinVendorJars") {
    from(kotlinVendor)
    into(layout.buildDirectory.dir("kotlin-vendor"))
}
