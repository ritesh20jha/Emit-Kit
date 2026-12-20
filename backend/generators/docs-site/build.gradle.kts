plugins {
    id("emitkit.java-conventions")
}

dependencies {
    api(project(":generators:core"))
    implementation(project(":generators:docs"))
    implementation(libs.commonmark)
    implementation(libs.commonmark.ext.gfm.tables)
    testImplementation(testFixtures(project(":generators:core")))
    testImplementation(libs.jackson.databind)
}
