package me.rerere.rikkahub.ui.pages.history

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.uuid.Uuid

class HistorySelectionTest {
    @Test
    fun refreshKeepsSelectedConversationsOutsideTheLoadedPage() = runTest {
        val loaded = Uuid.random()
        val onAnotherPage = Uuid.random()
        val deleted = Uuid.random()
        val selected = setOf(loaded, onAnotherPage, deleted)

        val missing = findMissingHistorySelection(selected, setOf(loaded)) { unloaded ->
            assertEquals(setOf(onAnotherPage, deleted), unloaded)
            setOf(onAnotherPage)
        }

        assertEquals(setOf(loaded, onAnotherPage), selected - missing)
    }

    @Test
    fun refreshSkipsLookupWhenAllSelectedConversationsAreLoaded() = runTest {
        val selected = setOf(Uuid.random())

        val missing = findMissingHistorySelection(selected, selected) { error("Unexpected lookup") }

        assertTrue(missing.isEmpty())
    }
}
