package io.github.slackin.slapster.feedback

import com.sun.net.httpserver.HttpServer
import io.github.slackin.slapster.R
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.Base64
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class FeedbackTest {
    private val details = FeedbackDetails("1.0", "12", "Maker Model", "Servers")
    private var received: JSONObject? = null

    /** Sends to a server that always answers with [status]. */
    private fun send(feedback: Feedback, status: Int): Int? {
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.createContext("/") {
            received = JSONObject(it.requestBody.readBytes().decodeToString())
            it.sendResponseHeaders(status, -1)
            it.close()
        }
        server.start()
        try {
            return feedback.send("http://127.0.0.1:${server.address.port}/")
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `everything arrives`() {
        val picture = byteArrayOf(1, 2, 3)
        assertNull(send(Feedback("It’s “great”\nReally", "me@example.com", picture, details), 201))
        val json = received!!
        assertEquals("It’s “great”\nReally", json.getString("message"))
        assertEquals("me@example.com", json.getString("email"))
        assertEquals("Maker Model", json.getString("device"))
        assertArrayEquals(picture, Base64.getDecoder().decode(json.getString("screenshot")))
    }

    @Test
    fun `no picture is sent unless there is one`() {
        send(Feedback("Hi", "", null, details), 201)
        assertFalse(received!!.has("screenshot"))
    }

    @Test
    fun `problems get their own message`() {
        val feedback = Feedback("Hi", "", null, details)
        assertEquals(R.string.feedback_too_many, send(feedback, 429))
        assertEquals(R.string.feedback_bad_email, send(feedback, 422))
        assertEquals(R.string.feedback_failed, send(feedback, 500))
        assertEquals(R.string.feedback_failed, send(feedback, 302))
        assertEquals(R.string.feedback_offline, feedback.send("http://127.0.0.1:1/"))
    }
}
