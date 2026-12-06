import java.io.RandomAccessFile

plugins {
    java
    id("org.springframework.boot")
}

dependencies {
    implementation(project(":contracts"))
    implementation(platform(org.springframework.boot.gradle.plugin.SpringBootPlugin.BOM_COORDINATES))
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.boot:spring-boot-starter-data-jpa")
    implementation("org.springframework.boot:spring-boot-starter-liquibase")
    implementation("com.squareup.okhttp3:okhttp-jvm:5.5.1")

    runtimeOnly("com.h2database:h2")

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

val postmanFixtures = layout.buildDirectory.dir("postman-fixtures")

val postmanPassedFixture = tasks.register<Zip>("postmanPassedFixture") {
    from(rootProject.layout.projectDirectory.dir("postman/fixtures/passed"))
    destinationDirectory.set(postmanFixtures)
    archiveFileName.set("passed.zip")
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

val postmanFailedFixture = tasks.register<Zip>("postmanFailedFixture") {
    from(rootProject.layout.projectDirectory.dir("postman/fixtures/failed"))
    destinationDirectory.set(postmanFixtures)
    archiveFileName.set("failed.zip")
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

val preparePostmanFixtures = tasks.register("preparePostmanFixtures") {
    group = "verification"
    description = "Prepares deterministic ZIP examples and an oversized file for the Postman collection."
    dependsOn(postmanPassedFixture, postmanFailedFixture)
    val corrupt = postmanFixtures.map { it.file("corrupt.zip") }
    val oversized = postmanFixtures.map { it.file("oversized.zip") }
    outputs.files(corrupt, oversized)
    doLast {
        corrupt.get().asFile.writeText("This is not a ZIP archive.\n", Charsets.UTF_8)
        RandomAccessFile(oversized.get().asFile, "rw").use {
            it.setLength(10L * 1024 * 1024 + 1)
        }
    }
}

tasks.test {
    dependsOn(preparePostmanFixtures)
    inputs.dir(rootProject.layout.projectDirectory.dir("postman"))
    systemProperty("postman.directory", rootProject.layout.projectDirectory.dir("postman").asFile.absolutePath)
    systemProperty("postman.fixtures", postmanFixtures.get().asFile.absolutePath)
    systemProperty("deployment.directory", rootProject.layout.projectDirectory.asFile.absolutePath)
    inputs.files(rootProject.file("compose.yaml"), rootProject.file(".dockerignore"),
        rootProject.file("gateway/Dockerfile"), rootProject.file("file-storing-service/Dockerfile"),
        rootProject.file("file-analysis-service/Dockerfile"))
}
