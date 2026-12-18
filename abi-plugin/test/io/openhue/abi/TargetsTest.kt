package io.openhue.abi

import java.nio.file.Files
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals

class TargetsTest {
    // Regression: on macOS a baseline target with no built klib was silently skipped, so the check passed (or the
    // dump dropped that target) instead of failing.
    @Test
    fun macOsReportsBaselineTargetsThatWereNotBuilt() {
        assertEquals(
            setOf("iosArm64"),
            missingKlibTargets(true, setOf("iosArm64", "macosArm64"), setOf("macosArm64")),
        )
    }

    // Regression: off macOS the Apple klibs are never built, so refusing there would break every Linux CI run.
    @Test
    fun otherHostsNeverReportMissingTargets() {
        assertEquals(emptySet(), missingKlibTargets(false, setOf("iosArm64", "macosArm64"), emptySet()))
    }

    // Header format comes from the committed openhue/api/openhue.klib.api dump.
    @Test
    fun readsTargetsFromTheDumpHeader() {
        val dump = Files.createTempFile("x", ".klib.api")
        dump.writeText("// Klib ABI Dump\n// Targets: [iosArm64, iosSimulatorArm64, macosArm64]\n// Rendering settings:\n")
        assertEquals(setOf("iosArm64", "iosSimulatorArm64", "macosArm64"), baselineTargets(dump))
    }

    // Regression: baseline names are camelCase while task directories use konan snake_case; a mismatch would report
    // every target missing on macOS.
    @Test
    fun konanNamesMapToDumpNames() {
        assertEquals("iosSimulatorArm64", konanToDumpName("ios_simulator_arm64"))
        assertEquals("macosArm64", konanToDumpName("macos_arm64"))
    }
}
