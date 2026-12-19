plugins {
    id("emitkit.java-conventions")
}

dependencies {
    api(project(":generators:core"))
    testImplementation(testFixtures(project(":generators:core")))
    testImplementation(libs.jackson.databind) // tests read examples.json and schemas.json
}
