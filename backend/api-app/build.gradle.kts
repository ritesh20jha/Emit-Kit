plugins {
    id("emitkit.spring-app")
}

dependencies {
    implementation(project(":domain"))
    implementation(project(":vcs"))
    implementation(project(":spec-engine"))
    implementation(project(":common"))
    implementation(project(":ai"))

    implementation(libs.spring.boot.starter.webmvc)
    implementation(libs.spring.boot.starter.validation)
    implementation(libs.spring.boot.starter.actuator)
    implementation(libs.spring.boot.starter.security)
    implementation(libs.spring.boot.starter.session.data.redis)
    implementation(libs.spring.boot.starter.oauth2.client)
    implementation(libs.springdoc.openapi.webmvc)
    implementation(libs.spring.boot.starter.amqp)
    // @Aspect (the @Audited aspect) needs the AspectJ weaver on the classpath.
    implementation(libs.spring.boot.starter.aspectj)
    // spring-amqp marks Jackson optional, so the JSON converter needs it at runtime; its constructor
    // overloads reference JsonMapper, so it is also needed at compile time.
    implementation(libs.jackson.databind)
    implementation(libs.jmustache)
    implementation(libs.java.diff.utils)
    implementation(libs.shedlock.spring)
    implementation(libs.shedlock.provider.jdbc.template)
    // Per-token rate limit (TOK-02): bucket4j over the Lettuce client it builds itself.
    implementation(libs.bucket4j.core)
    implementation(libs.bucket4j.lettuce)
    implementation(libs.lettuce.core)
    implementation(libs.spring.boot.data.redis)

    testImplementation(libs.spring.boot.starter.webmvc.test)
    testImplementation(libs.spring.security.test)
    testImplementation(libs.spring.boot.testcontainers)
    testImplementation(libs.testcontainers.core)
    testImplementation(libs.testcontainers.postgresql)
    testImplementation(libs.testcontainers.rabbitmq)
    testImplementation(libs.testcontainers.junit.jupiter)
    testImplementation(libs.testcontainers.vault)
    testImplementation(libs.spring.vault.core)
    testImplementation(libs.wiremock.standalone)
    testImplementation(testFixtures(project(":vcs")))
}

// -Dopenapi.update=true (scripts/export-openapi.sh) makes OpenApiSnapshotTest rewrite the committed spec.
tasks.withType<Test>().configureEach {
    providers.systemProperty("openapi.update").orNull?.let { systemProperty("openapi.update", it) }
    // Most ITs declare a nested @TestConfiguration, so each gets its own cached context, and each
    // context owns its own PostgreSQL, Redis and RabbitMQ containers. At Spring's default of 32
    // cached contexts the 512 MB test heap runs out; 16 evicts (and closes) the oldest ones instead.
    systemProperty("spring.test.context.cache.maxSize", "16")
}

// The convention plugin disables bootJar until a main class exists; api-app has one now.
tasks.named("bootJar") { enabled = true }

// The feed consumer bean (NTF-06) is not created in test contexts, so none of them connects to the dev
// broker on localhost:5672. NTF06ConsumerIT turns it back on with an inline property.
tasks.withType<Test>().configureEach {
    systemProperty("emitkit.feed.consumer.enabled", "false")
}
