package me.rerere.rikkahub.ui.pages.assistant.detail

import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Delete01
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import me.rerere.ai.provider.CustomBody
import me.rerere.ai.provider.CustomHeader
import me.rerere.rikkahub.R
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.richtext.CodeTextField
import me.rerere.ui.components.SelectTextField

private val jsonLenient = Json {
    ignoreUnknownKeys = true
    isLenient = true
    prettyPrint = true
}

private val COMMON_HEADER_NAMES = listOf(
    "User-Agent",
    "HTTP-Referer",
    "X-Title",
    "Referer",
    "Origin",
    "Accept-Language",
    "Cookie",
    "anthropic-beta",
    "OpenAI-Organization",
    "OpenAI-Project",
)

// 按已输入内容过滤常用请求头，没有匹配(或已完整输入)时展示全部
private fun commonHeaderNames(input: String): List<String> {
    val keyword = input.trim()
    val matched = COMMON_HEADER_NAMES.filter {
        it.contains(keyword, ignoreCase = true) && !it.equals(keyword, ignoreCase = true)
    }
    return matched.ifEmpty { COMMON_HEADER_NAMES }
}

@Composable
fun CustomHeaders(headers: List<CustomHeader>, onUpdate: (List<CustomHeader>) -> Unit) {
    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        SectionHeader(
            title = stringResource(R.string.assistant_page_custom_headers),
            action = {
                SectionAddButton(
                    onClick = {
                        val updatedHeaders = headers.toMutableList()
                        updatedHeaders.add(CustomHeader("", ""))
                        onUpdate(updatedHeaders)
                    },
                    contentDescription = stringResource(R.string.assistant_page_add_header),
                )
            },
        )

        CardGroup {
            headers.forEachIndexed { index, header ->
                formItem {
                    var headerName by remember(header.name) { mutableStateOf(header.name) }
                    var headerValue by remember(header.value) { mutableStateOf(header.value) }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            val updateHeaderName = { name: String ->
                                headerName = name
                                val updatedHeaders = headers.toMutableList()
                                updatedHeaders[index] = updatedHeaders[index].copy(name = name.trim())
                                onUpdate(updatedHeaders)
                            }
                            SelectTextField(
                                value = headerName,
                                options = commonHeaderNames(headerName),
                                onValueChange = updateHeaderName,
                                onOptionSelected = updateHeaderName,
                                label = { Text(stringResource(R.string.assistant_page_header_name)) },
                                modifier = Modifier.fillMaxWidth()
                            )
                            OutlinedTextField(
                                shape = MaterialTheme.shapes.medium,
                                value = headerValue,
                                onValueChange = {
                                    headerValue = it
                                    val updatedHeaders = headers.toMutableList()
                                    updatedHeaders[index] =
                                        updatedHeaders[index].copy(value = it.trim())
                                    onUpdate(updatedHeaders)
                                },
                                label = { Text(stringResource(R.string.assistant_page_header_value)) },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        IconButton(onClick = {
                            val updatedHeaders = headers.toMutableList()
                            updatedHeaders.removeAt(index)
                            onUpdate(updatedHeaders)
                        }) {
                            Icon(
                                HugeIcons.Delete01,
                                contentDescription = stringResource(R.string.assistant_page_delete_header)
                            )
                        }
                    }
                }
            }
        }
    }
}

internal class CustomBodyDrafts {
    data class Draft(val text: String, val value: JsonElement, val error: String? = null)

    private val edits = mutableStateMapOf<Int, Draft>()
    val hasErrors get() = edits.values.any { it.error != null }

    fun get(index: Int, value: JsonElement): Draft? = edits[index]?.takeIf { it.value == value }

    fun edit(index: Int, value: JsonElement, text: String): JsonElement? {
        val parsed = try {
            jsonLenient.parseToJsonElement(text)
        } catch (e: IllegalArgumentException) {
            edits[index] = Draft(text, value, e.message.orEmpty().take(100))
            return null
        }
        edits[index] = Draft(text, parsed)
        return parsed
    }

    fun removeAt(index: Int) {
        // 请求体按位置编辑，删除时后面的草稿也要随行前移，即使两行的值相同。
        edits.remove(index)
        edits.keys.filter { it > index }.sorted().forEach { key ->
            edits[key - 1] = checkNotNull(edits.remove(key))
        }
    }
}

@Composable
internal fun CustomBodies(
    customBodies: List<CustomBody>,
    drafts: CustomBodyDrafts = remember { CustomBodyDrafts() },
    onUpdate: (List<CustomBody>) -> Unit,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        SectionHeader(
            title = stringResource(R.string.assistant_page_custom_bodies),
            action = {
                SectionAddButton(
                    onClick = {
                        val updatedBodies = customBodies.toMutableList()
                        updatedBodies.add(CustomBody("", JsonPrimitive("")))
                        onUpdate(updatedBodies)
                    },
                    contentDescription = stringResource(R.string.assistant_page_add_body),
                )
            },
        )

        CardGroup {
            customBodies.forEachIndexed { index, body ->
                formItem {
                    var bodyKey by remember(body.key) { mutableStateOf(body.key) }
                    val draft = drafts.get(index, body.value)
                    val bodyValueString = draft?.text ?: remember(body.value) {
                        jsonLenient.encodeToString(JsonElement.serializer(), body.value)
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedTextField(
                                shape = MaterialTheme.shapes.medium,
                                value = bodyKey,
                                onValueChange = {
                                    bodyKey = it
                                    val updatedBodies = customBodies.toMutableList()
                                    updatedBodies[index] = updatedBodies[index].copy(key = it.trim())
                                    onUpdate(updatedBodies)
                                },
                                label = { Text(stringResource(R.string.assistant_page_body_key)) },
                                modifier = Modifier.fillMaxWidth()
                            )
                            CodeTextField(
                                value = bodyValueString,
                                onValueChange = { newString ->
                                    drafts.edit(index, body.value, newString)?.let { newJsonValue ->
                                        val updatedBodies = customBodies.toMutableList()
                                        updatedBodies[index] =
                                            updatedBodies[index].copy(value = newJsonValue)
                                        onUpdate(updatedBodies)
                                    }
                                },
                                label = { Text(stringResource(R.string.assistant_page_body_value)) },
                                modifier = Modifier.fillMaxWidth(),
                                isError = draft?.error != null,
                                supportingText = {
                                    draft?.error?.let {
                                        Text(stringResource(R.string.assistant_page_invalid_json, it))
                                    }
                                },
                                language = "json",
                                lineLimits = TextFieldLineLimits.MultiLine(
                                    minHeightInLines = 3,
                                    maxHeightInLines = 5,
                                ),
                            )
                        }
                        IconButton(onClick = {
                            val updatedBodies = customBodies.toMutableList()
                            updatedBodies.removeAt(index)
                            drafts.removeAt(index)
                            onUpdate(updatedBodies)
                        }) {
                            Icon(
                                HugeIcons.Delete01,
                                contentDescription = stringResource(R.string.assistant_page_delete_body)
                            )
                        }
                    }
                }
            }
        }
    }
}
