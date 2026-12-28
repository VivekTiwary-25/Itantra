package com.chmod777.itantra.people

import com.chmod777.itantra.crypto.Domains
import com.chmod777.itantra.crypto.Primitives
import com.chmod777.itantra.identity.TrustedContact
import com.chmod777.itantra.protocol.BLOCK_TAG_BYTES

/**
 * What makes a block stick when the other person clears the app's data or reinstalls it.
 *
 * Each receiver sees a different tag for the same phone, so two receivers cannot compare notes, and
 * nothing can be worked back to the phone's own ID. The tag is worked out every time and never saved
 * by the phone it belongs to. It does not survive a factory reset or a modified app.
 */
class BlockTags(
    /** The phone's own ID for this app, or null when Android gives none. */
    phoneId: ByteArray?,
    /** This phone's long-term key for tags. It is not the user's identity. */
    private val seed: ByteArray,
) {
    private val master = phoneId?.takeIf { it.isNotEmpty() }?.let { Primitives.hkdfSha256(it, ByteArray(0), Domains.BLOCK_TAG, 32) }
    private val publicKey = Primitives.ed25519PublicKey(seed)

    class Key(val publicKey: ByteArray, val signature: ByteArray)

    /** Signed for this one connection, so that somebody else cannot collect tags with a borrowed key. */
    fun keyFor(channel: ByteArray) = Key(publicKey, Primitives.ed25519Sign(seed, Domains.BLOCK_KEY, channel))

    /** This phone's tag for that receiver, or null when the key was not proven. */
    fun tagFor(receiver: ByteArray, signature: ByteArray, channel: ByteArray): ByteArray? {
        val own = master ?: return null
        // A key that is my own came back to me from someone who only repeats what they hear.
        if (receiver.contentEquals(publicKey) || !Primitives.ed25519Verify(receiver, Domains.BLOCK_KEY, channel, signature)) return null
        return Primitives.hmacSha256(own, Domains.BLOCK_TAG, receiver).copyOf(BLOCK_TAG_BYTES)
    }
}

/** Someone this phone's user does not want to hear from. [contact] is kept so that it can be undone. */
class BlockedPerson(
    val id: String,
    val label: String,
    val tagHex: String?,
    val contact: TrustedContact?,
    /** False for a stranger, who is not made a contact by lifting the block. */
    val wasContact: Boolean,
    val sinceWallMs: Long,
    /** "Also block SOS". Without it only messages are blocked. */
    val sos: Boolean = true,
)

interface BlockStore {
    fun blocked(): List<BlockedPerson>
    fun isBlocked(tagHex: String): Boolean
    /** Blocked for SOS too. */
    fun blocksSos(tagHex: String): Boolean
    /** For the phone, so for every entry with the same tag. */
    fun setBlocksSos(id: String, on: Boolean)
    fun block(person: BlockedPerson)
    fun unblock(id: String)

    class InMemory : BlockStore {
        private val people = LinkedHashMap<String, BlockedPerson>()
        @Synchronized override fun blocked() = people.values.toList()
        @Synchronized override fun isBlocked(tagHex: String) = people.values.any { it.tagHex == tagHex }
        @Synchronized override fun blocksSos(tagHex: String) = people.values.any { it.tagHex == tagHex && it.sos }
        @Synchronized override fun setBlocksSos(id: String, on: Boolean) {
            val tag = (people[id] ?: return).tagHex
            people.values.filter { it.id == id || tag != null && it.tagHex == tag }
                .forEach { people[it.id] = it.run { BlockedPerson(this.id, label, tagHex, contact, wasContact, sinceWallMs, on) } }
        }
        @Synchronized override fun block(person: BlockedPerson) { people[person.id] = person }
        @Synchronized override fun unblock(id: String) { people.remove(id) }
    }
}
