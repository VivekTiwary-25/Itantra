package com.chmod777.itantra.people

import com.chmod777.itantra.identity.IdentityCapsuleV1
import java.text.Normalizer

/**
 * A name that comes from another phone is chosen by whoever made it. Line breaks would let it fake a
 * second line of interface, and direction marks change how a row reads, so both go. The rest is cut
 * to the same 32 characters as every other name in the app.
 */
fun safePersonName(name: String): String = name
    .filterNot { isInvisible(it) || it in BLANK_LETTERS }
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
    .filterNot { it.category == CharCategory.FORMAT || it.isWhitespace() || it in BLANK_LETTERS || it in UNSEEN }.lowercase()

/** Letters that are drawn as nothing at all. No real name needs them. */
private const val BLANK_LETTERS = "\u115F\u1160\u3164\uFFA0\u2800"

/** Marks that change nothing one can see, but some have a use inside emoji and old scripts, so they stay in the name itself. */
private const val UNSEEN = "\u034F\u17B4\u17B5\u180B\u180C\u180D\u180F" +
    "\uFE00\uFE01\uFE02\uFE03\uFE04\uFE05\uFE06\uFE07\uFE08\uFE09\uFE0A\uFE0B\uFE0C\uFE0D\uFE0E\uFE0F"

/** Direction marks, zero-width spaces and the like. The two joiners stay: Indian scripts need them. */
private fun isInvisible(c: Char) = c.category == CharCategory.FORMAT && c != '\u200C' && c != '\u200D'
