package io.openhue.codegen.plugin

import io.openhue.codegen.Generate
import org.jetbrains.amper.plugins.ExecutionAvoidance
import org.jetbrains.amper.plugins.Input
import org.jetbrains.amper.plugins.Output
import org.jetbrains.amper.plugins.TaskAction
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteRecursively
import kotlin.io.path.exists
import kotlin.io.path.isRegularFile
import kotlin.io.path.readBytes
import kotlin.io.path.relativeTo
import kotlin.io.path.walk

/** Writes generated sources into the committed source directory. */
@OptIn(ExperimentalPathApi::class)
@TaskAction(executionAvoidance = ExecutionAvoidance.Disabled)
fun regenerate(
    @Input(inferTaskDependency = false) spec: Path,
    @Input(inferTaskDependency = false) overrides: Path,
    @Output committedDir: Path,
    modelPackage: String,
    apiPackage: String,
) {
    committedDir.deleteRecursively()
    committedDir.createDirectories()
    Generate.run(spec, overrides, committedDir, modelPackage, apiPackage)
    println("regenerate: wrote ${files(committedDir).size} files into $committedDir")
}

/** Fails when the committed sources differ from what the generator produces now: missing, changed or extra files. */
@OptIn(ExperimentalPathApi::class)
@TaskAction
fun verifyGenerated(
    @Input(inferTaskDependency = false) spec: Path,
    @Input(inferTaskDependency = false) overrides: Path,
    @Input(inferTaskDependency = false) committedDir: Path,
    modelPackage: String,
    apiPackage: String,
    @Output scratchDir: Path,
) {
    scratchDir.deleteRecursively()
    scratchDir.createDirectories()
    Generate.run(spec, overrides, scratchDir, modelPackage, apiPackage)
    val expected = files(scratchDir)
    val committed = if (committedDir.exists()) files(committedDir) else emptyMap()
    val drift = (expected.keys + committed.keys).sorted().mapNotNull { rel ->
        val want = expected[rel]
        val have = committed[rel]
        when {
            have == null -> "missing: $rel"
            want == null -> "extra: $rel"
            !want.readBytes().contentEquals(have.readBytes()) -> "differs: $rel"
            else -> null
        }
    }
    check(drift.isEmpty()) {
        "generatedSources: $committedDir drifted from the generator, run `./kotlin do regenerate`:\n" + drift.joinToString(
            "\n"
        )
    }
    println("generatedSources: ${expected.size} files up to date")
}

@OptIn(ExperimentalPathApi::class)
private fun files(dir: Path): Map<String, Path> =
    dir.walk().filter { it.isRegularFile() }.associateBy { it.relativeTo(dir).toString().replace('\\', '/') }
