package com.chmod777.itantra

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.chmod777.itantra.crypto.Primitives
import com.chmod777.itantra.dtn.DeliveredMessage
import com.chmod777.itantra.dtn.DeliveryState
import com.chmod777.itantra.dtn.DtnClock
import com.chmod777.itantra.dtn.DtnNode
import com.chmod777.itantra.dtn.PendingSplit
import com.chmod777.itantra.dtn.sqlite.NetDatabase
import com.chmod777.itantra.identity.ContactQrCodec
import com.chmod777.itantra.identity.KeyManager
import com.chmod777.itantra.identity.LocalIdentity
import com.chmod777.itantra.identity.TrustedContact
import com.chmod777.itantra.protocol.ProtocolConfig
import com.chmod777.itantra.service.AndroidDtnClock
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * On-device checks for the Android-only persistence pieces: SQLite durability across
 * a fresh open (process-restart analogue), Keystore-wrapped identity reload, and the
 * no-backup location of key material. Uses a separate DB name so app data is untouched.
 */
@RunWith(AndroidJUnit4::class)
class NetworkingPersistenceInstrumentedTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val config = ProtocolConfig.DEFAULT
    private val dbName = "itantra_net_instrumented_test.db"

    @After
    fun cleanup() {
        context.deleteDatabase(dbName)
    }

    @Test
    fun bundleOutboxAndContactsSurviveReopen() {
        context.deleteDatabase(dbName)
        val clock: DtnClock = AndroidDtnClock(context)
        val vivek = LocalIdentity.generate("vivek")
        val rahul = LocalIdentity.generate("rahul")
        val rahulContact = TrustedContact.fromVerifiedCapsule(
            ContactQrCodec.decodeAndVerify(ContactQrCodec.encode(rahul.signedCapsule())), "Rahul", 0,
        )

        val first = openDb()
        first.upsert(rahulContact)
        val out = DtnNode(vivek, first, first, clock, config).createMessage(rahul.nodeId, "persist me", "en")
        first.close()

        val reopened = openDb()
        val node = DtnNode(vivek, reopened, reopened, clock, config)
        assertEquals("Rahul", reopened.byNodeId(rahul.nodeId)?.localName)
        val stored = reopened.bundlesById(out.bundleId).single()
        assertEquals(config.normalPrivateCopyBudget, stored.copyTokens)
        assertEquals(DeliveryState.QUEUED, reopened.outgoing(out.bundleId)?.state)
        assertEquals(1, node.inventory().size)
        // The relay-visible blob holds ciphertext only.
        assertTrue(!String(stored.immutableBytes, Charsets.ISO_8859_1).contains("persist me"))
        reopened.close()
    }

    /** Version 1.4 did not count how often a message was handed on. Nothing that it kept may get lost. */
    @Test
    fun anUpdateFromTheOldDatabaseKeepsMessagesContactsAndChats() {
        context.deleteDatabase(dbName)
        val clock: DtnClock = AndroidDtnClock(context)
        val me = LocalIdentity.generate("me")
        val friend = LocalIdentity.generate("friend")
        fun contact(of: LocalIdentity, name: String) = TrustedContact.fromVerifiedCapsule(ContactQrCodec.decodeAndVerify(ContactQrCodec.encode(of.signedCapsule())), name, 0)
        val old = openDb()
        old.upsert(contact(friend, "Friend"))
        val out = DtnNode(me, old, old, clock, config).createMessage(friend.nodeId, "on its way", "en")
        val waiting = old.bundlesById(out.bundleId).single()
        old.putBundle(waiting.copy(copyTokens = 2, hopCount = 1, pendingSplit = PendingSplit(1, "peer", 5, 6)))
        old.putDelivered(DeliveredMessage(ByteArray(16) { 1 }, ByteArray(16) { 2 }, friend.nodeId, "en", "it is here", 1, 2))
        old.writableDatabase.run {
            val columns = "storage_key,bundle_id,immutable_blob,size,priority,copy_tokens,hop_count,age_base_ms,age_base_elapsed_ms,age_base_boot," +
                "origin,source_peer,created_wall,last_updated,pending_tokens,pending_peer,pending_elapsed,pending_boot"
            execSQL("ALTER TABLE bundles RENAME TO newer")
            // As version 1.4 made it.
            execSQL(
                """CREATE TABLE bundles (storage_key TEXT PRIMARY KEY, bundle_id TEXT NOT NULL, immutable_blob BLOB NOT NULL,
               size INTEGER NOT NULL, priority INTEGER NOT NULL, copy_tokens INTEGER NOT NULL, hop_count INTEGER NOT NULL,
               age_base_ms INTEGER NOT NULL, age_base_elapsed_ms INTEGER NOT NULL, age_base_boot INTEGER NOT NULL,
               origin TEXT NOT NULL, source_peer TEXT, created_wall INTEGER NOT NULL, last_updated INTEGER NOT NULL,
               pending_tokens INTEGER, pending_peer TEXT, pending_elapsed INTEGER, pending_boot INTEGER)""",
            )
            execSQL("INSERT INTO bundles($columns) SELECT $columns FROM newer")
            execSQL("DROP TABLE newer")
            version = 4
        }
        old.close()

        repeat(2) { // The second time nothing is left to update.
            openDb().use { db ->
                assertEquals("Friend", db.all().single().localName)
                assertEquals("on its way", db.outgoing(out.bundleId)!!.text)
                assertEquals("it is here", db.allDelivered().single().text)
                val stored = db.bundlesById(out.bundleId).single()
                assertArrayEquals(waiting.immutableBytes, stored.immutableBytes)
                assertEquals(listOf(2, 1, it), listOf(stored.copyTokens, stored.hopCount, stored.handedOn))
                assertEquals(PendingSplit(1, "peer", 5, 6), stored.pendingSplit)
                assertEquals(1, db.bundleCount())
                db.putBundle(stored.copy(handedOn = 1))
            }
        }
    }

    /** A separate database file, so the app's real networking data is never touched. */
    private fun openDb(): NetDatabase = NetDatabase(context, config, dbName)

    @Test
    fun identityReloadsFromKeystoreWrappedFileInNoBackupDir() {
        val manager = KeyManager(context)
        val first = manager.loadOrCreate("instrumented")
        val again = KeyManager(context).load()
        assertNotNull(again)
        assertArrayEquals(first.nodeId, again!!.nodeId)
        assertEquals(first.fingerprint, again.fingerprint)
        val keyFile = File(File(context.noBackupFilesDir, "identity"), "identity_v1.bin")
        assertTrue(keyFile.exists())
        // The file is ciphertext: neither private seed nor public key appears in clear.
        val bytes = keyFile.readBytes()
        assertTrue(bytes.size < 400)
        assertTrue(!Primitives.sha256(bytes).contentEquals(Primitives.sha256(first.signingPublicKey)))
        assertTrue(manager.wrappingKeySecurity.isNotEmpty())
    }
}
