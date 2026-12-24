pluginManagement {
    includeBuild("build-logic")
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

plugins {
    // Auto-provisions JDK 21 for the Java toolchain.
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

rootProject.name = "emitkit"

include(
    "common",
    "domain",
    "vcs",
    "spec-engine",
    "generators:core",
    "generators:workflows",
    "generators:typescript-sdk",
    "generators:react-query",
    "generators:java-sdk",
    "generators:csharp-sdk",
    "generators:go-sdk",
    "generators:python-sdk",
    "generators:kotlin-sdk",
    "generators:mcp",
    "generators:docs",
    "generators:docs-site",
    "generators:mock",
    "generators:postman",
    "generators:cli",
    "generators:compile-tests",
    "ai",
    "api-app",
    "worker-app",
    "architecture-tests",
)
