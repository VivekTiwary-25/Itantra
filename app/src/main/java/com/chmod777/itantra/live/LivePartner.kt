package com.chmod777.itantra.live

/** The phone of the person in the live session: which one to look for, and which connection must not be given up. */
data class LivePartner(val connectTo: String? = null, val keep: String? = null) {
    companion object {
        /**
         * [met]: a connection to them has been seen in this session. [connected] is its phone while it is there.
         * [announced] is what their phone last called itself. It is only used to look for them, because they could
         * name anybody's phone.
         */
        fun next(before: LivePartner, met: Boolean, connected: String?, announced: String?): LivePartner = when {
            connected != null -> LivePartner(connected, connected)
            announced != null -> LivePartner(announced, before.keep?.takeIf { met && it == announced })
            met -> before
            else -> LivePartner()
        }
    }
}
