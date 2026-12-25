package com.chmod777.itantra.people

import com.chmod777.itantra.identity.IdentityCapsuleV1
import java.text.Normalizer

/**
 * A name that comes from another phone is chosen by whoever made it. Line breaks would let it fake a
 * second line of interface, and direction marks change how a row reads, so both go. The rest is cut
 * to the same 32 characters as every other name in the app.
 */
fun safePersonName(name: String): String = name
    .filterNot(::isInvisible)
    // A space, not nothing: a name that tried to break across two lines reads as the one run of words it is.
    .map { if (it.isISOControl() || it == '\u2028' || it == '\u2029') ' ' else it }
    .joinToString("")
    .replace(Regex("\\s+"), " ")
    .trim()
    .take(32)

/** The user's own name, cut so that it fits on their card. One Indian letter takes three bytes, not one. */
fun ownPersonName(name: String): String {
    var cut = safePersonName(name)
    while (cut.toByteArray().size > IdentityCapsuleV1.MAX_DISPLAY_NAME_BYTES) cut = cut.substring(0, cut.offsetByCodePoints(cut.length, -1))
    return cut.trim()
}

/** Two names a person would read as the same one. */
fun looksLikeSameName(a: String, b: String): Boolean = bare(a) == bare(b)

private fun bare(name: String) = Normalizer.normalize(name, Normalizer.Form.NFKC)
    .filterNot { it.category == CharCategory.FORMAT || it.isWhitespace() }.lowercase()

/** Direction marks, zero-width spaces and the like. The two joiners stay: Indian scripts need them. */
private fun isInvisible(c: Char) = c.category == CharCategory.FORMAT && c != '\u200C' && c != '\u200D'
