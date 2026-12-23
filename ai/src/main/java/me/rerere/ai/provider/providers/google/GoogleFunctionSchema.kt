package me.rerere.ai.provider.providers.google

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject

private val unsupportedSchemaKeywords = setOf(
    "additionalProperties",
    "const",
    "deprecated",
    "enum",
    "exclusiveMaximum",
    "exclusiveMinimum",
    "format",
    "propertyNames",
)

internal fun JsonElement.toGoogleFunctionSchema(): JsonElement = when (this) {
    is JsonObject -> buildJsonObject {
        for ((keyword, value) in this@toGoogleFunctionSchema) {
            if (keyword in unsupportedSchemaKeywords) continue
            put(
                keyword,
                when (keyword) {
                    "properties", "patternProperties", "dependentSchemas", "definitions", "\$defs" ->
                        if (value is JsonObject) {
                            JsonObject(value.mapValues { (_, schema) ->
                                schema.toGoogleFunctionSchema()
                            })
                        } else {
                            value
                        }

                    "items", "prefixItems", "additionalItems", "contains", "anyOf", "oneOf", "allOf",
                    "not", "if", "then", "else", "unevaluatedItems", "unevaluatedProperties" ->
                        value.toGoogleFunctionSchema()

                    else -> value
                }
            )
        }
    }

    is JsonArray -> JsonArray(map { it.toGoogleFunctionSchema() })
    else -> this
}
