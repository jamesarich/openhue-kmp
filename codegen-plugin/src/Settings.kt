package io.openhue.codegen.plugin

import org.jetbrains.amper.plugins.Configurable

@Configurable
interface Settings {
    /** Spec path relative to the module root. */
    val specPath: String get() = "../spec/openhue.yaml"

    /** Naming overrides path relative to the module root. */
    val overridesPath: String get() = "../codegen/naming-overrides.yaml"

    /** Directory under the module root holding committed generated sources. */
    val committedDir: String get() = "src/generated"

    val modelPackage: String get() = "io.openhue.kmp.model"

    val apiPackage: String get() = "io.openhue.kmp.api"
}
