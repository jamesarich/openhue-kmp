package io.openhue.codegen

import io.swagger.v3.oas.models.OpenAPI
import io.swagger.v3.parser.OpenAPIV3Parser
import io.swagger.v3.parser.core.models.ParseOptions
import java.nio.file.Path

object SpecLoader {
    /** Keeps `$ref`s and combinators unresolved so component names such as `On` and `Dimming` survive. */
    fun load(path: Path): OpenAPI {
        val options = ParseOptions().apply {
            isResolve = true
            isResolveFully = false
            isResolveCombinators = false
        }
        val result = OpenAPIV3Parser().readLocation(path.toString(), null, options)
        return result.openAPI ?: error("Could not parse $path: ${result.messages.orEmpty().joinToString()}")
    }
}
