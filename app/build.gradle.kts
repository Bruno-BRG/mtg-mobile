import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

plugins {
    id("com.android.application")
}

val manaforgeDir: File = rootProject.file(providers.gradleProperty("manaforge.dir").get())
val forgeRes = manaforgeDir.resolve("forge/forge-gui/res")

android {
    namespace = "com.manaforge.mobile.app"
    compileSdk = 36

    defaultConfig {
        // Not com.manaforge.mobile, the app up to 1.0.11: that one was signed with a key that is gone, and Android
        // never updates across signatures. Under its own name this app installs beside it and copies its card images
        // (ImageImporter). If this key is ever lost too, do the same again: a new name here, and a new port and the
        // old one's in MobileApp.
        applicationId = "com.manaforge.app"
        minSdk = 26
        targetSdk = 36
        versionCode = providers.gradleProperty("app.versionCode").get().toInt()
        versionName = providers.gradleProperty("app.versionName").get()
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
        // Backports java.time, streams and other Java 8-17 library APIs to older Android versions.
        isCoreLibraryDesugaringEnabled = true
    }

    // Release signing comes from ~/.gradle/gradle.properties (outside the repo), never from the debug key.
    signingConfigs {
        create("release") {
            providers.gradleProperty("manaforge.release.keystore").orNull?.let { storeFile = file(it) }
            storePassword = providers.gradleProperty("manaforge.release.storePassword").orNull
            keyAlias = providers.gradleProperty("manaforge.release.keyAlias").orNull
            keyPassword = providers.gradleProperty("manaforge.release.keyPassword").orNull
        }
    }

    buildTypes {
        release {
            // R8 rules for Forge come later (PLAN.md, phase 7). Until then the release build is not minified.
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
        }
    }

    packaging {
        resources {
            excludes += listOf(
                "META-INF/*.md", "META-INF/LICENSE*", "META-INF/NOTICE*", "META-INF/DEPENDENCIES",
                "META-INF/versions/9/OSGI-INF/MANIFEST.MF", "META-INF/INDEX.LIST", "**/module-info.class",
            )
        }
        jniLibs { useLegacyPackaging = false }
    }
}

dependencies {
    // sqlite-jdbc ships no Android libraries; the app uses the system SQLite (AndroidSqlDriver).
    implementation(project(":core")) { exclude(group = "org.xerial") }
    implementation("androidx.core:core:1.17.0")
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")
}

// Warn when ../mtg is not at the commit this app was verified against (the task and gradle.properties hold the check).
tasks.named("preBuild") {
    dependsOn(rootProject.tasks.named("checkManaforgeCommit"))
}

/*
 * Forge's rules, packed for the phone: res/ without the card scripts, plus res/cardsfolder/cardsfolder.zip with all
 * 34 thousand scripts. Forge reads that zip itself, so the first start extracts about three thousand files, not 37.
 */
val zipCardScripts = tasks.register<Zip>("zipCardScripts") {
    from(forgeRes.resolve("cardsfolder")) { exclude("cardsfolder.zip") }
    archiveFileName.set("cardsfolder.zip")
    destinationDirectory.set(layout.buildDirectory.dir("forge-pack"))
    isReproducibleFileOrder = true
    isPreserveFileTimestamps = false
}

abstract class PackForgeRes : DefaultTask() {
    @get:InputDirectory abstract val res: DirectoryProperty
    @get:InputFile abstract val cardScripts: RegularFileProperty
    @get:Input abstract val revision: Property<String>
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction
    fun pack() {
        val out = outputDir.get().asFile
        out.deleteRecursively()
        out.mkdirs()
        val zipFile = out.resolve("forge-res.zip")
        val base = res.get().asFile
        ZipOutputStream(zipFile.outputStream().buffered()).use { zip ->
            base.walkTopDown()
                .filter { it.isFile && !it.relativeTo(base).invariantSeparatorsPath.startsWith("cardsfolder/") }
                .sortedBy { it.relativeTo(base).invariantSeparatorsPath }
                .forEach { file ->
                    zip.putNextEntry(ZipEntry("res/" + file.relativeTo(base).invariantSeparatorsPath).apply { time = 0 })
                    file.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                }
            zip.putNextEntry(ZipEntry("res/cardsfolder/cardsfolder.zip").apply { time = 0 })
            cardScripts.get().asFile.inputStream().use { it.copyTo(zip) }
            zip.closeEntry()
        }
        // The app extracts the pack again whenever this changes.
        val digest = MessageDigest.getInstance("SHA-256").digest(zipFile.readBytes())
        out.resolve("forge-res.version").writeText(revision.get() + "-" + digest.take(8).joinToString("") { "%02x".format(it) })
    }
}

val packForgeRes = tasks.register<PackForgeRes>("packForgeRes") {
    res.set(forgeRes)
    cardScripts.set(zipCardScripts.flatMap { it.archiveFile })
    revision.set(providers.gradleProperty("manaforge.forgeRevision"))
    outputDir.set(layout.buildDirectory.dir("generated/forge-assets"))
}

extensions.getByType<ApplicationAndroidComponentsExtension>().onVariants { variant ->
    variant.sources.assets?.addGeneratedSourceDirectory(packForgeRes, PackForgeRes::outputDir)
}

/*
 * The ManaForge web app (the Vite build in ../mtg/dist) and the card catalog (../mtg/import/database.sqlite). Neither
 * is committed: build them in the ManaForge checkout first. Card images are never packed; the phone downloads them.
 */
abstract class PackAppAssets : DefaultTask() {
    @get:InputDirectory abstract val web: DirectoryProperty
    @get:InputFile abstract val catalog: RegularFileProperty
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction
    fun pack() {
        val out = outputDir.get().asFile
        out.deleteRecursively()
        val webDir = web.get().asFile
        check(webDir.resolve("index.html").isFile) { "No index.html in $webDir. Run npm run build in the ManaForge checkout." }
        webDir.copyRecursively(out.resolve("web"))
        catalog.get().asFile.copyTo(out.resolve("catalog.sqlite"))
    }
}

val packAppAssets = tasks.register<PackAppAssets>("packAppAssets") {
    web.set(manaforgeDir.resolve("dist"))
    catalog.set(manaforgeDir.resolve("import/database.sqlite"))
    outputDir.set(layout.buildDirectory.dir("generated/app-assets"))
}

extensions.getByType<ApplicationAndroidComponentsExtension>().onVariants { variant ->
    variant.sources.assets?.addGeneratedSourceDirectory(packAppAssets, PackAppAssets::outputDir)
}
