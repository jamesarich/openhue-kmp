package io.openhue.detekt

import org.jetbrains.amper.plugins.ExecutionAvoidance
import org.jetbrains.amper.plugins.Input
import org.jetbrains.amper.plugins.Output
import org.jetbrains.amper.plugins.TaskAction
import java.io.File
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.createParentDirectories
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.name
import kotlin.io.path.pathString

private const val MAIN_CLASS = "dev.detekt.cli.Main"

/** Runs detekt with type resolution over the module's JVM sources and fails on any finding not in the baseline. */
@TaskAction
fun detekt(
    @Input inputs: DetektInputs,
    @Input(inferTaskDependency = false) baselineFile: Path,
    @Output reportDir: Path,
) {
    reportDir.createDirectories()
    val report = reportDir.resolve("detekt.sarif")
    val extra = buildList {
        if (baselineFile.isRegularFile()) addAll(listOf("--baseline", baselineFile.pathString))
        addAll(listOf("--report", "sarif:${report.pathString}"))
    }
    val exit = run(inputs, extra) ?: return
    check(exit == 0) { "detekt: findings or failure (exit $exit), see above; report at $report" }
}

/** Writes every current finding into the baseline, so only new ones fail `detekt`. */
@TaskAction(executionAvoidance = ExecutionAvoidance.Disabled)
fun updateDetektBaseline(@Input inputs: DetektInputs, @Output baselineFile: Path) {
    baselineFile.createParentDirectories()
    val exit = run(inputs, listOf("--create-baseline", "--baseline", baselineFile.pathString)) ?: return
    check(exit == 0) { "detekt: baseline run failed (exit $exit)" }
    println("detekt: wrote $baselineFile")
}

/**
 * Rewrites the sources with the fixes of every rule that supports auto-correct, with the same type resolution as
 * `detekt`. Findings it cannot fix are printed but do not fail the command; `detekt` still gates them.
 */
@TaskAction(executionAvoidance = ExecutionAvoidance.Disabled)
fun detektFormat(@Input inputs: DetektInputs) {
    val exit = run(inputs, listOf("--auto-correct")) ?: return
    println("detekt: auto-correct finished (exit $exit); review the diff, then run `./kotlin check detekt`")
}

/** Returns detekt's exit code, or null when the module has no Kotlin sources to analyze. */
private fun run(inputs: DetektInputs, extra: List<String>): Int? {
    val sourceDirs = inputs.sources.sourceDirectories.filter { it.isDirectory() }
    if (sourceDirs.isEmpty()) {
        println("detekt: no sources")
        return null
    }
    val classpath = inputs.moduleClasspath.resolvedFiles + inputs.localJars.map { it.artifact }
    val command = buildList {
        add(ProcessHandle.current().info().command().orElse("java"))
        addAll(listOf("-cp", inputs.detektClasspath.resolvedFiles.joinToString(File.pathSeparator), MAIN_CLASS))
        addAll(listOf("--input", sourceDirs.joinToString(File.pathSeparator) { it.pathString }))
        addAll(listOf("--analysis-mode", "full"))
        if (classpath.isNotEmpty()) addAll(listOf("--classpath", classpath.joinToString(File.pathSeparator)))
        // settings.kotlin.languageVersion is null by default, so the language level must match the Kotlin version.
        inputs.jvmTarget?.let { addAll(listOf("--jvm-target", it.toString())) }
        addAll(listOf("--language-version", "2.5", "--api-version", "2.5"))
        addAll(listOf("--config", inputs.configFile.pathString, "--build-upon-default-config"))
        addAll(extra)
        if (System.getenv("DETEKT_DEBUG") != null) add("--debug")
        // Trailing arguments go to the Kotlin compiler that detekt analyzes with.
        add("-Xreturn-value-checker=check")
        add("-Xmulti-platform")
        // detekt-cli does not load compiler plugins, so generated serializer() calls stay unresolved here.
    }
    // The Toolchain captures task output through System.out, which an inherited stream would bypass.
    val process = ProcessBuilder(command).redirectErrorStream(true).start()
    process.inputStream.bufferedReader().lineSequence().forEach(::println)
    return process.waitFor()
}
