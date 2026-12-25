package io.github.slackin.slapster.login

sealed interface Login {
    data object Guest : Login

    data class Account(val username: String, val password: String) : Login {
        override fun toString() = "Account($username)" // Keeps the password out of logs.
    }
}
