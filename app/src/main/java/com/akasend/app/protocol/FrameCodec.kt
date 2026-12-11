package com.akasend.app.protocol

import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

/** Thrown for any malformed, oversized or out-of-order input. The connection must be closed. */
class ProtocolException(message: String) : IOException(message)

/**
 * Wire format (all integers big-endian):
 *
 *   frame   = type:u8 length:u32 payload[length]
 *   string  = len:u16 utf8[len]   (strictly decoded, bounded per field)
 *
 * The length is validated against a per-type maximum *before* any payload is read.
 */
internal object FrameType {
    const val HELLO = 0x01
    const val HELLO_OK = 0x02
    const val OFFER = 0x03
    const val ACCEPT = 0x04
    const val DECLINE = 0x05
    const val FILE_START = 0x06
    const val DATA = 0x07
    const val FILE_END = 0x08
    const val FILE_SKIP = 0x09
    const val FILE_RESULT = 0x0A
    const val DONE = 0x0B
    const val DONE_OK = 0x0C
    const val CANCEL = 0x0D
    const val ERROR = 0x0E
    const val KEEPALIVE = 0x0F

    fun maxPayload(type: Int): Int = when (type) {
        DATA -> Limits.MAX_CHUNK
        OFFER -> Limits.MAX_OFFER_FRAME
        HELLO, HELLO_OK, ACCEPT, DECLINE, FILE_START, FILE_END, FILE_SKIP, FILE_RESULT,
        DONE, DONE_OK, CANCEL, ERROR, KEEPALIVE -> Limits.MAX_CONTROL_FRAME
        else -> -1
    }
}

class FrameReader(input: InputStream) {
    private val input = DataInputStream(input)
    private val buffer = ByteArray(Limits.MAX_OFFER_FRAME.coerceAtLeast(Limits.MAX_CHUNK))

    /** Reads and fully validates one message. DATA payloads alias an internal buffer. */
    @Throws(IOException::class)
    fun read(): Message {
        val type = input.read()
        if (type < 0) throw EOFException("Connection closed by peer")
        val length = input.readInt()
        val max = FrameType.maxPayload(type)
        if (max < 0) throw ProtocolException("Unknown frame type")
        if (length < 0 || length > max) throw ProtocolException("Frame too large")
        input.readFully(buffer, 0, length)
        return decode(type, buffer, length)
    }

    private fun decode(type: Int, buf: ByteArray, length: Int): Message {
        val p = PayloadReader(buf, length)
        val msg = when (type) {
            FrameType.HELLO -> {
                val version = p.u16()
                val tokenLen = p.u8()
                if (tokenLen != Limits.TOKEN_BYTES) throw ProtocolException("Bad token length")
                val token = p.bytes(tokenLen)
                Message.Hello(version, token, p.string(Limits.MAX_DEVICE_NAME_BYTES))
            }
            FrameType.HELLO_OK -> Message.HelloOk(p.u16(), p.string(Limits.MAX_DEVICE_NAME_BYTES))
            FrameType.OFFER -> {
                val count = p.u16()
                if (count < 1 || count > Limits.MAX_FILES) throw ProtocolException("Bad file count")
                var knownTotal = 0L
                val files = ArrayList<OfferedFile>(count)
                repeat(count) {
                    val name = p.string(Limits.MAX_NAME_BYTES)
                    val size = p.i64()
                    if (size != Limits.UNKNOWN_SIZE && (size < 0 || size > Limits.MAX_FILE_SIZE)) {
                        throw ProtocolException("Bad file size")
                    }
                    if (size > 0) {
                        knownTotal += size
                        if (knownTotal > Limits.MAX_BATCH_SIZE) throw ProtocolException("Batch too large")
                    }
                    val mime = p.string(Limits.MAX_MIME_BYTES)
                    files += OfferedFile(name, size, mime)
                }
                Message.Offer(files)
            }
            FrameType.ACCEPT -> Message.Accept
            FrameType.DECLINE -> Message.Decline(DeclineReason.from(p.u8()))
            FrameType.FILE_START -> Message.FileStart(p.u16())
            FrameType.DATA -> {
                if (length == 0) throw ProtocolException("Empty data frame")
                return Message.Data(buf, 0, length)
            }
            FrameType.FILE_END -> {
                val index = p.u16()
                val count = p.i64()
                if (count < 0 || count > Limits.MAX_FILE_SIZE) throw ProtocolException("Bad byte count")
                Message.FileEnd(index, count, p.bytes(Limits.DIGEST_BYTES))
            }
            FrameType.FILE_SKIP -> Message.FileSkip(p.u16())
            FrameType.FILE_RESULT -> {
                val index = p.u16()
                val status = FileStatus.from(p.u8()) ?: throw ProtocolException("Bad status")
                Message.FileResult(index, status, p.string(Limits.MAX_NAME_BYTES))
            }
            FrameType.DONE -> Message.Done
            FrameType.DONE_OK -> Message.DoneOk
            FrameType.CANCEL -> Message.Cancel(CancelReason.from(p.u8()))
            FrameType.ERROR -> Message.Error(ErrorCode.from(p.u8()))
            FrameType.KEEPALIVE -> Message.KeepAlive
            else -> throw ProtocolException("Unknown frame type")
        }
        p.requireEnd()
        return msg
    }
}

private class PayloadReader(private val buf: ByteArray, private val limit: Int) {
    private var pos = 0

    private fun need(n: Int) {
        if (n < 0 || limit - pos < n) throw ProtocolException("Truncated frame")
    }

    fun u8(): Int { need(1); return buf[pos++].toInt() and 0xFF }
    fun u16(): Int { need(2); return ((buf[pos++].toInt() and 0xFF) shl 8) or (buf[pos++].toInt() and 0xFF) }
    fun i64(): Long {
        need(8)
        var v = 0L
        repeat(8) { v = (v shl 8) or (buf[pos++].toLong() and 0xFF) }
        return v
    }

    fun bytes(n: Int): ByteArray { need(n); return buf.copyOfRange(pos, pos + n).also { pos += n } }

    fun string(maxBytes: Int): String {
        val len = u16()
        if (len > maxBytes) throw ProtocolException("String too long")
        need(len)
        val decoder = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        val s = try {
            decoder.decode(ByteBuffer.wrap(buf, pos, len)).toString()
        } catch (e: CharacterCodingException) {
            throw ProtocolException("Invalid UTF-8")
        }
        pos += len
        return s
    }

    fun requireEnd() { if (pos != limit) throw ProtocolException("Trailing bytes in frame") }
}

/** Thread-safe frame writer: whole frames are written atomically with respect to each other. */
class FrameWriter(private val output: OutputStream) {
    private val lock = Any()
    private val header = ByteArray(5)

    @Throws(IOException::class)
    fun write(message: Message) {
        when (message) {
            is Message.Data -> frame(FrameType.DATA, message.buffer, message.offset, message.length)
            else -> {
                val p = PayloadBuilder()
                val type = encode(message, p)
                frame(type, p.array(), 0, p.size)
            }
        }
    }

    private fun encode(m: Message, p: PayloadBuilder): Int = when (m) {
        is Message.Hello -> {
            require(m.token.size == Limits.TOKEN_BYTES)
            p.u16(m.version); p.u8(m.token.size); p.bytes(m.token); p.string(m.senderName, Limits.MAX_DEVICE_NAME_BYTES)
            FrameType.HELLO
        }
        is Message.HelloOk -> { p.u16(m.version); p.string(m.receiverName, Limits.MAX_DEVICE_NAME_BYTES); FrameType.HELLO_OK }
        is Message.Offer -> {
            require(m.files.size in 1..Limits.MAX_FILES)
            p.u16(m.files.size)
            m.files.forEach { f ->
                p.string(f.name, Limits.MAX_NAME_BYTES); p.i64(f.size); p.string(f.mimeType, Limits.MAX_MIME_BYTES)
            }
            FrameType.OFFER
        }
        Message.Accept -> FrameType.ACCEPT
        is Message.Decline -> { p.u8(m.reason.code); FrameType.DECLINE }
        is Message.FileStart -> { p.u16(m.index); FrameType.FILE_START }
        is Message.FileEnd -> { p.u16(m.index); p.i64(m.byteCount); p.bytes(m.sha256); FrameType.FILE_END }
        is Message.FileSkip -> { p.u16(m.index); FrameType.FILE_SKIP }
        is Message.FileResult -> { p.u16(m.index); p.u8(m.status.code); p.string(m.savedName, Limits.MAX_NAME_BYTES); FrameType.FILE_RESULT }
        Message.Done -> FrameType.DONE
        Message.DoneOk -> FrameType.DONE_OK
        is Message.Cancel -> { p.u8(m.reason.code); FrameType.CANCEL }
        is Message.Error -> { p.u8(m.code.code); FrameType.ERROR }
        Message.KeepAlive -> FrameType.KEEPALIVE
        is Message.Data -> error("unreachable")
    }

    private fun frame(type: Int, payload: ByteArray, off: Int, len: Int) {
        synchronized(lock) {
            header[0] = type.toByte()
            header[1] = (len ushr 24).toByte(); header[2] = (len ushr 16).toByte()
            header[3] = (len ushr 8).toByte(); header[4] = len.toByte()
            // Header and payload are joined so a frame maps onto as few TLS records as possible.
            val out = ByteArray(5 + len)
            System.arraycopy(header, 0, out, 0, 5)
            System.arraycopy(payload, off, out, 5, len)
            output.write(out)
            output.flush()
        }
    }
}

private class PayloadBuilder {
    private var buf = ByteArray(256)
    var size = 0
        private set

    private fun ensure(n: Int) {
        if (size + n > buf.size) buf = buf.copyOf(maxOf(buf.size * 2, size + n))
    }

    fun array() = buf
    fun u8(v: Int) { ensure(1); buf[size++] = v.toByte() }
    fun u16(v: Int) { require(v in 0..0xFFFF); ensure(2); buf[size++] = (v ushr 8).toByte(); buf[size++] = v.toByte() }
    fun i64(v: Long) { ensure(8); for (s in 56 downTo 0 step 8) buf[size++] = (v ushr s).toByte() }
    fun bytes(b: ByteArray) { ensure(b.size); System.arraycopy(b, 0, buf, size, b.size); size += b.size }

    /** Encodes [s] as UTF-8, truncating on a character boundary to fit [maxBytes]. */
    fun string(s: String, maxBytes: Int) {
        val encoded = truncateUtf8(s, maxBytes)
        u16(encoded.size); bytes(encoded)
    }
}

internal fun truncateUtf8(s: String, maxBytes: Int): ByteArray {
    val full = s.toByteArray(StandardCharsets.UTF_8)
    if (full.size <= maxBytes) return full
    val encoder = StandardCharsets.UTF_8.newEncoder()
    val out = ByteBuffer.allocate(maxBytes)
    encoder.encode(CharBuffer.wrap(s), out, true) // stops cleanly on overflow at a char boundary
    return out.array().copyOf(out.position())
}
