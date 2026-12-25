package io.github.slackin.slapster.login

import io.github.slackin.slapster.source.Protocol
import io.github.slackin.slapster.source.Server
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ServerLoginsTest {
    private val sam = Login.Account("sam", "x")
    private val saved = mutableMapOf<String, Login>("10.0.0.1" to sam)
    private val logins = ServerLogins(saved::get) { saved.remove(it) }
    private val smb = Server(Protocol.SMB, "10.0.0.1")
    private val nfs = Server(Protocol.NFS, "10.0.0.1")

    @Test
    fun `servers without logins leave the login for the same machine alone`() {
        assertEquals(Login.Guest, logins.find(nfs))
        logins.use(nfs, Login.Guest)
        assertEquals(sam, logins.find(smb))
        logins.forget(nfs)
        assertEquals(sam, logins.find(smb))
    }

    @Test
    fun `a login in use wins over the saved one, and forgetting removes both`() {
        logins.use(smb, Login.Guest)
        assertEquals(Login.Guest, logins.find(smb))
        logins.forget(smb)
        assertNull(logins.find(smb))
    }
}
