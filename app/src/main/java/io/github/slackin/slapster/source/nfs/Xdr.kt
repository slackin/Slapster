package io.github.slackin.slapster.source.nfs

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.IOException
import java.nio.BufferUnderflowException
import java.nio.ByteBuffer

/** Writes numbers and text the way NFS sends them (XDR, RFC 4506). */
internal class XdrWriter {
    private val bytes = ByteArrayOutputStream()
    private val output = DataOutputStream(bytes)

    fun int(value: Int) = apply { output.writeInt(value) }
    fun long(value: Long) = apply { output.writeLong(value) }
    fun fixed(value: ByteArray) = apply {
        output.write(value)
        repeat(padding(value.size)) { output.write(0) }
    }
    fun opaque(value: ByteArray) = int(value.size).fixed(value)
    fun string(value: String) = opaque(value.toByteArray())
    fun toByteArray(): ByteArray = bytes.toByteArray()
}

/** Reads what [XdrWriter] writes. Everything can fail, because servers can send anything. */
internal class XdrReader(private val buffer: ByteBuffer) {
    fun int(): Int = read { buffer.getInt() }
    fun long(): Long = read { buffer.getLong() }
    fun boolean(): Boolean = int() != 0
    fun opaque(): ByteArray = fixed(int())
    fun string(): String = opaque().decodeToString()
    fun skip(count: Int) {
        fixed(count)
    }

    fun fixed(size: Int): ByteArray {
        if (size < 0 || size > buffer.remaining()) throw IOException("Broken reply")
        val value = ByteArray(size)
        return read {
            buffer.get(value)
            buffer.position(buffer.position() + padding(size))
            value
        }
    }

    private inline fun <T> read(action: () -> T): T = try {
        action()
    } catch (e: BufferUnderflowException) {
        throw IOException("Broken reply", e)
    } catch (e: IllegalArgumentException) {
        throw IOException("Broken reply", e)
    }
}

private fun padding(size: Int) = (4 - size % 4) % 4
