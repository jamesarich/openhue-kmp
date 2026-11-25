package io.openhue.codegen.plugin

import org.jetbrains.amper.plugins.Input
import org.jetbrains.amper.plugins.Output
import org.jetbrains.amper.plugins.TaskAction
import java.nio.file.Path
import java.util.Base64
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteRecursively
import kotlin.io.path.exists
import kotlin.io.path.isRegularFile
import kotlin.io.path.readBytes
import kotlin.io.path.relativeTo
import kotlin.io.path.walk
import kotlin.io.path.writeText

// Each literal stays well under the JVM's 65,535-byte constant limit. The chunks are joined at
// runtime (not with `+`), because the compiler folds concatenated constants back into one.
private const val CHUNK = 60_000

/**
 * Embeds every file under [testDataDir] as base64 behind `TestData.bytes(path)` / `TestData.text(path)`,
 * so tests can read them on targets without file access (the iOS simulator).
 */
@OptIn(ExperimentalPathApi::class)
@TaskAction
fun embedTestData(@Input(inferTaskDependency = false) testDataDir: Path, @Output outDir: Path) {
    outDir.deleteRecursively()
    val files = if (testDataDir.exists()) {
        testDataDir.walk().filter { it.isRegularFile() }.sortedBy { it.relativeTo(testDataDir).toString() }.toList()
    } else {
        emptyList()
    }
    val source = buildString {
        append("package io.openhue.kmp\n\n")
        append("import kotlin.io.encoding.Base64\n\n")
        append("internal object TestData {\n")
        files.forEachIndexed { i, f ->
            val encoded = Base64.getEncoder().encodeToString(f.readBytes())
            append("    private val f$i: ByteArray by lazy {\n        decode(\n")
            encoded.chunked(CHUNK).forEach { append("            \"").append(it).append("\",\n") }
            append("        )\n    }\n\n")
        }
        if (files.isEmpty()) {
            append("    fun bytes(path: String): ByteArray = throw IllegalArgumentException(\"no test data at \$path\")\n\n")
        } else {
            append("    fun bytes(path: String): ByteArray = when (path) {\n")
            files.forEachIndexed { i, f ->
                val key = f.relativeTo(testDataDir).toString().replace('\\', '/')
                append("        \"").append(key.escapeForKotlin()).append("\" -> f$i\n")
            }
            append("        else -> throw IllegalArgumentException(\"no test data at \$path\")\n")
            append("    }.copyOf()\n\n")
        }
        append("    fun text(path: String): String = bytes(path).decodeToString()\n\n")
        append("    private fun decode(vararg chunks: String): ByteArray = Base64.decode(chunks.joinToString(\"\"))\n")
        append("}\n")
    }
    val target = outDir.resolve("io/openhue/kmp/TestData.kt")
    target.parent.createDirectories()
    target.writeText(source)
}

private fun String.escapeForKotlin(): String =
    replace("\\", "\\\\").replace("\"", "\\\"").replace("$", "\\$")
