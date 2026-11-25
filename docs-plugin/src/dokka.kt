package io.openhue.docs

import org.jetbrains.amper.plugins.Classpath
import org.jetbrains.amper.plugins.ExecutionAvoidance
import org.jetbrains.amper.plugins.Input
import org.jetbrains.amper.plugins.ModuleSources
import org.jetbrains.amper.plugins.Output
import org.jetbrains.amper.plugins.TaskAction
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteRecursively
import kotlin.io.path.isDirectory
import kotlin.io.path.name
import kotlin.io.path.pathString
import kotlin.io.path.relativeTo
import kotlin.io.path.writeText

/** Renders the module's API docs as HTML with the Dokka CLI and its K2 analysis. */
@OptIn(ExperimentalPathApi::class)
@TaskAction(executionAvoidance = ExecutionAvoidance.Disabled)
fun dokka(
    moduleName: String,
    moduleDir: String,
    projectDir: String,
    @Input settings: Settings,
    @Input jvmSources: ModuleSources,
    @Input moduleClasspath: Classpath,
    @Input dokkaCli: Classpath,
    @Input dokkaPlugins: Classpath,
    @Output outputDir: Path,
    @Output workDir: Path,
) {
    val moduleRoot = Path.of(moduleDir)
    val projectRoot = Path.of(projectDir)
    val classpath = moduleClasspath.resolvedFiles + settings.localJars.map { it.artifact }
    val includes = listOfNotNull(settings.moduleDocs?.let { moduleRoot.resolve(it) })
    val declared = settings.sourceSets.map {
        DokkaSourceSet(it.name, it.platform, listOf(moduleRoot.resolve(it.directory)), it.dependsOn)
    }
    val sourceSets = declared.ifEmpty { listOf(DokkaSourceSet("jvm", "jvm", jvmSources.sourceDirectories)) }
        .map { it.copy(roots = it.roots.filter { root -> root.isDirectory() }) }
        .filter { it.roots.isNotEmpty() }
    check(sourceSets.isNotEmpty()) { "docs: $moduleName has no sources" }

    val sourceLink = settings.repositoryUrl?.let { "$it/blob/main/${moduleRoot.relativeTo(projectRoot)}" }
    val json = Json.obj(
        "moduleName" to moduleName,
        "outputDir" to outputDir.pathString,
        "pluginsClasspath" to dokkaPlugins.resolvedFiles.map { it.pathString },
        "sourceSets" to sourceSets.map { set ->
            Json.obj(
                "sourceSetID" to sourceSetId(moduleName, set.name),
                "displayName" to set.name,
                "analysisPlatform" to set.platform,
                "sourceRoots" to set.roots.map { it.pathString },
                // Native source sets resolve against klibs, which a JVM classpath cannot provide.
                "classpath" to if (set.platform == "native") emptyList() else classpath.map { it.pathString },
                "dependentSourceSets" to set.dependsOn.map { sourceSetId(moduleName, it) },
                "includes" to includes.map { it.pathString },
                // Must match the Kotlin language level and settings.jvm.release in common.module-template.yaml.
                "languageVersion" to "2.5",
                "apiVersion" to "2.5",
                "jdkVersion" to 17,
                "sourceLinks" to listOfNotNull(
                    sourceLink?.let { url ->
                        set.roots.map { root ->
                            Json.obj(
                                "localDirectory" to root.pathString,
                                "remoteUrl" to "$url/${root.relativeTo(moduleRoot)}",
                                "remoteLineSuffix" to "#L",
                            )
                        }
                    },
                ).flatten(),
            )
        },
    )

    outputDir.deleteRecursively()
    outputDir.createDirectories()
    workDir.createDirectories()
    val config = workDir.resolve("dokka-configuration.json")
    config.writeText(json.text)

    val cli = dokkaCli.resolvedFiles.single { it.name.startsWith("dokka-cli") }
    val command = listOf(
        ProcessHandle.current().info().command().orElse("java"),
        "-jar",
        cli.pathString,
        config.pathString,
    )
    // The Toolchain captures task output through System.out, which an inherited stream would bypass.
    val process = ProcessBuilder(command).redirectErrorStream(true).start()
    process.inputStream.bufferedReader().lineSequence().forEach(::println)
    val exit = process.waitFor()
    check(exit == 0) { "docs: Dokka failed (exit $exit), see above" }
    println("docs: ${sourceSets.joinToString { it.name }} -> $outputDir")
}

private data class DokkaSourceSet(
    val name: String,
    val platform: String,
    val roots: List<Path>,
    val dependsOn: List<String> = emptyList(),
)

private fun sourceSetId(scope: String, name: String): RawJson =
    Json.obj("scopeId" to scope, "sourceSetName" to name)

/** Just enough JSON writing for the Dokka configuration, without a serialization runtime in the plugin. */
private object Json {
    fun obj(vararg entries: Pair<String, Any?>): RawJson = RawJson(
        entries.joinToString(",", "{", "}") { (key, value) -> "${string(key)}:${value(value)}" },
    )

    private fun value(value: Any?): String = when (value) {
        null -> "null"
        is RawJson -> value.text
        is String -> string(value)
        is Number, is Boolean -> value.toString()
        is List<*> -> value.joinToString(",", "[", "]") { value(it) }
        else -> error("unsupported JSON value: $value")
    }

    private fun string(text: String): String = buildString {
        append('"')
        for (c in text) {
            when {
                c == '"' -> append("\\\"")
                c == '\\' -> append("\\\\")
                c < ' ' -> append("\\u").append(c.code.toString(16).padStart(4, '0'))
                else -> append(c)
            }
        }
        append('"')
    }
}

private class RawJson(val text: String)
