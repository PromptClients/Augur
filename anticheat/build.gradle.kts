plugins {
    java
    id("com.gradleup.shadow") version "8.3.5"
}

group = "dev.augur"
version = "0.13.0"

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(21))
    }
}

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
    maven("https://repo.codemc.io/repository/maven-releases/")
}

dependencies {
    compileOnly("io.papermc.paper:paper-api:1.21.1-R0.1-SNAPSHOT")
    // Bundled by the Paper server at runtime; needed explicitly for unit tests.
    compileOnly("it.unimi.dsi:fastutil:8.5.6")
    testImplementation("it.unimi.dsi:fastutil:8.5.6")
    testImplementation("io.papermc.paper:paper-api:1.21.1-R0.1-SNAPSHOT")
    implementation("com.github.retrooper:packetevents-spigot:2.14.0")

    testImplementation(platform("org.junit:junit-bom:5.11.3"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release.set(21)
    options.compilerArgs.addAll(listOf("-Xlint:all,-processing,-serial", "-Werror"))
}

tasks.test {
    useJUnitPlatform()
    // Offline replay of recorded human input (skipped unless set): -Daugur.humanReplay=<dir>
    System.getProperty("augur.humanReplay")?.let { systemProperty("augur.humanReplay", it) }
    System.getProperty("augur.clickReplay")?.let { systemProperty("augur.clickReplay", it) }
    System.getProperty("augur.debugFluid")?.let { systemProperty("augur.debugFluid", it) }
    System.getProperty("augur.halReplay")?.let { systemProperty("augur.halReplay", it) }
    System.getProperty("augur.recordingReplay")?.let { systemProperty("augur.recordingReplay", it) }
    System.getProperty("augur.replayCenter")?.let { systemProperty("augur.replayCenter", it) }
    System.getProperty("augur.replayQuantize")?.let { systemProperty("augur.replayQuantize", it) }
    System.getProperty("augur.replayExcludeKnockback")?.let { systemProperty("augur.replayExcludeKnockback", it) }
    System.getProperty("augur.replayPositionGrid")?.let { systemProperty("augur.replayPositionGrid", it) }
    System.getProperty("augur.bench")?.let { systemProperty("augur.bench", it) }
    System.getProperty("augur.gamecrate")?.let { systemProperty("augur.gamecrate", it) }
    System.getProperty("augur.gamecrateOnly")?.let { systemProperty("augur.gamecrateOnly", it) }
    System.getProperty("augur.gamecrateBlocks")?.let { systemProperty("augur.gamecrateBlocks", it) }
    System.getProperty("augur.fittsReplay")?.let { systemProperty("augur.fittsReplay", it) }
    System.getProperty("augur.benchJfr")?.let { jvmArgs("-XX:StartFlightRecording=filename=$it,settings=profile") }
    testLogging.showStandardStreams = System.getProperty("augur.bench") != null
    maxHeapSize = "2g"
    testLogging {
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

tasks.processResources {
    filesMatching("plugin.yml") {
        expand("version" to project.version)
    }
}

tasks.jar {
    archiveClassifier.set("thin")
}

tasks.shadowJar {
    archiveClassifier.set("")
    archiveFileName.set("Augur-${project.version}.jar")
    // PacketEvents is shaded and relocated so it can never collide with another plugin's copy.
    relocate("com.github.retrooper.packetevents", "dev.augur.shaded.packetevents.api")
    relocate("io.github.retrooper.packetevents", "dev.augur.shaded.packetevents.impl")
    // PacketEvents ships its own Adventure; relocate it away from Paper's bundled Adventure.
    relocate("net.kyori", "dev.augur.shaded.kyori")
    exclude("META-INF/maven/**")
}

tasks.build {
    dependsOn(tasks.shadowJar)
}
