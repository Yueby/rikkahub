package me.rerere.ui.components

import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldColors
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateSetOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType

// 每个表单单独持有，只有无法写入数值配置的输入才需要额外的退出保护。
class NumberInputDrafts {
    internal val invalidFields = mutableStateSetOf<NumberInputField<*>>()
    val hasErrors get() = invalidFields.isNotEmpty()
}

val LocalNumberInputDrafts = staticCompositionLocalOf<NumberInputDrafts?> { null }

internal class NumberInputField<T : Number>(private val value: T, private val drafts: NumberInputDrafts?) {
    var text by mutableStateOf(value.toString())
        private set
    val isError get() = drafts?.invalidFields?.contains(this) ?: !text.isValidNumberInput()

    fun edit(input: String, isAllowed: (T) -> Boolean): T? {
        text = input
        val parsed = input.parseNumber(value)?.takeIf(isAllowed)
        if (parsed == null) {
            drafts?.invalidFields?.add(this)
        } else {
            drafts?.invalidFields?.remove(this)
        }
        return parsed
    }

    fun dispose() {
        drafts?.invalidFields?.remove(this)
    }
}

@Composable
fun <T : Number> OutlinedNumberInput(
    value: T,
    onValueChange: (T) -> Unit,
    modifier: Modifier = Modifier,
    label: String = "",
    colors: TextFieldColors = OutlinedTextFieldDefaults.colors(),
    isAllowed: (T) -> Boolean = { true },
) {
    val drafts = LocalNumberInputDrafts.current
    val field = remember(drafts, value) { NumberInputField(value, drafts) }
    if (drafts != null) {
        DisposableEffect(field) {
            onDispose { field.dispose() }
        }
    }
    OutlinedTextField(
        shape = MaterialTheme.shapes.medium,
        modifier = modifier,
        value = field.text,
        onValueChange = { field.edit(it, isAllowed)?.let(onValueChange) },
        label = { Text(label) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        isError = field.isError,
        colors = colors
    )
}

@Suppress("UNCHECKED_CAST")
private fun <T : Number> String.parseNumber(value: T): T? {
    if (!isValidNumberInput()) return null
    return when (value) {
        is Int -> toIntOrNull()
        is Float -> toFloatOrNull()
        is Double -> toDoubleOrNull()
        else -> null
    } as T?
}

@Composable
fun <T : Number> NumberInput(
    value: T,
    onValueChange: (T) -> Unit,
    modifier: Modifier = Modifier,
    label: String = "",
    colors: TextFieldColors = TextFieldDefaults.colors()
) {
    var textFieldValue by remember(value) { mutableStateOf(value.toString()) }
    TextField(
        modifier = modifier,
        value = textFieldValue,
        onValueChange = { newValue ->
            textFieldValue = newValue
            if (textFieldValue.isValidNumberInput()) {
                try {
                    @Suppress("UNCHECKED_CAST")
                    val newVal = when (value) {
                        is Int -> newValue.toInt() as T
                        is Float -> newValue.toFloat() as T
                        is Double -> newValue.toDouble() as T
                        else -> throw IllegalArgumentException("Unsupported number type")
                    }
                    onValueChange(newVal)
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }
        },
        label = { Text(label) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        isError = !textFieldValue.isValidNumberInput(),
        colors = colors
    )
}

private val NumberRegex = Regex("^[+-]?\\d+(\\.\\d+)?$")
private fun String.isValidNumberInput() = this.isNotEmpty() && NumberRegex.matches(this)
