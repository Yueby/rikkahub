package me.rerere.rikkahub.data.db.migrations

import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.requery.android.database.sqlite.RequerySQLiteOpenHelperFactory
import me.rerere.rikkahub.data.db.AppDatabase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class Migration_36_37_Test {
    private val testDb = "migration-36-37-test"

    @get:Rule
    val helper: MigrationTestHelper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        AppDatabase::class.java,
        emptyList(),
        RequerySQLiteOpenHelperFactory(),
    )

    @Test
    fun migratesFrom36To37PreservingDataAndAddingCompositeIndexes() {
        helper.createDatabase(testDb, 36).apply {
            execSQL(
                """
                INSERT INTO ConversationEntity (
                    id, assistant_id, title, nodes, create_at, update_at,
                    suggestions, is_pinned, folder_id, preview
                ) VALUES
                    ('c1', 'a1', 'Pinned', '[]', 1000, 2000, '[]', 1, '', 'p1'),
                    ('c2', 'a1', 'Unfiled', '[]', 1100, 3000, '[]', 0, '', 'p2'),
                    ('c3', 'a1', 'InFolder', '[]', 1200, 4000, '[]', 0, 'f1', 'p3'),
                    ('c4', 'a2', 'OtherAssistant', '[]', 1300, 5000, '[]', 1, 'f2', 'p4')
                """.trimIndent(),
            )
            close()
        }

        val db = helper.runMigrationsAndValidate(testDb, 37, true)
        try {
            val rows = db.query("SELECT id, assistant_id, title, is_pinned, folder_id, preview FROM ConversationEntity ORDER BY id")
                .use { cursor ->
                    buildList {
                        while (cursor.moveToNext()) {
                            add(
                                listOf(
                                    cursor.getString(0),
                                    cursor.getString(1),
                                    cursor.getString(2),
                                    cursor.getInt(3).toString(),
                                    cursor.getString(4),
                                    cursor.getString(5),
                                )
                            )
                        }
                    }
                }
            assertEquals(4, rows.size)
            assertEquals(listOf("c1", "a1", "Pinned", "1", "", "p1"), rows[0])
            assertEquals(listOf("c4", "a2", "OtherAssistant", "1", "f2", "p4"), rows[3])

            val expectedIndexes = mapOf(
                "index_ConversationEntity_assistant_id_is_pinned_update_at" to
                    listOf("assistant_id", "is_pinned", "update_at"),
                "index_ConversationEntity_assistant_id_folder_id_is_pinned_update_at" to
                    listOf("assistant_id", "folder_id", "is_pinned", "update_at"),
                "index_ConversationEntity_folder_id_is_pinned_update_at" to
                    listOf("folder_id", "is_pinned", "update_at"),
                "index_ConversationEntity_is_pinned_update_at" to
                    listOf("is_pinned", "update_at"),
            )

            val actualIndexes = readIndexes(db, "ConversationEntity")
            expectedIndexes.forEach { (indexName, columns) ->
                assertEquals("Missing or mismatched index $indexName", columns, actualIndexes[indexName])
            }

            assertIndexedPlan(
                db = db,
                label = "assistant paging",
                sql = "SELECT id, assistant_id, title, is_pinned, create_at, update_at, folder_id, preview " +
                    "FROM ConversationEntity WHERE assistant_id = 'a1' ORDER BY is_pinned DESC, update_at DESC",
            )
            assertIndexedPlan(
                db = db,
                label = "assistant latest id LIMIT 1",
                sql = "SELECT id FROM ConversationEntity WHERE assistant_id = 'a1' " +
                    "ORDER BY is_pinned DESC, update_at DESC LIMIT 1",
            )
            assertIndexedPlan(
                db = db,
                label = "assistant invalidation meta",
                sql = "SELECT id, update_at, folder_id FROM ConversationEntity WHERE assistant_id = 'a1' " +
                    "ORDER BY is_pinned DESC, update_at DESC",
            )
            assertIndexedPlan(
                db = db,
                label = "unfiled assistant paging",
                sql = "SELECT id, assistant_id, title, is_pinned, create_at, update_at, folder_id, preview " +
                    "FROM ConversationEntity WHERE assistant_id = 'a1' AND folder_id = '' " +
                    "ORDER BY is_pinned DESC, update_at DESC",
            )
            assertIndexedPlan(
                db = db,
                label = "folder paging",
                sql = "SELECT id, assistant_id, title, is_pinned, create_at, update_at, folder_id, preview " +
                    "FROM ConversationEntity WHERE folder_id = 'f1' ORDER BY is_pinned DESC, update_at DESC",
            )
            assertIndexedPlan(
                db = db,
                label = "pinned conversations",
                sql = "SELECT * FROM ConversationEntity WHERE is_pinned = 1 ORDER BY update_at DESC",
            )
        } finally {
            db.close()
        }
    }

    private fun readIndexes(db: SupportSQLiteDatabase, tableName: String): Map<String, List<String>> {
        val indexNames = db.query("PRAGMA index_list('$tableName')").use { cursor ->
            buildList {
                val nameCol = cursor.getColumnIndexOrThrow("name")
                while (cursor.moveToNext()) {
                    add(cursor.getString(nameCol))
                }
            }
        }
        return indexNames.associateWith { name ->
            db.query("PRAGMA index_info('$name')").use { cursor ->
                buildList {
                    val colNameIndex = cursor.getColumnIndexOrThrow("name")
                    while (cursor.moveToNext()) {
                        add(cursor.getString(colNameIndex))
                    }
                }
            }
        }
    }

    private fun assertIndexedPlan(db: SupportSQLiteDatabase, label: String, sql: String) {
        val details = db.query("EXPLAIN QUERY PLAN $sql").use { cursor ->
            buildList {
                val detailCol = cursor.getColumnIndexOrThrow("detail")
                while (cursor.moveToNext()) {
                    add(cursor.getString(detailCol))
                }
            }
        }
        val joined = details.joinToString(" | ")
        assertTrue("$label should use index search, got: $joined", details.any { it.contains("SEARCH") && it.contains("USING") })
        assertFalse("$label must not perform table SCAN, got: $joined", details.any { it.contains("SCAN") })
        assertFalse("$label must not USE TEMP B-TREE, got: $joined", details.any { it.contains("USE TEMP B-TREE") })
    }
}
