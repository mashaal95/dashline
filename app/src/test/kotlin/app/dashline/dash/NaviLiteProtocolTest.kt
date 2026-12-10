package app.dashline.dash

import app.dashline.testing.Golden
import app.dashline.testing.hex
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Fingerprints the NaviLite wire format: CRC, frame layout, parsing, auth, handshake. */
@RunWith(RobolectricTestRunner::class)
class NaviLiteProtocolTest {
    @org.junit.Before fun noRoute() = app.dashline.nav.NavigationState.clear()

    @Test
    fun crc32Mpeg2_matchesTheStandardCheckValue() {
        // CRC-32/MPEG-2 check value for "123456789".
        assertEquals(0x0376E6E7, Crc32Mpeg2.compute("123456789".encodeToByteArray()))
        assertEquals(-1, Crc32Mpeg2.compute(ByteArray(0)))
        val data = ByteArray(300) { (it * 7).toByte() }
        val split = Crc32Mpeg2.update(Crc32Mpeg2.update(Crc32Mpeg2.INIT, data, 0, 100), data, 100, 200)
        assertEquals(Crc32Mpeg2.compute(data), split)
    }

    @Test
    fun frameBytes_areStable() {
        val frames = listOf(
            "esn-ack" to NaviLiteCodec.build(FRAME_TYPE_PHONE, ServiceType.ESN_ACK, PDT_VALUE, byteArrayOf(1, 0)),
            "auth-request" to NaviLiteCodec.build(FRAME_TYPE_PHONE, ServiceType.AUTH_REQUEST, PDT_POINTER, byteArrayOf(0x1c, 0x07, 0, 1, 0, 0, 0, 0)),
            "image-stopped-empty" to NaviLiteCodec.build(FRAME_TYPE_PHONE, ServiceType.IMAGE_STOPPED, PDT_VALUE, ByteArray(0)),
            "road-utf8" to NaviLiteCodec.build(FRAME_TYPE_PHONE, ServiceType.CUR_ROAD_NAME, PDT_POINTER, "Straße 5".encodeToByteArray()),
            "image" to NaviLiteCodec.build(FRAME_TYPE_PHONE, ServiceType.IMAGE, PDT_POINTER, 3 + 6) { out, at ->
                out[at] = 3; out[at + 1] = 0x34; out[at + 2] = 0x12
                byteArrayOf(-1, -40, 1, 2, -1, -39).copyInto(out, at + 3)
            },
        )
        Golden.check("navilite-frames", frames.joinToString("\n") { (name, bytes) -> "$name ${bytes.hex()}" })
    }

    @Test
    fun lambdaAndArrayBuilders_agree() {
        val payload = ByteArray(1000) { it.toByte() }
        assertArrayEquals(
            NaviLiteCodec.build(FRAME_TYPE_PHONE, ServiceType.IMAGE, PDT_POINTER, payload),
            NaviLiteCodec.build(FRAME_TYPE_PHONE, ServiceType.IMAGE, PDT_POINTER, payload.size) { out, at -> payload.copyInto(out, at) },
        )
    }

    @Test
    fun frameReader_parsesSplitReadsAndResyncsAfterNoise() {
        val dash = FakeDash()
        dash.open()
        val reader = FrameReader(dash)
        assertEquals(ServiceType.ESN_UPDATE, reader.next().serviceType)

        val big = ByteArray(40_000) { (it % 251).toByte() } // bigger than the reader's 16 KB start buffer
        val frame = NaviLiteCodec.build(FRAME_TYPE_PHONE, ServiceType.TBT_LIST_DATA, PDT_POINTER, big)
        dash.pushRaw(byteArrayOf(0x00, 0x6e, 0x41, 0x13, 0x7f)) // noise, including a partial magic
        frame.toList().chunked(777).forEach { dash.pushRaw(it.toByteArray()) }
        dash.push(ServiceType.IMAGE_ACK, byteArrayOf(5, 0))

        val f = reader.next()
        assertEquals(ServiceType.TBT_LIST_DATA, f.serviceType)
        assertArrayEquals(big, f.payload)
        val ack = reader.next()
        assertEquals(ServiceType.IMAGE_ACK, ack.serviceType)
        assertArrayEquals(byteArrayOf(5, 0), ack.payload)
    }

    @Test
    fun auth_deobfuscatesPartNumberAndNonce() {
        val clear = "006-B3952-01".encodeToByteArray() + byteArrayOf(9, 8, 7, 6)
        val sec = ByteArray(clear.size) { (clear[it].toInt() xor 0x0a).toByte() }
        assertEquals("006-B3952-01", Auth.partNumber(sec))
        assertArrayEquals(byteArrayOf(9, 8, 7, 6), Auth.secDataAckPayload(sec))
    }

    @Test
    fun displaySize_followsPartNumber() {
        assertEquals(DashSize(480, 234), NaviLiteDisplay.forCcuPartNumber("006-B3952-00"))
        assertEquals(DashSize(480, 240), NaviLiteDisplay.forCcuPartNumber("B7N-H3580-00"))
        assertEquals(DashSize(480, 240), NaviLiteDisplay.forCcuPartNumber(""))
    }

    @Test
    fun handshake_transcriptIsStable() {
        val dash = FakeDash(partNumber = "006-B3952-01", nonce = byteArrayOf(0x0a, 0x0b, 0x0c, 0x0d))
        dash.open()
        val size = Handshake(dash, FrameReader(dash)).perform()
        assertEquals(DashSize(480, 234), size)
        // The nonce is echoed in the clear.
        assertArrayEquals(byteArrayOf(0x0a, 0x0b, 0x0c, 0x0d), dash.sent.first { it.service == ServiceType.SEC_DATA_ACK }.payload)
        assertEquals(setOf(FRAME_TYPE_PHONE), dash.sent.map { it.frameType }.toSet())
        Golden.check("handshake-transcript", dash.sent.joinToString("\n"))
    }
}
