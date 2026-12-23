package me.rerere.rikkahub.ui.pages.setting

import me.rerere.ai.provider.Model
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MissingProviderModelsTest {
    @Test
    fun matchesExactApiIdsAndPreservesAddedOrder() {
        val firstMissing = Model(modelId = "Model-A", displayName = "model-a")
        val available = Model(modelId = "model-b", displayName = "Other name")
        val secondMissing = Model(modelId = "retired", displayName = "Old model")

        assertEquals(
            listOf(firstMissing, secondMissing),
            findMissingProviderModels(listOf(firstMissing, available, secondMissing), listOf("model-b", "model-a")),
        )
    }

    @Test
    fun emptyOrBlankRemoteCatalogProducesNoWarnings() {
        val added = listOf(Model(modelId = "configured"))
        assertTrue(findMissingProviderModels(added, emptyList()).isEmpty())
        assertTrue(findMissingProviderModels(added, listOf("", " ")).isEmpty())
    }

    @Test
    fun ignoresBlankIdsAndKeepsDistinctAddedEntriesWithTheSameMissingId() {
        val first = Model(modelId = "retired", displayName = "First configuration")
        val second = Model(modelId = "retired", displayName = "Second configuration")
        val added = listOf(Model(modelId = ""), first, Model(modelId = "available"), second)

        assertEquals(listOf(first, second), findMissingProviderModels(added, listOf("", "available", "available")))
    }
}
