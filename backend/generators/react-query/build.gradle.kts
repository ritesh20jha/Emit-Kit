plugins {
    id("emitkit.java-conventions")
}

dependencies {
    api(project(":generators:core"))
    api(project(":generators:typescript-sdk"))
    testImplementation(testFixtures(project(":generators:core")))
}
