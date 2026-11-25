package io.openhue.docs

import org.jetbrains.amper.plugins.CompilationArtifact
import org.jetbrains.amper.plugins.Configurable

@Configurable
interface Settings {
    /** Markdown with the module and package docs, relative to the module root. */
    val moduleDocs: String?

    /**
     * Dokka source sets, one per source directory. When empty, the module's JVM sources form one `jvm` source set.
     */
    val sourceSets: List<SourceSet> get() = emptyList()

    /** Jars of the local modules this module depends on, so their types resolve and render. */
    val localJars: List<CompilationArtifact> get() = emptyList()

    /** Repository URL that source links point into, at the `main` branch. */
    val repositoryUrl: String?
}

@Configurable
interface SourceSet {
    val name: String

    /** Dokka analysis platform: `common`, `jvm`, `androidJvm` or `native`. */
    val platform: String

    /** Source directory relative to the module root. */
    val directory: String

    /** Names of the source sets this one refines. */
    val dependsOn: List<String> get() = emptyList()
}
