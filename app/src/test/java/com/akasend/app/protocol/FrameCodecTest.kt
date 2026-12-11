package com.akasend.app.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.EOFException

class FrameCodecTest {
    private fun encode(vararg m: Message): ByteArray {
        val out = ByteArrayOutputStream()
        val w = FrameWriter(out)
        m.forEach(w::write)
        return out.toByteArray()
    }

    private fun raw(type: Int, payload: ByteArray, declaredLength: Int = payload.size): ByteArray {
        val out = ByteArrayOutputStream()
        DataOutputStream(out).apply { writeByte(type); writeInt(declaredLength); write(payload) }
        return out.toByteArray()
    }

    private fun payload(block: DataOutputStream.() -> Unit): ByteArray =
        ByteArrayOutputStream().also { DataOutputStream(it).block() }.toByteArray()

    private fun assertRejected(bytes: ByteArray) {
        try {
            FrameReader(ByteArrayInputStream(bytes)).read()
            fail("expected rejection")
        } catch (_: ProtocolException) {
        } catch (_: EOFException) {
        }
    }

    @Test fun roundTripAllMessages() {
        val token = ByteArray(Limits.TOKEN_BYTES) { 3 }
        val sha = ByteArray(32) { 5 }
        val data = ByteArray(1000) { it.toByte() }
        val bytes = encode(
            Message.Hello(1, token, "Pixel"),
            Message.HelloOk(1, "Galaxy"),
            Message.Offer(listOf(OfferedFile("a.txt", 10, "text/plain"), OfferedFile("b", Limits.UNKNOWN_SIZE, ""))),
            Message.Accept, Message.Decline(DeclineReason.USER), Message.FileStart(1),
            Message.Data(data, 0, data.size), Message.FileEnd(1, 1000, sha), Message.FileSkip(2),
            Message.FileResult(1, FileStatus.SAVED, "a.txt"), Message.Done, Message.DoneOk,
            Message.Cancel(CancelReason.USER), Message.Error(ErrorCode.INVITATION_USED), Message.KeepAlive,
        )
        val r = FrameReader(ByteArrayInputStream(bytes))
        val hello = r.read() as Message.Hello
        assertArrayEquals(token, hello.token); assertEquals("Pixel", hello.senderName)
        assertEquals("Galaxy", (r.read() as Message.HelloOk).receiverName)
        val offer = r.read() as Message.Offer
        assertEquals(2, offer.files.size); assertEquals(Limits.UNKNOWN_SIZE, offer.files[1].size)
        assertEquals(Message.Accept, r.read())
        assertEquals(DeclineReason.USER, (r.read() as Message.Decline).reason)
        assertEquals(1, (r.read() as Message.FileStart).index)
        val d = r.read() as Message.Data
        assertArrayEquals(data, d.buffer.copyOfRange(d.offset, d.offset + d.length))
        val end = r.read() as Message.FileEnd
        assertEquals(1000L, end.byteCount); assertArrayEquals(sha, end.sha256)
        assertEquals(2, (r.read() as Message.FileSkip).index)
        assertEquals(FileStatus.SAVED, (r.read() as Message.FileResult).status)
        assertEquals(Message.Done, r.read()); assertEquals(Message.DoneOk, r.read())
        assertEquals(CancelReason.USER, (r.read() as Message.Cancel).reason)
        assertEquals(ErrorCode.INVITATION_USED, (r.read() as Message.Error).code)
        assertEquals(Message.KeepAlive, r.read())
    }

    @Test fun rejectsUnknownType() = assertRejected(raw(0x7F, ByteArray(0)))

    @Test fun rejectsOversizedLengthBeforeAllocating() {
        // Declares 2 GiB but sends nothing: must fail on the length check, not by reading/allocating.
        assertRejected(raw(FrameType.DATA, ByteArray(0), Int.MAX_VALUE))
        assertRejected(raw(FrameType.DATA, ByteArray(0), Limits.MAX_CHUNK + 1))
        assertRejected(raw(FrameType.HELLO, ByteArray(0), Limits.MAX_CONTROL_FRAME + 1))
        assertRejected(raw(FrameType.DATA, ByteArray(0), -1))
    }

    @Test fun rejectsTruncatedFrame() = assertRejected(raw(FrameType.FILE_START, byteArrayOf(0), 2))
    @Test fun rejectsTruncatedPayload() = assertRejected(raw(FrameType.FILE_END, payload { writeShort(1); writeLong(5) }))
    @Test fun rejectsTrailingBytes() = assertRejected(raw(FrameType.FILE_START, payload { writeShort(1); writeByte(0) }))
    @Test fun rejectsEmptyData() = assertRejected(raw(FrameType.DATA, ByteArray(0)))

    @Test fun rejectsBadTokenLength() = assertRejected(raw(FrameType.HELLO, payload { writeShort(1); writeByte(8); write(ByteArray(8)); writeShort(0) }))

    @Test fun rejectsInvalidUtf8() = assertRejected(
        raw(FrameType.HELLO_OK, payload { writeShort(1); writeShort(2); write(byteArrayOf(0xC3.toByte(), 0x28)) }),
    )

    @Test fun rejectsOverlongName() {
        val name = ByteArray(Limits.MAX_NAME_BYTES + 1) { 'a'.code.toByte() }
        assertRejected(raw(FrameType.OFFER, payload { writeShort(1); writeShort(name.size); write(name); writeLong(1); writeShort(0) }))
    }

    @Test fun rejectsBadFileCounts() {
        assertRejected(raw(FrameType.OFFER, payload { writeShort(0) }))
        assertRejected(raw(FrameType.OFFER, payload { writeShort(Limits.MAX_FILES + 1) }))
    }

    @Test fun rejectsBadSizes() {
        fun offer(size: Long) = raw(FrameType.OFFER, payload { writeShort(1); writeShort(1); writeByte('a'.code); writeLong(size); writeShort(0) })
        assertRejected(offer(-2))
        assertRejected(offer(Long.MIN_VALUE))
        assertRejected(offer(Limits.MAX_FILE_SIZE + 1))
        FrameReader(ByteArrayInputStream(offer(Limits.MAX_FILE_SIZE))).read()
    }

    @Test fun rejectsOversizedBatch() {
        val n = 5
        assertRejected(raw(FrameType.OFFER, payload {
            writeShort(n)
            repeat(n) { writeShort(1); writeByte('a'.code); writeLong(Limits.MAX_FILE_SIZE); writeShort(0) }
        }))
    }

    @Test fun rejectsNegativeByteCount() = assertRejected(raw(FrameType.FILE_END, payload { writeShort(0); writeLong(-1); write(ByteArray(32)) }))

    @Test fun rejectsUnknownFileStatus() = assertRejected(raw(FrameType.FILE_RESULT, payload { writeShort(0); writeByte(99); writeShort(0) }))

    @Test fun writerTruncatesLongStringsOnCharBoundary() {
        val longName = "é".repeat(300) // 600 bytes
        val bytes = encode(Message.Offer(listOf(OfferedFile(longName, 1, ""))))
        val offer = FrameReader(ByteArrayInputStream(bytes)).read() as Message.Offer
        assertTrue(offer.files[0].name.toByteArray().size <= Limits.MAX_NAME_BYTES)
        assertTrue(offer.files[0].name.all { it == 'é' })
    }
}
