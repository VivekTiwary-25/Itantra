package com.chmod777.itantra.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.chmod777.itantra.network.ItantraNetwork
import com.chmod777.itantra.people.AppPass
import com.chmod777.itantra.people.PassCheck
import com.chmod777.itantra.people.PassHolder
import java.io.File
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import kotlin.concurrent.thread

/** Who may sign passes. */
object PassIssuers {
    /** The real issuer's public key. */
    private const val REAL = "33fb6f8ba2553e3f1ed432de4ee66b03c7e0a2537fbaeb63eb1f19bcc1da6757"
    /** 26 December 2026. A phone whose clock is earlier than this has a wrong clock. */
    private const val BUILT_WALL_MS = 1_798_243_200_000L

    /** A test build also accepts a test issuer. A release build has nothing but the real one. */
    val keys: List<ByteArray> = (listOf(REAL) + extraPassIssuers).filter { it.isNotEmpty() }
        .map { hex -> ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() } }

    fun check() = PassCheck(keys, BUILT_WALL_MS)
}

/**
 * This phone's own pass. Its key is made inside the phone's secure hardware and never leaves it, so a
 * copied pass is of no use on another phone.
 */
class PhonePass(context: Context) : PassHolder {
    private val file = File(File(context.noBackupFilesDir, "identity"), "pass_v1.txt")
    private val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }

    @Volatile private var saved: Pair<String, ByteArray>? = runCatching {
        val (alias, pass) = file.readLines()
        (alias to unb64(pass)).takeIf { keyStore.containsAlias(alias) }
    }.getOrNull()

    override val pass: ByteArray? get() = saved?.second

    override fun sign(data: ByteArray): ByteArray? = runCatching {
        Signature.getInstance("SHA256withECDSA").run {
            initSign(keyStore.getKey(saved!!.first, null) as PrivateKey)
            update(data)
            sign()
        }
    }.getOrNull()

    /** A new key, with Android's own proof of what it is. The old pass stays good until a new one is saved. */
    @Synchronized
    fun prove(challenge: ByteArray): String {
        val alias = PREFIX + System.currentTimeMillis()
        keyStore.aliases().toList().filter { it.startsWith(PREFIX) && it != saved?.first }.forEach(keyStore::deleteEntry)
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, KEYSTORE).run {
            initialize(
                KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
                    .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                    .setDigests(KeyProperties.DIGEST_SHA256)
                    .setAttestationChallenge(challenge)
                    .build(),
            )
            generateKeyPair()
        }
        return keyStore.getCertificateChain(alias).joinToString(".") { b64(it.encoded) }
    }

    /** Takes the pass only if it is good and belongs to a key in this phone. */
    @Synchronized
    fun save(pass: ByteArray): Boolean {
        val holder = AppPass.read(pass, PassIssuers.keys)?.holder ?: return false
        val aliases = keyStore.aliases().toList().filter { it.startsWith(PREFIX) }
        val alias = aliases.firstOrNull { PassCheck.rawKey(keyStore.getCertificate(it).publicKey).contentEquals(holder) } ?: return false
        file.parentFile?.mkdirs()
        val next = File(file.path + ".tmp")
        next.writeText("$alias\n${b64(pass)}\n")
        if (!next.renameTo(file)) return false
        saved = alias to pass
        aliases.filter { it != alias }.forEach(keyStore::deleteEntry)
        return true
    }

    companion object {
        private const val KEYSTORE = "AndroidKeyStore"
        private const val PREFIX = "itantra.pass."
        private const val FLAGS = Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP
        fun b64(bytes: ByteArray): String = Base64.encodeToString(bytes, FLAGS)
        fun unb64(text: String): ByteArray = Base64.decode(text, FLAGS)
    }
}

/** How a laptop on the cable gives this phone its pass. Only Android's own shell may send to it. */
class PassReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        ItantraNetwork.init(context)
        val answer = goAsync()
        // Secure hardware can take seconds.
        thread(name = "pass") {
            val holder = NetworkingRuntime.pass
            answer.resultData = runCatching {
                val challenge = intent.getStringExtra("challenge")
                val pass = intent.getStringExtra("pass")
                when {
                    challenge != null -> "PROOF " + holder.prove(PhonePass.unb64(challenge))
                    pass != null -> if (holder.save(PhonePass.unb64(pass))) "SAVED" else "This app does not know who signed the pass, or it is for another phone."
                    else -> "Nothing was asked."
                }
            }.getOrElse { "Not possible on this phone: ${it.javaClass.simpleName}" }
            answer.finish()
        }
    }
}
