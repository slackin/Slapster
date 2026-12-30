package io.github.slackin.slapster.login

import android.content.Context
import io.github.slackin.slapster.source.Server
import io.github.slackin.slapster.source.ssh.HostKey

/**
 * The SSH servers that the user trusts. They stay when logging out, so that another computer
 * that takes over a server's address is still noticed. The keys are public.
 */
class HostKeys(context: Context) {
    private val preferences = context.getSharedPreferences("host-keys", Context.MODE_PRIVATE)

    fun find(server: Server): HostKey? = preferences.getString(server.address, null)?.let(::HostKey)

    fun trust(server: Server, key: HostKey) = preferences.edit().putString(server.address, key.encoded).apply()
}
