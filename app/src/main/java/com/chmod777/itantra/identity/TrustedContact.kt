package com.chmod777.itantra.identity

/** A contact (spec §12). `localName` is editable and never identity. */
class TrustedContact(
    val nodeId: ByteArray,
    val localName: String,
    val signingPublicKey: ByteArray,
    val encryptionPublicKey: ByteArray,
    val fingerprint: String,
    val keyEpoch: Long,
    val trustMethod: TrustMethod,
    val createdAtWallMs: Long,
    /** What recognises this person's phone after a reinstall, for a block or a changed key. Never shown. */
    val blockTagHex: String? = null,
    /** Their app showed a good pass, when they were added or later over a direct connection. */
    val realApp: Boolean = false,
) {
    fun with(localName: String = this.localName, trustMethod: TrustMethod = this.trustMethod, blockTagHex: String? = this.blockTagHex, createdAtWallMs: Long = this.createdAtWallMs, realApp: Boolean = this.realApp) =
        TrustedContact(nodeId, localName, signingPublicKey, encryptionPublicKey, fingerprint, keyEpoch, trustMethod, createdAtWallMs, blockTagHex, realApp)

    override fun equals(other: Any?): Boolean = other is TrustedContact && nodeId.contentEquals(other.nodeId)
    override fun hashCode(): Int = nodeId.contentHashCode()

    companion object {
        fun fromVerifiedCapsule(
            capsule: IdentityCapsuleV1, localName: String, nowWallMs: Long,
            trustMethod: TrustMethod = TrustMethod.QR_VERIFIED, blockTagHex: String? = null, realApp: Boolean = false,
        ) = TrustedContact(
            nodeId = capsule.nodeId,
            localName = localName.trim().ifEmpty { capsule.displayNameHint.ifEmpty { "Contact" } },
            signingPublicKey = capsule.signingPublicKey,
            encryptionPublicKey = capsule.encryptionPublicKey,
            fingerprint = capsule.fingerprint,
            keyEpoch = capsule.keyEpoch,
            trustMethod = trustMethod,
            createdAtWallMs = nowWallMs,
            blockTagHex = blockTagHex,
            realApp = realApp,
        )
    }
}

/** How somebody was added. A scan happens in person; a tap on "People nearby" proves nothing about who it is. */
enum class TrustMethod { QR_VERIFIED, NEARBY }

/**
 * Trusted-contact storage (spec §12, §13). Resolution is by node_id only; a
 * display name, device name, MAC or BLE peer ID never selects a recipient.
 */
interface TrustedContactStore {
    fun all(): List<TrustedContact>
    fun byNodeId(nodeId: ByteArray): TrustedContact?

    /** Inserts or replaces keys for the same node_id; returns false when refused. */
    fun upsert(contact: TrustedContact): Boolean
    fun rename(nodeId: ByteArray, localName: String): Boolean
    fun remove(nodeId: ByteArray): Boolean
}
