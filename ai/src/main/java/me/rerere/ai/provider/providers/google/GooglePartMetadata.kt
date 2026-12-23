package me.rerere.ai.provider.providers.google

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import me.rerere.ai.ui.UIMessagePart

internal const val GOOGLE_RESPONSE_ID = "google_response_id"
internal const val GOOGLE_PART_INDEX = "google_part_index"

internal val UIMessagePart.googleResponseId: String?
    get() = (metadata?.get(GOOGLE_RESPONSE_ID) as? JsonPrimitive)?.contentOrNull

internal val UIMessagePart.googlePartIndex: Int?
    get() = (metadata?.get(GOOGLE_PART_INDEX) as? JsonPrimitive)?.intOrNull

internal fun JsonObject?.withGooglePartPosition(responseId: String, partIndex: Int): JsonObject =
    JsonObject(
        orEmpty() + (GOOGLE_RESPONSE_ID to JsonPrimitive(responseId)) +
            (GOOGLE_PART_INDEX to JsonPrimitive(partIndex))
    )

internal val JsonObject?.hasGoogleThoughtSignature: Boolean
    get() = this?.containsKey("thoughtSignature") == true
