// Build-time only: fetches the jars the image needs offline. Runs in the Dockerfile vendor stage; the image has no network.
//   vendor:        the Jackson 2 jars that generated Java SDKs import (javac -cp /opt/vendor/*) and the JUnit console
//                  launcher that runs the generated Java and Kotlin tests (the only JUnit jar in the image).
//   tools:         the google-java-format all-deps jar.
//   kotlinVendor:  the Ktor and kotlinx jars the generated Kotlin SDK and its tests import, under /opt/vendor/kotlin.
//   kotlinTestVendor: kotlin.test and its JUnit 5 bridge, non-transitive, copied into the same /opt/vendor/kotlin.
val jacksonVersion = "2.17.2" // same jackson-databind pin as backend/generators/java-sdk build.gradle.kts.mustache
val gjfVersion = "2.0.0"
val junitVersion = "1.13.4" // junit-platform-console-standalone; bundles Jupiter 5.13.4
val kotlinTestVersion = "2.1.0" // same as the kotlinc in the kotlintool stage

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
    // Bundles the platform, Jupiter (api, params, engine), opentest4j and apiguardian: the one JUnit on the classpath.
    vendor("org.junit.platform:junit-platform-console-standalone:$junitVersion")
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

// The JVM runtime variant of a multiplatform library: the attributes make Gradle pick the -jvm variant of
// multiplatform transitives (coroutines, kotlinx-io) and the JVM variant of kotlin-test.
fun Configuration.jvmRuntimeVariant() {
    attributes {
        attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
        attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category.LIBRARY))
        attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, objects.named(LibraryElements.JAR))
        attribute(TargetJvmEnvironment.TARGET_JVM_ENVIRONMENT_ATTRIBUTE, objects.named(TargetJvmEnvironment.STANDARD_JVM))
        attribute(Attribute.of("org.jetbrains.kotlin.platform.type", String::class.java), "jvm")
    }
}

// The -jvm coordinates are plain JVM modules. JUnit is excluded: the standalone jar in `vendor` is the only copy.
val kotlinVendor by configurations.creating {
    jvmRuntimeVariant()
    exclude(group = "org.jetbrains.kotlin") // kotlinc 2.1.0 supplies its own stdlib, and kotlinTestVendor adds kotlin-test
    exclude(group = "org.junit.jupiter")
    exclude(group = "org.junit.platform")
}

// kotlin-test and its JUnit 5 bridge. Non-transitive: the bridge's own JUnit API and the stdlib come from elsewhere.
val kotlinTestVendor by configurations.creating {
    jvmRuntimeVariant()
    isTransitive = false
}

dependencies {
    kotlinVendor("io.ktor:ktor-client-core-jvm:$ktorVersion")
    kotlinVendor("io.ktor:ktor-client-cio-jvm:$ktorVersion")
    kotlinVendor("io.ktor:ktor-client-content-negotiation-jvm:$ktorVersion")
    kotlinVendor("io.ktor:ktor-client-mock-jvm:$ktorVersion")
    kotlinVendor("io.ktor:ktor-serialization-kotlinx-json-jvm:$ktorVersion")
    kotlinVendor("org.jetbrains.kotlinx:kotlinx-serialization-json-jvm:$serializationVersion")
    kotlinTestVendor("org.jetbrains.kotlin:kotlin-test-junit5:$kotlinTestVersion")
    kotlinTestVendor("org.jetbrains.kotlin:kotlin-test:$kotlinTestVersion")
}

tasks.register<Copy>("kotlinVendorJars") {
    from(kotlinVendor)
    from(kotlinTestVendor)
    into(layout.buildDirectory.dir("kotlin-vendor"))
}
