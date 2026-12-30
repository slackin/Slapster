package io.github.slackin.slapster.login

sealed interface Login {
    val username: String

    data object Guest : Login {
        override val username = ""
    }

    data class Account(override val username: String, val password: String) : Login {
        override fun toString() = "Account($username)" // Keeps the password out of logs.
    }

    /** A private key, for SSH servers. */
    data class Key(override val username: String, val key: String, val passphrase: String) : Login {
        override fun toString() = "Key($username)"
    }
}
