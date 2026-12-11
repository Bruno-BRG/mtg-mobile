plugins {
    id("com.android.application") version "9.5.3" apply false
}

val manaforgeDir: File = rootProject.file(providers.gradleProperty("manaforge.dir").get())

/** Warns when ../mtg is not at the commit this repository was verified against. */
val checkManaforgeCommit = tasks.register("checkManaforgeCommit") {
    val expected = providers.gradleProperty("manaforge.commit")
    val head = providers.exec {
        commandLine("git", "-C", manaforgeDir.absolutePath, "rev-parse", "HEAD")
        isIgnoreExitValue = true
    }.standardOutput.asText
    doLast {
        val actual = head.get().trim()
        if (actual != expected.get()) {
            logger.warn("ManaForge checkout ${manaforgeDir} is at $actual, verified against ${expected.get()}.")
        }
    }
}
