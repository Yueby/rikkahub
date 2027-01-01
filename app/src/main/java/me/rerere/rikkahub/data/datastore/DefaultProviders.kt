package me.rerere.rikkahub.data.datastore

import androidx.compose.ui.res.stringResource
import me.rerere.ai.provider.Modality
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ModelAbility
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.QuotaQuery
import me.rerere.rikkahub.R
import me.rerere.rikkahub.ui.components.richtext.MarkdownBlock
import me.rerere.rikkahub.utils.base64Decode
import kotlin.uuid.Uuid

val DEFAULT_AUTO_MODEL_ID = Uuid.parse("b7055fb4-39f9-4042-a88a-0d80ed76cf08")

/** 内置 DeepSeek 提供商，快速入门页的迁移流程会直接跳到它 */
val DEEPSEEK_PROVIDER_ID = Uuid.parse("f099ad5b-ef03-446d-8e78-7e36787f780b")

/** 用于识别历史设置中的 Sean AI 提供商。 */
val SEAN_AI_PROVIDER_ID = Uuid.parse("d8a0f36a-4b57-4d6d-9952-cf63bd2fc4e7")

internal val XINXIWANG_PROVIDER_ID = Uuid.parse("e7277f61-a8e2-47ae-9591-4cd4872754e4")

internal val STA1N_PROVIDER_ID = Uuid.parse("3de58b04-7ac6-4f25-8880-2e2638aeb1d6")

/** 用于识别历史设置中的预填体验密钥。 */
internal val SEAN_AI_TRIAL_API_KEY = "c2stTmpNTnk1RUtLZFNTWWxNR05hSFhKN1NjczJmZDRLUEREYURmaHpjcmVDa0RhYW5J".base64Decode()

internal val REMOVED_SPONSOR_PRESETS = mapOf(
    Uuid.parse("2a05506f-3a59-450a-a493-33a82bc85a81") to ("APIMart" to "https://api.apimart.ai/v1"),
    Uuid.parse("da93779f-3956-48cc-82ef-67bb482eaaf7") to ("302.AI" to "https://api.302.ai/v1"),
    Uuid.parse("afbc54ad-807e-4455-9594-7d7a546356ad") to ("MaruCode" to "https://api.muteki.site/v1"),
    STA1N_PROVIDER_ID to ("STA1N API🍪" to "https://sta1n.ai/v1"),
    Uuid.parse("66b91691-6ea3-43d5-9cbf-256adf719206") to ("小力孩文游AI" to "https://wen.ygxnhzy.cn/v1"),
    Uuid.parse("228e2443-f3bb-4222-970c-2c800aff514d") to ("钠API" to "https://naapi.cc/v1"),
    Uuid.parse("12570f38-c170-4ef6-b92c-d02f5646902a") to ("砂糖酒馆" to "https://ai.ota1245.top/v1"),
    SEAN_AI_PROVIDER_ID to ("Sean AI" to "https://api.seanaiai.org/v1"),
    XINXIWANG_PROVIDER_ID to ("新希望" to "https://www.xinxiwang.org/v1"),
)

internal val REMOVED_SPONSOR_EXTRA_URLS: Map<Uuid, Set<String>> = mapOf(
    STA1N_PROVIDER_ID to setOf("https://cdn.sta1n.cn/v1"),
)

internal val REMOVED_SPONSOR_PROVIDER_URLS: Map<Uuid, String> =
    REMOVED_SPONSOR_PRESETS.mapValues { it.value.second }

internal val REMOVED_SPONSOR_PROVIDER_IDS: Set<Uuid> = REMOVED_SPONSOR_PRESETS.keys

internal val SEAN_AI_MODELS = listOf(
    Model(
        id = Uuid.parse("cf44fe16-8dd3-4eef-9f8a-f5d1dd6dfa85"),
        modelId = "gemini-3.1-pro",
        displayName = "Gemini 3.1 Pro",
        inputModalities = listOf(Modality.TEXT, Modality.IMAGE),
        outputModalities = listOf(Modality.TEXT),
        abilities = listOf(ModelAbility.TOOL, ModelAbility.REASONING),
    ),
    Model(
        id = Uuid.parse("198ce89f-3ced-46e5-be84-0ad011081a9c"),
        modelId = "deepseek-v4.1-flash",
        displayName = "DeepSeek V4.1 Flash",
        inputModalities = listOf(Modality.TEXT),
        outputModalities = listOf(Modality.TEXT),
        abilities = listOf(ModelAbility.TOOL),
    ),
    Model(
        id = Uuid.parse("76744412-36ac-48a8-9f8c-1c4998ecfe58"),
        modelId = "deepseek-v4-pro",
        displayName = "DeepSeek V4 Pro",
        inputModalities = listOf(Modality.TEXT),
        outputModalities = listOf(Modality.TEXT),
        abilities = listOf(ModelAbility.TOOL, ModelAbility.REASONING),
    ),
    Model(
        id = Uuid.parse("3599ef7a-3e13-4950-aee3-974c1940cf63"),
        modelId = "入梦 Flash",
        displayName = "入梦 Flash",
        inputModalities = listOf(Modality.TEXT, Modality.IMAGE),
        outputModalities = listOf(Modality.TEXT),
        abilities = listOf(ModelAbility.TOOL, ModelAbility.REASONING),
    ),
)

val DEFAULT_PROVIDERS = listOf(
    ProviderSetting.OpenAI(
        id = Uuid.parse("1eeea727-9ee5-4cae-93e6-6fb01a4d051e"),
        name = "OpenAI",
        baseUrl = "https://api.openai.com/v1",
        apiKey = "",
        builtIn = false
    ),
    ProviderSetting.Google(
        id = Uuid.parse("6ab18148-c138-4394-a46f-1cd8c8ceaa6d"),
        name = "Gemini",
        apiKey = "",
        enabled = true,
        builtIn = false
    ),
    ProviderSetting.OpenAI(
        id = Uuid.parse("56a94d29-c88b-41c5-8e09-38a7612d6cf8"),
        name = "硅基流动",
        baseUrl = "https://api.siliconflow.cn/v1",
        apiKey = "",
        builtIn = false,
        description = {
            MarkdownBlock(
                content = """
                    ${stringResource(R.string.silicon_flow_description)}
                    ${stringResource(R.string.silicon_flow_website)}
                """.trimIndent()
            )
        },
    ),
    ProviderSetting.OpenAI(
        id = DEEPSEEK_PROVIDER_ID,
        name = "DeepSeek",
        baseUrl = "https://api.deepseek.com/v1",
        apiKey = "",
        builtIn = false,
        quotaQuery = QuotaQuery(
            enabled = true,
            url = "{{baseUrl}}/user/balance",
            resultPath = "balance_infos[0].total_balance"
        )
    ),
    ProviderSetting.OpenAI(
        id = Uuid.parse("d6c4d8c6-3f62-4ca9-a6f3-7ade6b15ecc3"),
        name = "月之暗面",
        baseUrl = "https://api.moonshot.cn/v1",
        apiKey = "",
        enabled = true,
        builtIn = false,
        quotaQuery = QuotaQuery(
            enabled = true,
            url = "{{baseUrl}}/users/me/balance",
            resultPath = "data.available_balance"
        )
    ),
    ProviderSetting.OpenAI(
        id = Uuid.parse("d5734028-d39b-4d41-9841-fd648d65440e"),
        name = "OpenRouter",
        baseUrl = "https://openrouter.ai/api/v1",
        apiKey = "",
        builtIn = false,
        quotaQuery = QuotaQuery(
            enabled = true,
            url = "{{baseUrl}}/credits",
            resultPath = "data.total_credits - data.total_usage",
        )
    ),
    ProviderSetting.OpenAI(
        id = Uuid.parse("386e0f29-8228-4512-affe-8fd8add82d88"),
        name = "Vercel AI Gateway",
        baseUrl = "https://ai-gateway.vercel.sh/v1",
        apiKey = "",
        enabled = true,
        builtIn = false,
        quotaQuery = QuotaQuery(
            enabled = true,
            url = "{{baseUrl}}/credits",
            resultPath = "balance",
        )
    ),
    ProviderSetting.OpenAI(
        id = Uuid.parse("f76cae46-069a-4334-ab8e-224e4979e58c"),
        name = "阿里云百炼",
        baseUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1",
        apiKey = "",
        enabled = true,
        builtIn = false
    ),
    ProviderSetting.OpenAI(
        id = Uuid.parse("3dfd6f9b-f9d9-417f-80c1-ff8d77184191"),
        name = "火山引擎",
        baseUrl = "https://ark.cn-beijing.volces.com/api/v3",
        apiKey = "",
        enabled = true,
        builtIn = false
    ),
    ProviderSetting.OpenAI(
        id = Uuid.parse("3bc40dc1-b11a-46fa-863b-6306971223be"),
        name = "智谱AI开放平台",
        baseUrl = "https://open.bigmodel.cn/api/paas/v4",
        apiKey = "",
        enabled = true,
        builtIn = false
    ),
    ProviderSetting.OpenAI(
        id = Uuid.parse("f4f8870e-82d3-495b-9b64-d58e508b3b2c"),
        name = "阶跃星辰",
        baseUrl = "https://api.stepfun.com/v1",
        apiKey = "",
        enabled = true,
        builtIn = false
    ),
    ProviderSetting.OpenAI(
        id = Uuid.parse("ef5d149b-8e34-404b-818c-6ec242e5c3c5"),
        name = "腾讯Hunyuan",
        baseUrl = "https://tokenhub.tencentmaas.com/v1",
        apiKey = "",
        enabled = true,
        builtIn = false
    ),
    ProviderSetting.OpenAI(
        id = Uuid.parse("ff3cde7e-0f65-43d7-8fb2-6475c99f5990"),
        name = "xAI",
        baseUrl = "https://api.x.ai/v1",
        apiKey = "",
        enabled = true,
        builtIn = false,
        useResponseApi = true,
    ),
    ProviderSetting.Claude(
        id = Uuid.parse("b4deabea-20fb-4101-a74c-65679c7e4754"),
        name = "MiniMax",
        baseUrl = "https://api.minimaxi.com/anthropic/v1",
        apiKey = "",
        enabled = true,
        builtIn = false,
    ),
    ProviderSetting.OpenAI(
        id = Uuid.parse("a2bafe83-eaf8-47bf-a8c7-3dd82d89f637"),
        name = "MIMO",
        baseUrl = "https://api.xiaomimimo.com/v1",
        apiKey = "",
        enabled = true,
        builtIn = false,
        quotaQuery = QuotaQuery(
            enabled = true,
            url = "{{baseUrl}}/platform/balance",
            resultPath = "balance_infos[0].total_available",
        ),
    ),
)
