plugins {
    id("emitkit.java-conventions")
}

dependencies {
    testImplementation(project(":generators:core"))
    testImplementation(testFixtures(project(":generators:core")))
    testImplementation(project(":generators:typescript-sdk"))
    testImplementation(project(":generators:react-query"))
    testImplementation(project(":generators:python-sdk"))
    testImplementation(project(":generators:java-sdk"))
    testImplementation(project(":generators:cli"))
    testImplementation(project(":generators:mcp"))
    testImplementation(project(":generators:mock"))
    testImplementation(libs.commons.compress)
    testImplementation(libs.jackson.databind)
}

// The test JVM does not inherit Gradle's system properties, so forward the toolchain settings explicitly.
tasks.withType<Test>().configureEach {
    // ToolchainTestVersionsTest reads the toolchain pins from two files, and GeneratedTestsRunIT reads
    // python-sdk's apikeys spec, so a change to any of them reruns the tests.
    inputs.files(
            rootProject.file("../deploy/docker/toolchain/Dockerfile"),
            rootProject.file("../deploy/docker/toolchain/vendor/build.gradle.kts"),
            project.file("../python-sdk/src/test/resources/specs/apikeys.yaml"))
        .withPathSensitivity(org.gradle.api.tasks.PathSensitivity.RELATIVE)
    for (name in listOf("emitkit.toolchain.image", "emitkit.sandbox.runtime", "compile-tests.required")) {
        providers.systemProperty(name).orNull?.let { systemProperty(name, it) }
    }
}
