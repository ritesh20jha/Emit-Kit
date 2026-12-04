plugins {
    id("emitkit.java-conventions")
    `java-test-fixtures`
}

dependencies {
    // api: the SPI signatures expose ApiModel, Tag and Operation.
    api(project(":spec-engine"))
    implementation(project(":common"))
    implementation(libs.jmustache)
    // LintIssue carries swagger @Schema annotations that spec-engine keeps off its public classpath.
    compileOnly(libs.swagger.annotations)
    testCompileOnly(libs.swagger.annotations)
    // Test fixtures do not inherit the convention plugin's BOM; spec-engine's jspecify needs it.
    testFixturesImplementation(platform(libs.spring.boot.bom))
    testFixturesImplementation(libs.java.diff.utils)
}
