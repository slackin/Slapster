package io.github.slackin.slapster.login

import io.github.slackin.slapster.source.Protocol
import io.github.slackin.slapster.source.Server
import java.util.concurrent.ConcurrentHashMap

/**
 * What a server's login is kept under, as one machine can have a login for each protocol.
 * SMB was the first to have logins, so those are still saved under just the address.
 */
internal val Server.nameForLogin: String
    get() = if (protocol == Protocol.SMB) address else "${protocol.name}/$address"

/** The logins in use, including those the user didn't want saved. */
class ServerLogins(
    private val loadSaved: (Server) -> Login?,
    private val forgetSaved: (Server) -> Unit,
) {
    private val current = ConcurrentHashMap<String, Login>()

    fun find(server: Server): Login? = when {
        !server.protocol.needsLogin -> Login.Guest
        else -> current[server.nameForLogin] ?: loadSaved(server)
    }

    fun use(server: Server, login: Login) {
        if (server.protocol.needsLogin) current[server.nameForLogin] = login
    }

    fun forget(server: Server) {
        if (!server.protocol.needsLogin) return
        current.remove(server.nameForLogin)
        forgetSaved(server)
    }
}
