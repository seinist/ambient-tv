package com.ambient.tv.data.browse

import android.database.sqlite.SQLiteDatabase
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = android.app.Application::class, manifest = Config.NONE)
class BrowseDiskByteBudgetTest {
    private lateinit var db: SQLiteDatabase

    @Before fun create() {
        db = SQLiteDatabase.create(null)
        db.execSQL("CREATE TABLE entries (scope TEXT NOT NULL, key TEXT NOT NULL, part INTEGER NOT NULL, payload TEXT NOT NULL, bytes INTEGER NOT NULL, stamp INTEGER NOT NULL, PRIMARY KEY(scope,key,part))")
    }

    @After fun close() = db.close()

    private fun insert(scope: String, key: String, part: Int, bytes: Int, stamp: Long) {
        db.execSQL("INSERT INTO entries VALUES(?,?,?,?,?,?)", arrayOf<Any?>(scope, key, part, "x", bytes, stamp))
    }

    private fun rows(): List<String> = db.rawQuery(
        "SELECT scope,key,part FROM entries ORDER BY scope,key,part", null,
    ).use { cursor ->
        buildList { while (cursor.moveToNext()) add("${cursor.getString(0)}:${cursor.getString(1)}:${cursor.getInt(2)}") }
    }

    @Test fun preservesWholeSnapshotsAndOldestFirstAcrossBatches() {
        repeat(150) { i ->
            insert("account", "key%03d".format(java.util.Locale.ROOT, i), 0, 100, i.toLong())
            insert("account", "key%03d".format(java.util.Locale.ROOT, i), 1, 200, i.toLong())
        }
        pruneBrowseDiskByteBudget(db, 1_000L) {}
        assertEquals((147..149).flatMap { i -> listOf("account:key$i:0", "account:key$i:1") }, rows())
    }

    @Test fun tieOrderDoesNotMergeScopesAndExactBudgetDoesNotEvict() {
        insert("a", "same", 0, 100, 1)
        insert("b", "same", 0, 100, 1)
        insert("b", "same", 1, 100, 1)
        pruneBrowseDiskByteBudget(db, 300L) {}
        assertEquals(3, rows().size)
        pruneBrowseDiskByteBudget(db, 200L) {}
        assertEquals(listOf("b:same:0", "b:same:1"), rows())
    }

    @Test fun newProcessFirstReadCanRepairPreviouslyCommittedOverBudgetRows() {
        repeat(4) { insert("account", "key$it", 0, 100, it.toLong()) }
        val oldProcess = BrowseDiskMaintenance()
        oldProcess.onCommit()
        // The committed rows survive loss of the in-memory maintenance state.
        val newProcess = BrowseDiskMaintenance()
        assertTrue(newProcess.onFirstRead())
        assertEquals(4, rows().size)
        newProcess.runIfPending { pruneBrowseDiskByteBudget(db, 200L) {} }
        assertEquals(listOf("account:key2:0", "account:key3:0"), rows())
        assertFalse(newProcess.onFirstRead())
    }

    @Test fun revokedAdmissionRollsBackCurrentBatch() {
        repeat(3) { insert("account", "key$it", 0, 100, it.toLong()) }
        val original = rows()
        val failure = IllegalStateException("revoked")
        try {
            pruneBrowseDiskByteBudget(db, 0L) { if (rows().size < original.size) throw failure }
            fail("Expected revoked admission")
        } catch (error: IllegalStateException) {
            assertSame(failure, error)
        }
        assertEquals(original, rows())
        pruneBrowseDiskByteBudget(db, 0L) {}
        assertTrue(rows().isEmpty())
    }

    @Test fun matchesPreviousWholeKeyPruningForMultiPartRows() {
        val rng = Random(769)
        repeat(12) {
            db.delete("entries", null, null)
            val input = buildList {
                repeat(100) { i ->
                    repeat(rng.nextInt(1, 5)) { p ->
                        add(listOf("scope${i % 7}", "key$i", p, rng.nextInt(0, 2000), (i.toLong() * 10 + p)))
                    }
                }
            }
            fun populate() = input.forEach { row ->
                insert(row[0] as String, row[1] as String, row[2] as Int, row[3] as Int, row[4] as Long)
            }
            val limit = input.sumOf { (it[3] as Int).toLong() } / 3
            populate()
            while (db.rawQuery("SELECT COALESCE(SUM(bytes),0) FROM entries", null).use { it.moveToFirst(); it.getLong(0) } > limit) {
                db.execSQL("DELETE FROM entries WHERE (scope,key) IN (SELECT scope,key FROM entries GROUP BY scope,key ORDER BY MIN(stamp) ASC LIMIT 1)")
            }
            val expected = rows()
            db.delete("entries", null, null)
            populate()
            pruneBrowseDiskByteBudget(db, limit) {}
            assertEquals(expected, rows())
        }
    }
}
