package io.github.slackin.slapster.source

import io.github.slackin.slapster.login.HostKeys
import io.github.slackin.slapster.login.Login
import io.github.slackin.slapster.login.ServerLogins
import io.github.slackin.slapster.source.SourceException.Reason

/** Connections for playing files straight from servers, one for each server. */
class ServerConnections(
    private val logins: ServerLogins,
    private val hostKeys: HostKeys,
    private val beforeConnect: (Server) -> Unit,
) {
    private class Connection(val login: Login, val source: MusicSource)

    private val connections = mutableMapOf<Server, Connection>()

    @Synchronized
    fun to(server: Server): MusicSource {
        val login = logins.find(server) ?: throw SourceException(Reason.WRONG_LOGIN)
        connections[server]?.let {
            if (it.login == login) return it.source
            it.source.close()
        }
        return server.open(login, hostKeys, beforeConnect = { beforeConnect(server) }).also { connections[server] = Connection(login, it) }
    }

    @Synchronized
    fun closeAll() {
        connections.values.forEach { it.source.close() }
        connections.clear()
    }
}
