package io.github.slackin.slapster.login

import io.github.slackin.slapster.source.Server
import java.util.concurrent.ConcurrentHashMap

/** The logins in use, including those the user didn't want saved. */
class ServerLogins(
    private val loadSaved: (address: String) -> Login?,
    private val forgetSaved: (address: String) -> Unit,
) {
    private val current = ConcurrentHashMap<String, Login>()

    fun find(server: Server): Login? = when {
        !server.protocol.needsLogin -> Login.Guest
        else -> current[server.address] ?: loadSaved(server.address)
    }

    fun use(server: Server, login: Login) {
        // The same address can also be an SMB server, whose login must stay.
        if (server.protocol.needsLogin) current[server.address] = login
    }

    fun forget(server: Server) {
        if (!server.protocol.needsLogin) return
        current.remove(server.address)
        forgetSaved(server.address)
    }
}
