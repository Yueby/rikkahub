package me.rerere.rikkahub.ui.pages.setting

import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Play
import me.rerere.hugeicons.stroke.Delete01
import androidx.annotation.StringRes
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import me.rerere.rikkahub.R
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.richtext.CodeTextField
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupScope
import me.rerere.rikkahub.ui.components.ui.ConnectedChoiceButtons
import me.rerere.rikkahub.ui.components.ui.ConnectedChoiceLabel
import me.rerere.rikkahub.ui.components.ui.switchItem
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.ui.theme.JetbrainsMono
import me.rerere.rikkahub.utils.plus
import me.rerere.search.DoubaoSearchMode
import me.rerere.search.KimiSearchService
import me.rerere.search.SearchCommonOptions
import me.rerere.search.SearchResult
import me.rerere.search.SearchService
import me.rerere.search.SearchServiceOptions
import org.koin.androidx.compose.koinViewModel
import kotlin.uuid.Uuid

@Composable
fun SettingSearchDetailPage(
    serviceId: Uuid,
    vm: SettingVM = koinViewModel()
) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val nav = LocalNavController.current

    val service = settings.searchServices.find { it.id == serviceId } ?: return
    val serviceIndex = settings.searchServices.indexOf(service)
    var options by remember(service) { mutableStateOf(service) }

    fun save(updated: SearchServiceOptions) {
        options = updated
        val newServices = settings.searchServices.toMutableList()
        newServices[serviceIndex] = updated
        vm.updateSettings { it.copy(searchServices = newServices) }
    }

    Scaffold(
        topBar = {
            LargeFlexibleTopAppBar(
                title = {
                    Text(options.displayName)
                },
                navigationIcon = {
                    BackButton()
                },
                actions = {
                    if (settings.searchServices.size > 1) {
                        IconButton(
                            onClick = {
                                val newServices = settings.searchServices.toMutableList()
                                newServices.removeAt(serviceIndex)
                                vm.updateSettings { it.copy(searchServices = newServices) }
                                nav.popBackStack()
                            }
                        ) {
                            Icon(
                                imageVector = HugeIcons.Delete01,
                                contentDescription = stringResource(R.string.delete)
                            )
                        }
                    }
                },
                scrollBehavior = scrollBehavior,
                colors = CustomColors.topBarColors
            )
        },
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = CustomColors.topBarColors.containerColor
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .imePadding(),
            contentPadding = padding + PaddingValues(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item("config") {
                Column(
                    modifier = Modifier
                        .animateContentSize()
                        .fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    CardGroup(
                        modifier = Modifier.fillMaxWidth(),
                        title = {
                            Text(stringResource(R.string.setting_page_search_config))
                        },
                    ) {
                        searchServiceOptionItems(
                            options = options,
                            onUpdateOptions = { save(it) },
                        )
                    }

                    if (options !is SearchServiceOptions.BingLocalOptions) {
                        CompositionLocalProvider(
                            LocalContentColor provides MaterialTheme.colorScheme.onSurfaceVariant,
                        ) {
                            ProvideTextStyle(MaterialTheme.typography.bodySmall) {
                                SearchService.getService(options).Description()
                            }
                        }
                    }
                }
            }

            item("test") {
                SearchTestSection(
                    options = options,
                    commonOptions = settings.searchCommonOptions
                )
            }
        }
    }
}

private val TavilyDepthOptions = listOf("basic", "advanced")
private val StandardDepthOptions = listOf("standard", "deep")

private fun CardGroupScope.searchServiceOptionItems(
    options: SearchServiceOptions,
    onUpdateOptions: (SearchServiceOptions) -> Unit,
) {
    when (options) {
        is SearchServiceOptions.TavilyOptions -> tavilyItems(options, onUpdateOptions)
        is SearchServiceOptions.ExaOptions -> apiKeyItem(options.apiKey) {
            onUpdateOptions(options.copy(apiKey = it))
        }
        is SearchServiceOptions.ZhipuOptions -> apiKeyItem(options.apiKey) {
            onUpdateOptions(options.copy(apiKey = it))
        }
        is SearchServiceOptions.DoubaoOptions -> doubaoItems(options, onUpdateOptions)
        is SearchServiceOptions.SearXNGOptions -> searXNGItems(options, onUpdateOptions)
        is SearchServiceOptions.LinkUpOptions -> linkUpItems(options, onUpdateOptions)
        is SearchServiceOptions.BraveOptions -> apiKeyItem(options.apiKey) {
            onUpdateOptions(options.copy(apiKey = it))
        }
        is SearchServiceOptions.MetasoOptions -> apiKeyItem(options.apiKey) {
            onUpdateOptions(options.copy(apiKey = it))
        }
        is SearchServiceOptions.OllamaOptions -> apiKeyItem(options.apiKey) {
            onUpdateOptions(options.copy(apiKey = it))
        }
        is SearchServiceOptions.PerplexityOptions -> perplexityItems(options, onUpdateOptions)
        is SearchServiceOptions.BingLocalOptions -> formItem {
            CompositionLocalProvider(
                LocalContentColor provides MaterialTheme.colorScheme.onSurfaceVariant,
            ) {
                ProvideTextStyle(MaterialTheme.typography.bodyMedium) {
                    SearchService.getService(options).Description()
                }
            }
        }
        is SearchServiceOptions.FirecrawlOptions -> apiKeyItem(options.apiKey) {
            onUpdateOptions(options.copy(apiKey = it))
        }
        is SearchServiceOptions.JinaOptions -> jinaItems(options, onUpdateOptions)
        is SearchServiceOptions.BochaOptions -> bochaItems(options, onUpdateOptions)
        is SearchServiceOptions.RikkaHubOptions -> rikkaHubItems(options, onUpdateOptions)
        is SearchServiceOptions.GrokOptions -> grokItems(options, onUpdateOptions)
        is SearchServiceOptions.TinyfishOptions -> apiKeyItem(options.apiKey) {
            onUpdateOptions(options.copy(apiKey = it))
        }
        is SearchServiceOptions.SerperOptions -> apiKeyItem(options.apiKey) {
            onUpdateOptions(options.copy(apiKey = it))
        }
        is SearchServiceOptions.DeepSeekOptions -> apiKeyItem(options.apiKey) {
            onUpdateOptions(options.copy(apiKey = it))
        }
        is SearchServiceOptions.KimiOptions -> kimiItems(options, onUpdateOptions)
        is SearchServiceOptions.AnySearchOptions -> textFieldItem(
            label = R.string.search_detail_api_key,
            value = options.apiKey,
            onValueChange = { onUpdateOptions(options.copy(apiKey = it)) },
            supportingText = { Text(stringResource(R.string.ex_ext_optional)) },
        )
        is SearchServiceOptions.CustomJsOptions -> customJsItems(options, onUpdateOptions)
    }
}

@Composable
private fun SearchTestSection(
    options: SearchServiceOptions,
    commonOptions: SearchCommonOptions
) {
    var query by remember { mutableStateOf("") }
    var testing by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<Result<SearchResult>?>(null) }
    val scope = rememberCoroutineScope()
    val errorItemColors = ListItemDefaults.colors(
        containerColor = MaterialTheme.colorScheme.errorContainer,
    )

    CardGroup(
        modifier = Modifier
            .animateContentSize()
            .fillMaxWidth(),
        title = {
            Text(stringResource(R.string.setting_page_search_test))
        },
    ) {
        formItem {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.weight(1f),
                    placeholder = { Text(stringResource(R.string.setting_page_search_test_query_hint)) },
                    singleLine = true,
                )

                FilledTonalIconButton(
                    onClick = {
                        if (query.isNotBlank() && !testing) {
                            testing = true
                            result = null
                            scope.launch {
                                val service = SearchService.getService(options)
                                val params = JsonObject(
                                    mapOf("query" to JsonPrimitive(query))
                                )
                                result = service.search(params, commonOptions, options)
                                testing = false
                            }
                        }
                    },
                    enabled = query.isNotBlank() && !testing,
                    shapes = IconButtonDefaults.shapes(),
                ) {
                    if (testing) {
                        CircularWavyProgressIndicator(modifier = Modifier.size(20.dp))
                    } else {
                        Icon(
                            imageVector = HugeIcons.Play,
                            contentDescription = stringResource(R.string.setting_page_search_test_run),
                        )
                    }
                }
            }
        }

        result?.fold(
            onSuccess = { searchResult ->
                searchResult.answer?.let { answer ->
                    formItem {
                        Text(
                            text = answer,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                searchResult.items.forEachIndexed { index, item ->
                    formItem {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = "${index + 1}. ${item.title}",
                                style = MaterialTheme.typography.titleSmallEmphasized,
                            )
                            Text(
                                text = item.url,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Text(
                                text = item.text.take(200),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            },
            onFailure = { error ->
                item(
                    colors = errorItemColors,
                    headlineContent = {
                        Text(
                            text = error.message ?: stringResource(R.string.search_detail_unknown_error),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                    },
                )
            },
        )
    }
}

private fun CardGroupScope.textFieldItem(
    @StringRes label: Int,
    value: String,
    onValueChange: (String) -> Unit,
    minLines: Int = 1,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    placeholder: (@Composable () -> Unit)? = null,
    supportingText: (@Composable () -> Unit)? = null,
) = formItem(
    headlineContent = { Text(stringResource(label)) },
) {
    OutlinedTextField(
        shape = MaterialTheme.shapes.medium,
        value = value,
        onValueChange = onValueChange,
        modifier = Modifier.fillMaxWidth(),
        minLines = minLines,
        keyboardOptions = keyboardOptions,
        placeholder = placeholder,
        supportingText = supportingText,
    )
}

private fun CardGroupScope.apiKeyItem(
    value: String,
    onValueChange: (String) -> Unit,
) = textFieldItem(
    label = R.string.search_detail_api_key,
    value = value,
    onValueChange = onValueChange,
)

private fun <T> CardGroupScope.choiceItem(
    headlineContent: @Composable () -> Unit,
    options: List<T>,
    selected: T,
    onSelect: (T) -> Unit,
    optionLabel: @Composable (T) -> String,
) = formItem(
    headlineContent = headlineContent,
) {
    ConnectedChoiceButtons(
        options = options,
        selected = selected,
        onSelect = onSelect,
    ) { option, isSelected ->
        ConnectedChoiceLabel(
            text = optionLabel(option),
            selected = isSelected,
        )
    }
}

private fun CardGroupScope.depthChoiceItem(
    options: List<String>,
    selected: String,
    onSelect: (String) -> Unit,
) = choiceItem(
    headlineContent = { Text(stringResource(R.string.search_detail_depth)) },
    options = options,
    selected = selected,
    onSelect = onSelect,
    optionLabel = { depth -> depth.replaceFirstChar { it.uppercase() } },
)

private fun CardGroupScope.tavilyItems(
    options: SearchServiceOptions.TavilyOptions,
    onUpdateOptions: (SearchServiceOptions.TavilyOptions) -> Unit,
) {
    apiKeyItem(options.apiKey) {
        onUpdateOptions(options.copy(apiKey = it))
    }

    depthChoiceItem(
        options = TavilyDepthOptions,
        selected = options.depth,
        onSelect = { onUpdateOptions(options.copy(depth = it)) },
    )

    switchItem(
        checked = options.includeAnswer,
        onCheckedChange = { checked ->
            onUpdateOptions(options.copy(includeAnswer = checked))
        },
        headlineContent = { Text("Include Answer") },
        supportingContent = {
            Text("Let Tavily generate an answer summary alongside the search results")
        },
    )
}

private fun CardGroupScope.doubaoItems(
    options: SearchServiceOptions.DoubaoOptions,
    onUpdateOptions: (SearchServiceOptions.DoubaoOptions) -> Unit,
) {
    apiKeyItem(options.apiKey) {
        onUpdateOptions(options.copy(apiKey = it))
    }

    choiceItem(
        headlineContent = { Text("Mode") },
        options = DoubaoSearchMode.entries,
        selected = options.mode,
        onSelect = { onUpdateOptions(options.copy(mode = it)) },
        optionLabel = { mode -> mode.name.lowercase().replaceFirstChar(Char::uppercase) },
    )
}

private fun CardGroupScope.searXNGItems(
    options: SearchServiceOptions.SearXNGOptions,
    onUpdateOptions: (SearchServiceOptions.SearXNGOptions) -> Unit,
) {
    textFieldItem(
        label = R.string.search_detail_api_url,
        value = options.url,
        onValueChange = { onUpdateOptions(options.copy(url = it)) },
    )
    textFieldItem(
        label = R.string.search_detail_engines,
        value = options.engines,
        onValueChange = { onUpdateOptions(options.copy(engines = it)) },
    )
    textFieldItem(
        label = R.string.search_detail_language,
        value = options.language,
        onValueChange = { onUpdateOptions(options.copy(language = it)) },
    )
    textFieldItem(
        label = R.string.search_detail_username,
        value = options.username,
        onValueChange = { onUpdateOptions(options.copy(username = it)) },
    )
    textFieldItem(
        label = R.string.search_detail_password,
        value = options.password,
        onValueChange = { onUpdateOptions(options.copy(password = it)) },
    )
}

private fun CardGroupScope.linkUpItems(
    options: SearchServiceOptions.LinkUpOptions,
    onUpdateOptions: (SearchServiceOptions.LinkUpOptions) -> Unit,
) {
    apiKeyItem(options.apiKey) {
        onUpdateOptions(options.copy(apiKey = it))
    }

    depthChoiceItem(
        options = StandardDepthOptions,
        selected = options.depth,
        onSelect = { onUpdateOptions(options.copy(depth = it)) },
    )
}

private fun CardGroupScope.kimiItems(
    options: SearchServiceOptions.KimiOptions,
    onUpdateOptions: (SearchServiceOptions.KimiOptions) -> Unit,
) {
    apiKeyItem(options.apiKey) {
        onUpdateOptions(options.copy(apiKey = it))
    }

    textFieldItem(
        label = R.string.search_detail_api_url,
        value = options.baseUrl,
        onValueChange = { onUpdateOptions(options.copy(baseUrl = it.trim())) },
        placeholder = { Text(KimiSearchService.DEFAULT_BASE_URL) },
        supportingText = {
            Text("${KimiSearchService.DEFAULT_BASE_URL} / ${KimiSearchService.GLOBAL_BASE_URL}")
        },
    )
}

private fun CardGroupScope.perplexityItems(
    options: SearchServiceOptions.PerplexityOptions,
    onUpdateOptions: (SearchServiceOptions.PerplexityOptions) -> Unit,
) {
    apiKeyItem(options.apiKey) {
        onUpdateOptions(options.copy(apiKey = it))
    }

    textFieldItem(
        label = R.string.search_detail_max_tokens,
        value = options.maxTokens?.takeIf { it > 0 }?.toString() ?: "",
        onValueChange = { value ->
            onUpdateOptions(options.copy(maxTokens = value.toIntOrNull()))
        },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
    )

    textFieldItem(
        label = R.string.search_detail_max_tokens_per_page,
        value = options.maxTokensPerPage?.takeIf { it > 0 }?.toString() ?: "",
        onValueChange = { value ->
            onUpdateOptions(options.copy(maxTokensPerPage = value.toIntOrNull()))
        },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
    )
}

private fun CardGroupScope.jinaItems(
    options: SearchServiceOptions.JinaOptions,
    onUpdateOptions: (SearchServiceOptions.JinaOptions) -> Unit,
) {
    apiKeyItem(options.apiKey) {
        onUpdateOptions(options.copy(apiKey = it))
    }

    textFieldItem(
        label = R.string.search_detail_search_url,
        value = options.searchUrl,
        onValueChange = { onUpdateOptions(options.copy(searchUrl = it.trim())) },
        placeholder = { Text("https://s.jina.ai/") },
    )

    textFieldItem(
        label = R.string.search_detail_scrape_url,
        value = options.scrapeUrl,
        onValueChange = { onUpdateOptions(options.copy(scrapeUrl = it.trim())) },
        placeholder = { Text("https://r.jina.ai/") },
    )
}

private fun CardGroupScope.bochaItems(
    options: SearchServiceOptions.BochaOptions,
    onUpdateOptions: (SearchServiceOptions.BochaOptions) -> Unit,
) {
    apiKeyItem(options.apiKey) {
        onUpdateOptions(options.copy(apiKey = it))
    }

    switchItem(
        checked = options.summary,
        onCheckedChange = { checked ->
            onUpdateOptions(options.copy(summary = checked))
        },
        headlineContent = { Text(stringResource(R.string.search_detail_summary)) },
        supportingContent = { Text(stringResource(R.string.search_detail_summary_desc)) },
    )
}

private fun CardGroupScope.rikkaHubItems(
    options: SearchServiceOptions.RikkaHubOptions,
    onUpdateOptions: (SearchServiceOptions.RikkaHubOptions) -> Unit,
) {
    apiKeyItem(options.apiKey) {
        onUpdateOptions(options.copy(apiKey = it))
    }

    depthChoiceItem(
        options = StandardDepthOptions,
        selected = options.depth,
        onSelect = { onUpdateOptions(options.copy(depth = it)) },
    )
}

private fun CardGroupScope.grokItems(
    options: SearchServiceOptions.GrokOptions,
    onUpdateOptions: (SearchServiceOptions.GrokOptions) -> Unit,
) {
    apiKeyItem(options.apiKey) {
        onUpdateOptions(options.copy(apiKey = it))
    }

    textFieldItem(
        label = R.string.search_detail_model,
        value = options.model,
        onValueChange = { onUpdateOptions(options.copy(model = it)) },
    )

    textFieldItem(
        label = R.string.search_detail_custom_url,
        value = options.customUrl,
        onValueChange = { onUpdateOptions(options.copy(customUrl = it)) },
    )

    textFieldItem(
        label = R.string.search_detail_system_prompt,
        value = options.systemPrompt,
        onValueChange = { onUpdateOptions(options.copy(systemPrompt = it)) },
        minLines = 3,
    )
}

private fun CardGroupScope.customJsItems(
    options: SearchServiceOptions.CustomJsOptions,
    onUpdateOptions: (SearchServiceOptions.CustomJsOptions) -> Unit,
) {
    textFieldItem(
        label = R.string.search_detail_name,
        value = options.name,
        onValueChange = { onUpdateOptions(options.copy(name = it)) },
        placeholder = { Text(stringResource(R.string.search_detail_custom_search_placeholder)) },
    )

    formItem(
        headlineContent = { Text(stringResource(R.string.search_detail_search_script)) },
    ) {
        CodeTextField(
            value = options.searchScript,
            onValueChange = { onUpdateOptions(options.copy(searchScript = it)) },
            language = "javascript",
            modifier = Modifier.fillMaxWidth(),
            lineLimits = TextFieldLineLimits.MultiLine(minHeightInLines = 8, maxHeightInLines = 20),
            textStyle = MaterialTheme.typography.bodySmall,
        )
    }

    formItem(
        headlineContent = { Text(stringResource(R.string.search_detail_scrape_script)) },
        supportingContent = { Text(stringResource(R.string.search_detail_scrape_script_desc)) },
    ) {
        CodeTextField(
            value = options.scrapeScript,
            onValueChange = { onUpdateOptions(options.copy(scrapeScript = it)) },
            language = "javascript",
            modifier = Modifier.fillMaxWidth(),
            lineLimits = TextFieldLineLimits.MultiLine(minHeightInLines = 4, maxHeightInLines = 20),
            placeholder = {
                Text(
                    text = SearchServiceOptions.CustomJsOptions.DEFAULT_SCRAPE_SCRIPT.trimIndent(),
                    style = MaterialTheme.typography.bodySmall.merge(fontFamily = JetbrainsMono),
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                )
            },
            textStyle = MaterialTheme.typography.bodySmall,
        )
    }
}
