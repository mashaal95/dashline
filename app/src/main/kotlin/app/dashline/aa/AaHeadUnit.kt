package app.dashline.aa

import android.content.Context
import android.util.Log

/**
 * A minimal Android Auto head unit: one H.264 video sink, the sensors and input the phone insists
 * on, a system-sounds sink it requires, and the instrument-cluster navigation channel. It declares
 * a motorcycle, so the phone keeps its own microphone and plays guidance on the phone (helmet).
 */
class AaHeadUnit(
    private val context: Context,
    private val video: AaVideoDecoder,
    /** Android Auto's density, i.e. the user's scale setting; read once per session. */
    private val density: Int = DENSITY,
    /** Whether Maps should draw its dark night map; asked once per session, then pushed on change. */
    private val night: () -> Boolean = { false },
    private val onNavigation: (AaNavigation) -> Unit = {},
) {
    @Volatile private var nightRequested = false
    @Volatile private var lastNight: Boolean? = null
    @Volatile private var transport: AaTransport? = null
    private val sessions = HashMap<Int, Int>()

    /** Runs one projection session until the phone disconnects or [stop] is called. */
    fun run() {
        val t = AaTransport(context)
        transport = t
        try {
            t.connect(CONNECT_TIMEOUT_MS)
            Log.i(TAG, "aa: connected to the head unit server; handshaking")
            t.handshake()
            Log.i(TAG, "aa: TLS up")
            connected = true
            while (true) {
                val m = t.receive()
                if (!dispatch(t, m)) break
            }
        } finally {
            connected = false
            videoStarted = false
            transport = null
            t.close()
            video.stop()
        }
    }

    /** Re-sends the night-mode sensor if it changed and the phone has subscribed to it. */
    fun refreshNight() {
        val t = transport ?: return
        if (!nightRequested) return
        val now = night()
        if (now == lastNight) return
        lastNight = now
        runCatching { t.send(CH_SENSOR, SENSOR_BATCH, ProtoWriter().message(10) { bool(1, now) }.toByteArray()) }
    }

    /** Says goodbye first so the phone ends its side cleanly and accepts a reconnect at once. */
    fun stop() {
        val t = transport ?: return
        Thread {
            runCatching { t.send(CH_CONTROL, CONTROL_BYEBYE_REQUEST, ProtoWriter().int(1, BYEBYE_USER_SELECTION).toByteArray()) }
            runCatching { Thread.sleep(300) }
            t.close()
        }.start()
    }

    /** True once the TLS session with the phone is up. */
    @Volatile var connected = false
        private set

    /** True once the phone has started sending video. */
    @Volatile var videoStarted = false
        private set

    private fun dispatch(t: AaTransport, m: AaTransport.Message): Boolean {
        if (m.channel != CH_CONTROL && m.isControlType && m.id == CONTROL_CHANNEL_OPEN_REQUEST) {
            Log.d(TAG, "aa: open channel ${m.channel}")
            t.send(m.channel, CONTROL_CHANNEL_OPEN_RESPONSE, ProtoWriter().int(1, 0).toByteArray(), control = true)
            return true
        }
        when (m.channel) {
            CH_CONTROL -> return control(t, m)
            CH_SENSOR -> sensor(t, m)
            CH_VIDEO -> media(t, m, isVideo = true)
            CH_AUDIO_SYSTEM -> media(t, m, isVideo = false)
            CH_INPUT -> if (m.id == INPUT_KEY_BINDING_REQUEST) {
                t.send(CH_INPUT, INPUT_KEY_BINDING_RESPONSE, ProtoWriter().int(1, 0).toByteArray())
            }
            CH_NAVIGATION -> AaNavigation.parse(m)?.let { onNavigation(it) }
            else -> Log.d(TAG, "aa: unhandled channel ${m.channel} id=${m.id}")
        }
        return true
    }

    private fun control(t: AaTransport, m: AaTransport.Message): Boolean {
        when (m.id) {
            CONTROL_SERVICE_DISCOVERY_REQUEST -> {
                Log.i(TAG, "aa: service discovery from '${m.proto().string(5) ?: "?"}'")
                t.send(CH_CONTROL, CONTROL_SERVICE_DISCOVERY_RESPONSE, discoveryResponse())
            }
            CONTROL_PING_REQUEST -> t.send(CH_CONTROL, CONTROL_PING_RESPONSE,
                ProtoWriter().varint(1, m.proto().long(1) ?: System.nanoTime()).toByteArray())
            CONTROL_AUDIO_FOCUS_REQUEST -> {
                val state = when (m.proto().int(1)) {
                    AUDIO_FOCUS_GAIN -> AUDIO_FOCUS_STATE_GAIN
                    AUDIO_FOCUS_RELEASE -> AUDIO_FOCUS_STATE_LOSS
                    else -> AUDIO_FOCUS_STATE_GAIN_TRANSIENT
                }
                t.send(CH_CONTROL, CONTROL_AUDIO_FOCUS_NOTIFICATION, ProtoWriter().int(1, state).bool(2, false).toByteArray())
            }
            CONTROL_NAV_FOCUS_REQUEST -> t.send(CH_CONTROL, CONTROL_NAV_FOCUS_NOTIFICATION,
                ProtoWriter().int(1, NAV_FOCUS_PROJECTED).toByteArray())
            CONTROL_BYEBYE_REQUEST -> {
                Log.i(TAG, "aa: phone said bye (reason ${m.proto().int(1)})")
                t.send(CH_CONTROL, CONTROL_BYEBYE_RESPONSE, ByteArray(0))
                return false
            }
            CONTROL_BYEBYE_RESPONSE -> return false
            else -> Log.d(TAG, "aa: control id=${m.id}")
        }
        return true
    }

    private fun sensor(t: AaTransport, m: AaTransport.Message) {
        if (m.id != SENSOR_REQUEST) return
        val type = m.proto().int(1) ?: return
        t.send(CH_SENSOR, SENSOR_RESPONSE, ProtoWriter().int(1, 0).toByteArray())
        val batch = when (type) {
            SENSOR_DRIVING_STATUS -> ProtoWriter().message(13) { int(1, 0) } // unrestricted
            SENSOR_NIGHT_MODE -> {
                nightRequested = true
                val now = night()
                lastNight = now
                ProtoWriter().message(10) { bool(1, now) }
            }
            else -> return
        }
        t.send(CH_SENSOR, SENSOR_BATCH, batch.toByteArray())
    }

    private fun media(t: AaTransport, m: AaTransport.Message, isVideo: Boolean) {
        when (m.id) {
            MEDIA_SETUP -> t.send(m.channel, MEDIA_CONFIG, ProtoWriter()
                .int(1, CONFIG_STATUS_READY).int(2, MAX_UNACKED).int(3, 0).toByteArray())
            MEDIA_START -> {
                sessions[m.channel] = m.proto().int(1) ?: 0
                if (isVideo) {
                    Log.i(TAG, "aa: video started")
                    video.start()
                    videoStarted = true
                    sendVideoFocus(t)
                }
            }
            MEDIA_STOP -> if (isVideo) {
                Log.i(TAG, "aa: video stopped")
                videoStarted = false
            }
            MEDIA_VIDEO_FOCUS_REQUEST -> sendVideoFocus(t)
            MEDIA_DATA, MEDIA_CODEC_CONFIG -> {
                if (isVideo) {
                    // DATA carries an 8-byte timestamp before the H.264 access unit; CODEC_CONFIG doesn't.
                    val skip = if (m.id == MEDIA_DATA) 8 else 0
                    video.feed(m.payload, m.payloadOffset + skip, m.id == MEDIA_CODEC_CONFIG)
                }
                t.send(m.channel, MEDIA_ACK, ProtoWriter().int(1, sessions[m.channel] ?: 0).int(2, 1).toByteArray())
            }
            else -> Log.d(TAG, "aa: media ch=${m.channel} id=${m.id}")
        }
    }

    private fun sendVideoFocus(t: AaTransport) =
        t.send(CH_VIDEO, MEDIA_VIDEO_FOCUS_NOTIFICATION, ProtoWriter().int(1, VIDEO_FOCUS_PROJECTED).bool(2, false).toByteArray())

    private fun discoveryResponse(): ByteArray = ProtoWriter()
        .message(1) {
            int(1, CH_SENSOR)
            message(2) {
                message(1) { int(1, SENSOR_DRIVING_STATUS) }
                message(1) { int(1, SENSOR_NIGHT_MODE) }
            }
        }
        .message(1) {
            int(1, CH_VIDEO)
            message(3) {
                int(1, CODEC_H264_BP)
                message(4) {
                    int(1, VIDEO_800x480)
                    int(2, VIDEO_FPS_30)
                    int(3, AaVideoDecoder.WIDTH_MARGIN)
                    int(4, AaVideoDecoder.HEIGHT_MARGIN)
                    int(5, density)
                }
            }
        }
        .message(1) {
            int(1, CH_INPUT)
            message(4) { message(2) { int(1, AaVideoDecoder.WIDTH); int(2, AaVideoDecoder.HEIGHT) } }
        }
        .message(1) {
            int(1, CH_AUDIO_SYSTEM)
            message(3) {
                int(1, CODEC_AUDIO_PCM)
                int(2, AUDIO_STREAM_SYSTEM)
                message(3) { int(1, 16000); int(2, 16); int(3, 1) }
            }
        }
        .message(1) {
            int(1, CH_NAVIGATION)
            message(8) { int(1, 500); int(2, NAV_CLUSTER_ENUM) }
        }
        .string(2, MAKE).string(3, MODEL).string(4, YEAR).string(5, VEHICLE_ID)
        .string(7, HU_MAKE).string(8, HU_MODEL).string(9, "1").string(10, "1.0")
        .bool(11, false)
        .string(14, "Dashline")
        .message(17) {
            string(1, MAKE); string(2, MODEL); string(3, YEAR); string(4, VEHICLE_ID)
            string(5, HU_MAKE); string(6, HU_MODEL); string(7, "1"); string(8, "1.0")
            int(9, VEHICLE_TYPE_MOTORCYCLE)
        }
        .toByteArray()

    companion object {
        private const val TAG = "Dashline"
        private const val CONNECT_TIMEOUT_MS = 1_000

        const val CH_CONTROL = 0
        const val CH_SENSOR = 1
        const val CH_VIDEO = 2
        const val CH_INPUT = 3
        const val CH_AUDIO_SYSTEM = 5
        const val CH_NAVIGATION = 10

        const val CONTROL_SERVICE_DISCOVERY_REQUEST = 5
        const val CONTROL_SERVICE_DISCOVERY_RESPONSE = 6
        const val CONTROL_CHANNEL_OPEN_REQUEST = 7
        const val CONTROL_CHANNEL_OPEN_RESPONSE = 8
        const val CONTROL_PING_REQUEST = 11
        const val CONTROL_PING_RESPONSE = 12
        const val CONTROL_NAV_FOCUS_REQUEST = 13
        const val CONTROL_NAV_FOCUS_NOTIFICATION = 14
        const val CONTROL_BYEBYE_REQUEST = 15
        const val CONTROL_BYEBYE_RESPONSE = 16
        const val CONTROL_AUDIO_FOCUS_REQUEST = 18
        const val CONTROL_AUDIO_FOCUS_NOTIFICATION = 19

        const val MEDIA_DATA = 0
        const val MEDIA_CODEC_CONFIG = 1
        const val MEDIA_SETUP = 0x8000
        const val MEDIA_START = 0x8001
        const val MEDIA_STOP = 0x8002
        const val MEDIA_CONFIG = 0x8003
        const val MEDIA_ACK = 0x8004
        const val MEDIA_VIDEO_FOCUS_REQUEST = 0x8007
        const val MEDIA_VIDEO_FOCUS_NOTIFICATION = 0x8008

        const val SENSOR_REQUEST = 0x8001
        const val SENSOR_RESPONSE = 0x8002
        const val SENSOR_BATCH = 0x8003
        const val SENSOR_NIGHT_MODE = 10
        const val SENSOR_DRIVING_STATUS = 13

        const val INPUT_KEY_BINDING_REQUEST = 0x8002
        const val INPUT_KEY_BINDING_RESPONSE = 0x8003

        const val CODEC_AUDIO_PCM = 1
        const val CODEC_H264_BP = 3
        const val VIDEO_800x480 = 1
        const val VIDEO_FPS_30 = 2
        const val AUDIO_STREAM_SYSTEM = 2
        const val NAV_CLUSTER_ENUM = 2
        const val CONFIG_STATUS_READY = 2
        const val MAX_UNACKED = 4
        const val VIDEO_FOCUS_PROJECTED = 1
        const val NAV_FOCUS_PROJECTED = 2
        const val AUDIO_FOCUS_GAIN = 1
        const val AUDIO_FOCUS_RELEASE = 4
        const val AUDIO_FOCUS_STATE_GAIN = 1
        const val AUDIO_FOCUS_STATE_GAIN_TRANSIENT = 2
        const val AUDIO_FOCUS_STATE_LOSS = 3

        /**
         * Higher density = bigger text and buttons. The 800x400 picture is shrunk to 60% for the
         * dash, so Android Auto's usual 160 reads tiny (the first test used 140).
         */
        const val DENSITY = 220
        const val VEHICLE_TYPE_MOTORCYCLE = 3
        const val BYEBYE_USER_SELECTION = 1
        private const val MAKE = "Yamaha"
        private const val MODEL = "MT-07"
        private const val YEAR = "2025"
        private const val VEHICLE_ID = "dashline"
        private const val HU_MAKE = "Dashline"
        private const val HU_MODEL = "Dashline"
    }
}
