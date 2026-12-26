package com.chmod777.itantra

import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteFullException
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.chmod777.itantra.dtn.sqlite.NetDatabase
import com.chmod777.itantra.protocol.ProtocolConfig
import com.chmod777.itantra.protocol.SosCategory
import com.chmod777.itantra.sos.SavedSos
import com.chmod777.itantra.sos.SosChatLine
import com.chmod777.itantra.sos.SosWords
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** The real SQLite. Uses a database of its own and never touches the app's. */
@RunWith(AndroidJUnit4::class)
class SosStoreInstrumentedTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "sos_store_test.db"

    @Before @After fun clean() { context.deleteDatabase(name) }

    private fun open() = NetDatabase(context, ProtocolConfig.DEFAULT, name)
    private fun sos(id: String, ended: Long? = null, seed: ByteArray? = ByteArray(32) { 7 }) = SavedSos(
        id, true, ByteArray(32) { 1 }, seed, null, "person", SosWords(3, "hi", SosCategory.TRAPPED, "मदद"), 1_000, ended, "ACTIVE", true, true, ByteArray(32) { 2 }, emptyList(),
    )

    @Test
    fun everythingSurvivesClosingTheDatabase() {
        open().use { db ->
            db.save(sos("a"))
            db.addLine("a", SosChatLine(true, "hi", "एक", 10, 0))
            db.addLine("a", SosChatLine(false, "en", "two", 11, 0))
            db.save(sos("a", ended = 99, seed = null))
        }
        open().use { db ->
            val back = db.load().single()
            assertEquals(listOf("एक", "two"), back.lines.map { it.text })
            assertEquals(listOf(true, false), back.lines.map { it.fromMe })
            assertEquals(99L, back.endedWallMs)
            assertNull(back.signingSeed)
            assertEquals("मदद", back.words.text)
            assertEquals(SosCategory.TRAPPED, back.words.category)
            assertArrayEquals(ByteArray(32) { 2 }, back.resumeSecret)
        }
    }

    @Test
    fun onAFullPhoneCarriedMessagesMakeRoomForTheChat() {
        open().use { db ->
            db.save(sos("a"))
            val row = "INSERT INTO bundles(storage_key,bundle_id,immutable_blob,size,priority,copy_tokens,hop_count,age_base_ms,age_base_elapsed_ms,age_base_boot,origin,created_wall,last_updated) VALUES(?,?,zeroblob(1200),1200,0,1,0,0,0,0,?,0,0)"
            db.writableDatabase.execSQL(row, arrayOf("own", "own", "LOCAL"))
            var carried = 0
            // The limit belongs to one connection. Set outside a transaction it lands on a reading one, and nothing is ever full.
            db.writableDatabase.run {
                beginTransaction()
                try { maximumSize = 600_000; setTransactionSuccessful() } finally { endTransaction() }
            }
            assertThrows(SQLiteFullException::class.java) { repeat(5_000) { db.writableDatabase.execSQL(row, arrayOf("r$carried", "r${carried++}", "RELAY")) } }
            val said = List(300) { "line $it " + "x".repeat(200) }
            said.forEachIndexed { i, text -> db.addLine("a", SosChatLine(true, "en", text, i.toLong(), i.toLong())) }
            assertEquals(said, db.load().single().lines.map { it.text })
            db.rawCount("SELECT COUNT(*) FROM bundles WHERE origin='LOCAL'").let { assertEquals("own messages stay", 1, it) }
            // With nothing left to give up, the SOS still goes on.
            repeat(150) { db.addLine("a", SosChatLine(true, "en", "y".repeat(8_000), 1_000L + it, 1_000L + it)) }
            assertEquals(0, db.rawCount("SELECT COUNT(*) FROM bundles WHERE origin='RELAY'"))
        }
    }

    private fun NetDatabase.rawCount(sql: String) = readableDatabase.rawQuery(sql, null).use { it.moveToFirst(); it.getInt(0) }

    @Test
    fun aChatCannotBeRemovedButAnEmptySosCan() {
        open().use { db ->
            db.save(sos("chat"))
            db.addLine("chat", SosChatLine(true, "en", "hello", 10, 0))
            db.save(sos("empty"))
            db.forgetWithoutChat("chat")
            db.forgetWithoutChat("empty")
            assertEquals(listOf("chat"), db.load().map { it.sosIdHex })
            assertThrows(SQLiteException::class.java) { db.writableDatabase.delete("sos", "sos_id=?", arrayOf("chat")) }
            assertEquals(1, db.load().single().lines.size)
        }
    }

    @Test
    fun anOlderDatabaseKeepsItsContentsAndGetsTheNewTables() {
        val file = context.getDatabasePath(name).also { it.parentFile!!.mkdirs() }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { old ->
            old.execSQL(
                """CREATE TABLE contacts (node_id TEXT PRIMARY KEY, local_name TEXT NOT NULL, signing_pk BLOB NOT NULL,
                   encryption_pk BLOB NOT NULL, fingerprint TEXT NOT NULL, key_epoch INTEGER NOT NULL, trust_method TEXT NOT NULL,
                   created_at INTEGER NOT NULL)""",
            )
            old.execSQL("INSERT INTO contacts VALUES ('0b', 'Asha', x'01', x'02', 'ff', 0, 'QR_VERIFIED', 7)")
            old.execSQL("CREATE TABLE receipts (ack_of_bundle_id TEXT PRIMARY KEY, recipient_node_id BLOB NOT NULL, receipt_hint INTEGER NOT NULL, verified_wall INTEGER NOT NULL)")
            old.execSQL("INSERT INTO receipts VALUES ('0a', x'01', 5, 6)")
            old.version = 1
        }
        open().use { db ->
            db.save(sos("a"))
            assertEquals(1, db.load().size)
            assertEquals(5L, db.receipt(byteArrayOf(10))!!.receiptTimeHintMs)
            val friend = db.all().single()
            assertEquals("Asha", friend.localName)
            assertNull(friend.blockTagHex)
        }
    }
}
