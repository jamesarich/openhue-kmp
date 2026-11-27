package io.openhue.detekt

import org.jetbrains.amper.plugins.Classpath
import org.jetbrains.amper.plugins.CompilationArtifact
import org.jetbrains.amper.plugins.Configurable
import org.jetbrains.amper.plugins.ModuleSources
import java.nio.file.Path

@Configurable
interface Settings {
    /** Config file relative to the project root, layered on detekt's defaults. */
    val configPath: String get() = "config/detekt/detekt.yml"

    /** Directory relative to the project root holding `baseline-<module>.xml`. */
    val baselineDir: String get() = "config/detekt"

    /**
     * Jars of the local modules this module depends on. `module.compileClasspath` holds only external
     * dependencies, so without these, types from sibling modules do not resolve.
     */
    val localJars: List<CompilationArtifact> get() = emptyList()
}

@Configurable
interface DetektInputs {
    val sources: ModuleSources
    val moduleClasspath: Classpath
    val localJars: List<CompilationArtifact>
    val detektClasspath: Classpath
    val configFile: Path

    /** The module's `settings.jvm.release`, passed to detekt as `--jvm-target`. */
    val jvmTarget: Int?
}
