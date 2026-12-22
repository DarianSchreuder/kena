plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    application
}

kotlin { jvmToolchain(21) }
application { mainClass.set("org.kena.hub.MainKt") }

dependencies {
    implementation(project(":core"))
    implementation(libs.ktor.server.core)
    implementation(libs.ktor.server.netty)
    implementation(libs.ktor.server.content.negotiation)
    implementation(libs.ktor.serialization.json)
    implementation(libs.ktor.tls.certificates)
    implementation(libs.ktor.server.html)
    implementation(libs.sqlite.jdbc)
    implementation(libs.poi.ooxml)
    implementation(libs.zxing.core)
    implementation(libs.jmdns)
    runtimeOnly(libs.log4j.to.slf4j)
    runtimeOnly(libs.slf4j.simple)
    testImplementation(testFixtures(project(":core")))
    testImplementation(kotlin("test"))
    testImplementation(libs.okhttp)
    testImplementation(libs.jsoup)
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.launcher)
}
tasks.test {
    useJUnitPlatform()
    // Some tests start the real hub as its own process, with only what the hub itself runs with.
    val hubClasspath = sourceSets.main.get().runtimeClasspath
    inputs.files(hubClasspath)
    doFirst { systemProperty("kena.hub.classpath", hubClasspath.asPath) }
}
