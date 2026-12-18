package io.openhue.abi

import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.useLines

private const val TARGETS_PREFIX = "// Targets: ["

/** Converts a Kotlin/Native target name (`ios_arm64`) to the camelCase form klib dumps print (`iosArm64`). */
internal fun konanToDumpName(konan: String): String =
    konan.split('_').mapIndexed { i, part -> if (i == 0) part else part.replaceFirstChar(Char::uppercase) }
        .joinToString("")

/** The targets a committed klib dump covers, from its `// Targets: [a, b]` header; empty when there is no dump. */
internal fun baselineTargets(klibDump: Path): Set<String> {
    if (!klibDump.exists()) return emptySet()
    val header = klibDump.useLines { lines -> lines.firstOrNull { it.startsWith(TARGETS_PREFIX) } } ?: return emptySet()
    return header.removePrefix(TARGETS_PREFIX).substringBefore(']').split(',').map(String::trim)
        .filter(String::isNotEmpty).toSet()
}

/**
 * The baseline targets that this build has no klib for, or none when [isMacOs] is false: only a Mac builds the Apple
 * targets, so elsewhere the klib half is skipped rather than compared.
 */
internal fun missingKlibTargets(isMacOs: Boolean, baseline: Set<String>, built: Set<String>): Set<String> =
    if (isMacOs) baseline - built else emptySet()
