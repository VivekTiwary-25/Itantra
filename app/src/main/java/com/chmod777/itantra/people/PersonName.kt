package com.chmod777.itantra.people

import com.chmod777.itantra.identity.IdentityCapsuleV1

/**
 * A name that comes from another phone is chosen by whoever made it. Line breaks would let it fake a
 * second line of interface, and direction marks change how a row reads, so both go. The rest is cut
 * to the same 32 characters as every other name in the app.
 */
fun safePersonName(name: String): String = name
    .filterNot { it in DIRECTION_MARKS }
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

private val DIRECTION_MARKS = "\u200E\u200F\u061C\u202A\u202B\u202C\u202D\u202E\u2066\u2067\u2068\u2069".toSet()
