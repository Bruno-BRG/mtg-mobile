import javax.inject.Inject

plugins {
    `java-library`
}

/*
 * The ManaForge engine (../mtg/engine), built for Android.
 *
 * Its sources are copied from the checkout at build time, with line endings made LF, and patches/engine-android.patch
 * is applied on top. The patch replaces the Java 21 APIs Android does not have (virtual threads, Thread.ofPlatform,
 * System.Logger, List.getFirst). It fails the build when ../mtg changes a patched line, so a drift is never silent.
 * EngineConfig is left out: it only wires Spring. MobileEngines (in this module) builds the engine without Spring.
 */

val manaforgeDir: File = rootProject.file(providers.gradleProperty("manaforge.dir").get())
val engineSrc = manaforgeDir.resolve("engine/src/main/java")
val engineRes = manaforgeDir.resolve("engine/src/main/resources")
val patchFile = rootProject.file("patches/engine-android.patch")
val generated = layout.buildDirectory.dir("generated/engine-src")

abstract class PortEngineSources @Inject constructor(private val exec: ExecOperations, private val fs: FileSystemOperations) :
    DefaultTask() {
    @get:InputDirectory abstract val source: DirectoryProperty
    @get:InputFile abstract val patch: RegularFileProperty
    @get:OutputDirectory abstract val output: DirectoryProperty

    @TaskAction
    fun port() {
        val out = output.get().asFile
        fs.delete { delete(out) }
        fs.copy {
            from(source)
            exclude("**/EngineConfig.java")
            into(out)
            filter { line: String -> line.removeSuffix("\r") }
        }
        exec.exec {
            workingDir = out
            // Inside a repository, git apply silently skips paths outside the current folder. The ceiling stops git
            // from finding this repository, so the patch applies to the copied sources as a plain patch.
            environment("GIT_CEILING_DIRECTORIES", out.parentFile.absolutePath)
            commandLine("git", "apply", "--whitespace=nowarn", "--verbose", patch.get().asFile.absolutePath)
        }
        val runtime = out.resolve("com/manaforge/engine/internal/ForgeRuntime.java").readText()
        check("EngineThreads" in runtime && "System.Logger" !in runtime) {
            "patches/engine-android.patch did not apply to the engine sources."
        }
    }
}

val portEngineSources = tasks.register<PortEngineSources>("portEngineSources") {
    source.set(engineSrc)
    patch.set(patchFile)
    output.set(generated)
}

sourceSets {
    main {
        java.srcDir(portEngineSources)
        resources.srcDir(engineRes)
    }
}


tasks.withType<JavaCompile>().configureEach {
    options.release.set(21)
    options.encoding = "UTF-8"
}

val forgeVersion = "2.0.17-SNAPSHOT"

dependencies {
    // Forge pulls networking stacks for its own online play. The engine never loads them, and they would add
    // megabytes to the APK, so they stay out. The JVM benchmark runs without them too, which proves it.
    fun ExternalModuleDependency.trimForge() {
        exclude(group = "io.netty")
        exclude(group = "org.eclipse.jetty")
        exclude(group = "org.jupnp")
        exclude(group = "com.apptasticsoftware")
    }
    api("forge:forge-core:$forgeVersion") { trimForge() }
    api("forge:forge-game:$forgeVersion") { trimForge() }
    api("forge:forge-ai:$forgeVersion") { trimForge() }
    api("forge:forge-gui:$forgeVersion") { trimForge() }
    api("org.apache.commons:commons-lang3:3.18.0")

    // Only for the Spring annotations left on the engine classes. Missing annotation classes are ignored at run time.
    compileOnly("org.springframework.boot:spring-boot:3.5.16")
    compileOnly("org.springframework:spring-context:6.2.19")
    // IGuiBase names a jupnp type in one method signature; the headless GUI returns null and never loads it.
    compileOnly("org.jupnp:org.jupnp:3.0.5")
}
