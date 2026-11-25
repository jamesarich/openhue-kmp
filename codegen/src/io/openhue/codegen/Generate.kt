package io.openhue.codegen

import io.openhue.codegen.emit.EndpointEmitter
import io.openhue.codegen.emit.ModelEmitter
import io.openhue.codegen.emit.ResourceEmitter
import io.openhue.codegen.emit.ResourceTypesEmitter
import java.nio.file.Path

object Generate {
    /**
     * Writes every generated file for [spec] under [outDir], laid out by package: models and `HueResource` in
     * [modelPackage], endpoints in [apiPackage].
     */
    fun run(spec: Path, overrides: Path, outDir: Path, modelPackage: String, apiPackage: String) {
        val ir = IrBuilder(SpecLoader.load(spec), NamingOverrides.load(overrides)).build()
        val models = ResourceEmitter(modelPackage).emit(ir, ModelEmitter(modelPackage).emit(ir))
        val endpoints = EndpointEmitter(modelPackage, apiPackage).emit(ir)
        val resourceTypes = ResourceTypesEmitter(modelPackage, apiPackage).emit(ir)
        (models + endpoints + resourceTypes).forEach { it.writeTo(outDir) }
    }
}
