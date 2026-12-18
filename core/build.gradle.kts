plugins {
    `java-library`
    application
}

/*
 * Everything of the phone app that is not Android: the local HTTP server that speaks ManaForge's API, the stores,
 * the Scryfall image cache, sync and updates, and the benchmark. It runs on a desktop JVM too, which is how it is
 * tested and how the web UI is tried in a browser at many screen sizes.
 */

val manaforgeDir: File = rootProject.file(providers.gradleProperty("manaforge.dir").get())

tasks.withType<JavaCompile>().configureEach {
    options.release.set(21)
    options.encoding = "UTF-8"
}

dependencies {
    api(project(":engine-port"))
    api("org.nanohttpd:nanohttpd:2.3.1")
    api("com.google.code.gson:gson:2.13.2")
    api("org.xerial:sqlite-jdbc:3.55.0.0")

    testImplementation(platform("org.junit:junit-bom:5.13.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

val starterDecks = manaforgeDir.resolve("backend/src/main/resources/starter-decks")
val bracketList = manaforgeDir.resolve("backend/src/main/resources/bracket/two-card-wins.txt")
val forgeDir = manaforgeDir.resolve("forge/forge-gui")
val catalogDb = manaforgeDir.resolve("import/database.sqlite")

// The pinned Forge commit, available at runtime through com.manaforge.mobile.ForgeRevision. Generated from
// gradle.properties so upgrading Forge only edits that file.
val forgeRevision: Provider<String> = providers.gradleProperty("manaforge.forgeRevision")

val generateBuildInfo = tasks.register("generateBuildInfo") {
    val revision = forgeRevision
    val propertiesFile = layout.buildDirectory.file("generated/build-info/manaforge-build.properties")
    inputs.property("forge.revision", revision)
    outputs.file(propertiesFile)
    doLast {
        val file = propertiesFile.get().asFile
        file.parentFile.mkdirs()
        file.writeText("forge.revision=${revision.get()}\n")
    }
}

// The starter decks and the two-card combo list of the ManaForge backend, so the phone rates decks offline the same
// way the server does and a phone that never connected still has decks to play.
tasks.processResources {
    from(starterDecks) { into("starter-decks") }
    from(bracketList) { into("bracket") }
    from(generateBuildInfo)
}

tasks.test {
    useJUnitPlatform()
    maxHeapSize = "3g"
    systemProperty("manaforge.forge.dir", forgeDir.absolutePath)
    systemProperty("manaforge.catalog", catalogDb.absolutePath)
    testLogging { events("failed"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}

application {
    mainClass.set("com.manaforge.mobile.DesktopMain")
}

tasks.named<JavaExec>("run") {
    maxHeapSize = "3g"
    systemProperty("manaforge.forge.dir", forgeDir.absolutePath)
    systemProperty("manaforge.catalog", catalogDb.absolutePath)
    workingDir = rootProject.projectDir
}

/** Runs the benchmark on this machine's JVM: ./gradlew :core:bench -Pgames=3 -Plevel=EXPERT -PheapMb=512 */
tasks.register<JavaExec>("bench") {
    group = "verification"
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("com.manaforge.mobile.bench.Bench")
    maxHeapSize = "${providers.gradleProperty("heapMb").getOrElse("768")}m"
    args(
        forgeDir.absolutePath,
        providers.gradleProperty("games").getOrElse("3"),
        providers.gradleProperty("level").getOrElse("MEDIUM"),
    )
}
