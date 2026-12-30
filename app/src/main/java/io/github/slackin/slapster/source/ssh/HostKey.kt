package io.github.slackin.slapster.source.ssh

import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Base64

/**
 * What an SSH server proves its identity with. Whoever takes over its address can't, so the
 * login is only sent to servers whose key the user has trusted.
 */
data class HostKey(
    /** As in OpenSSH's known_hosts file. */
    val encoded: String,
) {
    constructor(bytes: ByteArray) : this(Base64.getEncoder().encodeToString(bytes))

    val bytes: ByteArray get() = Base64.getDecoder().decode(encoded)

    /** Such as "ssh-ed25519". */
    val type: String
        get() {
            val content = ByteBuffer.wrap(bytes)
            return String(ByteArray(content.int).also(content::get))
        }

    /** As other SSH programs show it, so that it can be compared. */
    val fingerprint: String
        get() = "SHA256:" + Base64.getEncoder().withoutPadding()
            .encodeToString(MessageDigest.getInstance("SHA-256").digest(bytes))
}
