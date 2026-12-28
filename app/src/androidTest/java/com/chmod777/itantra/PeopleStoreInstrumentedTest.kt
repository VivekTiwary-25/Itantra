package com.chmod777.itantra

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.chmod777.itantra.dtn.sqlite.NetDatabase
import com.chmod777.itantra.identity.KeyManager
import com.chmod777.itantra.identity.LocalIdentity
import com.chmod777.itantra.identity.TrustMethod
import com.chmod777.itantra.identity.TrustedContact
import com.chmod777.itantra.people.BlockedPerson
import com.chmod777.itantra.protocol.ProtocolConfig
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Contacts and blocks in the real SQLite. Uses a database of its own and never touches the app's. */
@RunWith(AndroidJUnit4::class)
class PeopleStoreInstrumentedTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "people_store_test.db"

    @Before @After fun clean() { context.deleteDatabase(name) }

    private fun open() = NetDatabase(context, ProtocolConfig.DEFAULT, name)
    private fun person(name: String, method: TrustMethod = TrustMethod.NEARBY, tag: String? = "aa") =
        TrustedContact.fromVerifiedCapsule(LocalIdentity.generate(name).capsule(), name, 5, method, tag, realApp = true)

    @Test
    fun aContactKeepsHowTheyWereAddedAndTheirTag() {
        val asha = person("आशा")
        open().use { it.upsert(asha) }
        open().use { db ->
            val back = db.all().single()
            assertEquals("आशा", back.localName)
            assertEquals(TrustMethod.NEARBY, back.trustMethod)
            assertEquals("aa", back.blockTagHex)
            assertTrue(back.realApp)
        }
    }

    @Test
    fun aBlockSurvivesAndGivesTheContactBack() {
        val asha = person("Asha", TrustMethod.QR_VERIFIED)
        open().use { db ->
            db.block(BlockedPerson("1", "Asha", "aa", asha, wasContact = true, 10))
            db.block(BlockedPerson("bb", "Someone who sent an SOS", "bb", null, wasContact = false, 20))
        }
        open().use { db ->
            assertTrue(db.isBlocked("aa"))
            assertTrue(db.isBlocked("bb"))
            assertFalse(db.isBlocked("cc"))
            val (stranger, back) = db.blocked()
            assertNull(stranger.contact)
            assertTrue(back.wasContact)
            assertArrayEquals(asha.nodeId, back.contact!!.nodeId)
            assertEquals(TrustMethod.QR_VERIFIED, back.contact!!.trustMethod)
            assertTrue(back.sos && stranger.sos && db.blocksSos("aa"))
            db.setBlocksSos("1", false)
            assertFalse(db.blocksSos("aa"))
            assertTrue(db.isBlocked("aa"))
            assertTrue(db.blocksSos("bb"))
        }
        open().use { db ->
            assertFalse(db.blocked().first { it.id == "1" }.sos)
            db.unblock("1")
            assertFalse(db.isBlocked("aa"))
        }
    }

    /** What is on people's phones today. Their contacts were all scanned, and must stay. */
    @Test
    fun contactsFromTheFirstVersionStay() {
        val asha = person("Asha")
        context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { db ->
            db.execSQL(
                "CREATE TABLE contacts (node_id TEXT PRIMARY KEY, local_name TEXT NOT NULL, signing_pk BLOB NOT NULL, encryption_pk BLOB NOT NULL, " +
                    "fingerprint TEXT NOT NULL, key_epoch INTEGER NOT NULL, trust_method TEXT NOT NULL, created_at INTEGER NOT NULL)",
            )
            db.execSQL("INSERT INTO contacts VALUES (?,?,?,?,?,?,?,?)", arrayOf<Any>("00ff", "Asha", asha.signingPublicKey, asha.encryptionPublicKey, "f", 1, "QR_VERIFIED", 5))
            db.version = 1
        }
        open().use { db ->
            assertEquals("Asha", db.all().single().localName)
            assertNull(db.all().single().blockTagHex)
            assertTrue(db.blocked().isEmpty())
            assertTrue(db.load().isEmpty())
        }
    }

    @Test
    fun theSosSwitchIsForThePhoneAndSoForEveryEntryOfIt() {
        open().use { db ->
            db.block(BlockedPerson("1", "Asha", "aa", person("Asha"), wasContact = true, 10))
            db.block(BlockedPerson("2", "Asha again", "aa", person("Asha again"), wasContact = true, 20))
            db.block(BlockedPerson("3", "No tag", null, person("No tag"), wasContact = true, 30))
            db.block(BlockedPerson("4", "No tag either", null, person("No tag either"), wasContact = true, 40))
            db.setBlocksSos("1", false)
            db.setBlocksSos("3", false)
            assertEquals(mapOf("1" to false, "2" to false, "3" to false, "4" to true), db.blocked().associate { it.id to it.sos })
        }
    }

    /** Version 1.2: its blocks had no switch, and blocked SOS too. */
    @Test
    fun peopleWhoWereBlockedBeforeStayBlockedForSos() {
        open().use { it.block(BlockedPerson("1", "Asha", "aa", person("Asha"), wasContact = true, 10)) }
        context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { db ->
            db.execSQL("CREATE TABLE old AS SELECT id,label,tag,was_contact,since,node_id,local_name,signing_pk,encryption_pk,fingerprint,key_epoch,trust_method,created_at,block_tag,real_app FROM blocks")
            db.execSQL("DROP TABLE blocks")
            db.execSQL("ALTER TABLE old RENAME TO blocks")
            db.version = 3
        }
        open().use { db ->
            assertTrue(db.blocked().single().sos)
            assertTrue(db.blocksSos("aa"))
            assertEquals("Asha", db.blocked().single().contact!!.localName)
        }
    }

    @Test
    fun theKeyForBlockTagsIsTheSameAfterARestart() {
        assertArrayEquals(KeyManager(context).blockKeySeed(), KeyManager(context).blockKeySeed())
    }
}
