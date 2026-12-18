package io.openhue.abi

import org.jetbrains.amper.plugins.CompilationArtifact
import org.jetbrains.amper.plugins.ExecutionAvoidance
import org.jetbrains.amper.plugins.Input
import org.jetbrains.amper.plugins.Output
import org.jetbrains.amper.plugins.TaskAction
import org.jetbrains.kotlin.abi.tools.AbiFilters
import org.jetbrains.kotlin.abi.tools.AbiTools
import org.jetbrains.kotlin.abi.tools.KlibTarget
import java.nio.file.Path
import kotlin.io.path.copyTo
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteIfExists
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readText
import kotlin.io.path.writeText

private val tools: AbiTools by lazy { AbiTools.getInstance(AbiTools::class.java.classLoader) }

private val isMacOs: Boolean = System.getProperty("os.name").startsWith("Mac", ignoreCase = true)

/**
 * Dumps the JVM ABI of the module jar, plus the klib ABI of the release klibs under [buildTasksDir].
 * Apple klibs are only built on macOS, so elsewhere the klib half is skipped. On macOS a target the committed klib
 * dump covers but this build lacks fails the task, instead of being dropped from the dump as if its API were removed.
 */
@TaskAction
fun dumpAbi(
    @Input jar: CompilationArtifact,
    @Input(inferTaskDependency = false) buildTasksDir: Path,
    @Input(inferTaskDependency = false) baselineDir: Path,
    moduleName: String,
    @Output outDir: Path,
) {
    outDir.createDirectories()
    val jvm = StringBuilder()
    tools.printJvmDump(jvm, listOf(jar.artifact.toFile()), AbiFilters.EMPTY)
    outDir.resolve("$moduleName.api").writeText(jvm.toString())

    val klibDump = outDir.resolve("$moduleName.klib.api")
    if (!isMacOs) {
        klibDump.deleteIfExists()
        println("ABI: klib check skipped (not macOS)")
        return
    }
    val allTargets = listOf("ios_arm64", "ios_simulator_arm64", "macos_arm64")
    val candidates = allTargets.associateWith { konan ->
        val camel = konan.split('_').joinToString("") { it.replaceFirstChar(Char::uppercase) }
        buildTasksDir.resolve("_${moduleName}_compile${camel}Release")
    }
    // Only the Apple platforms this module builds have a release compile directory (openhue-mcp has macOS only).
    val taskDirs = candidates.filterValues { it.isDirectory() }
    val missing = missingKlibTargets(
        isMacOs, baselineTargets(baselineDir.resolve("$moduleName.klib.api")),
        taskDirs.keys.map(::konanToDumpName).toSet()
    )
    check(missing.isEmpty()) {
        "no release klib for ${missing.sorted().joinToString()}, which $moduleName.klib.api covers: " +
            "run `./kotlin build -m $moduleName -v release` on macOS first"
    }
    // A module with no Apple targets (openhue-syncbox) has no release klibs and no klib baseline.
    if (taskDirs.isEmpty() && !baselineDir.resolve("$moduleName.klib.api").exists()) {
        klibDump.deleteIfExists()
        println("ABI: klib check skipped (no Apple targets)")
        return
    }
    check(taskDirs.isNotEmpty()) { "no release klibs for $moduleName: run `./kotlin build -m $moduleName -v release` first" }
    val targets = taskDirs.keys.toList()
    // A module without Kotlin sources runs its release compiles but writes no klib.
    if (taskDirs.values.all { it.isDirectory() && it.listDirectoryEntries().isEmpty() }) {
        klibDump.deleteIfExists()
        println("ABI: klib check skipped (no sources, release compiles produced no klib)")
        return
    }
    val merged = tools.createKlibDump()
    for (konan in targets) {
        val klib = taskDirs.getValue(konan).resolve("$moduleName.klib")
        if (klib.exists()) {
            merged.merge(tools.extractKlibAbi(klib.toFile(), KlibTarget.fromKonanTargetName(konan), AbiFilters.EMPTY))
        } else {
            error("no klib for $konan at $klib: run `./kotlin build -m $moduleName -v release` first")
        }
    }
    merged.print(klibDump.toFile())
}

@TaskAction
fun checkAbi(
    @Input builtDir: Path,
    @Input(inferTaskDependency = false) baselineDir: Path,
    moduleName: String,
) {
    val problems = listOf("$moduleName.api", "$moduleName.klib.api").mapNotNull { name ->
        val built = builtDir.resolve(name)
        val baseline = baselineDir.resolve(name)
        when {
            !built.exists() -> null
            !baseline.exists() -> "missing baseline $baseline"
            built.readText() != baseline.readText() -> "ABI changed in $name:\n" + tools.filesDiff(
                baseline.toFile(),
                built.toFile()
            )

            else -> null
        }
    }
    check(problems.isEmpty()) { problems.joinToString("\n") + "\nrun `./kotlin do updateAbi` if intended" }
    println("ABI matches baseline")
}

@TaskAction(executionAvoidance = ExecutionAvoidance.Disabled)
fun updateAbi(@Input builtDir: Path, @Output baselineDir: Path, moduleName: String) {
    baselineDir.createDirectories()
    for (name in listOf("$moduleName.api", "$moduleName.klib.api")) {
        val built = builtDir.resolve(name)
        if (built.exists()) built.copyTo(baselineDir.resolve(name), overwrite = true)
    }
}
