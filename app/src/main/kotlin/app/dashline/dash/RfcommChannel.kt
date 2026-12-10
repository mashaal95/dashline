package app.dashline.dash

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import app.dashline.core.Logger
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

/** A [ByteChannel] over Bluetooth RFCOMM (SPP) to the paired dash. Moves bytes; no protocol. */
class RfcommChannel(private val onConnected: (String) -> Unit = {}) : ByteChannel {
    private var socket: BluetoothSocket? = null
    private var input: InputStream? = null
    private var output: OutputStream? = null
    // close() must interrupt BluetoothSocket.connect() as well as established streams.
    @Volatile private var connectingSocket: BluetoothSocket? = null
    @Volatile private var cancelled = false

    @SuppressLint("MissingPermission") // BLUETOOTH_CONNECT is granted before a ride can start
    override fun open() {
        cancelled = false
        val adapter = BluetoothAdapter.getDefaultAdapter() ?: error("no Bluetooth adapter")
        if (!adapter.isEnabled) throw IOException("Bluetooth is off")
        val candidates = pairedDashes(adapter)
        if (candidates.isEmpty()) error("dash (YCCU…) is not paired")
        var lastError: Throwable? = null
        for (dash in candidates) {
            if (cancelled) throw IOException("RFCOMM connection cancelled")
            var attempt: BluetoothSocket? = null
            try {
                val s = dash.createInsecureRfcommSocketToServiceRecord(SPP_UUID)
                attempt = s
                connectingSocket = s
                if (cancelled) throw IOException("RFCOMM connection cancelled")
                s.connect()
                if (cancelled) throw IOException("RFCOMM connection cancelled")
                socket = s
                input = s.inputStream
                output = s.outputStream
                connectingSocket = null
                Logger.d("rfcomm: connected to ${dash.name}")
                onConnected(dash.name ?: "Bike")
                return
            } catch (t: Throwable) {
                lastError = t
                runCatching { attempt?.close() }
                connectingSocket = null
                if (cancelled) throw IOException("RFCOMM connection cancelled", t)
            }
        }
        throw lastError ?: IllegalStateException("no dash connectable")
    }

    override fun write(bytes: ByteArray) {
        val out = output ?: error("channel not open")
        out.write(bytes)
        out.flush()
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        (input ?: error("channel not open")).read(buffer, offset, length)

    override fun close() {
        cancelled = true
        runCatching { connectingSocket?.close() }
        runCatching { socket?.close() }
        connectingSocket = null
        socket = null; input = null; output = null
    }

    companion object {
        // NaviLite SPP service UUID (0x7220).
        val SPP_UUID: UUID = UUID.fromString("00007220-0000-1000-8000-00805F9B34FB")

        fun isDash(name: String?): Boolean = name != null && (name.startsWith("YCCU") || name.contains("CCU"))

        /** Paired dashes, real bikes before dev/test emulators. */
        @SuppressLint("MissingPermission")
        fun pairedDashes(adapter: BluetoothAdapter): List<BluetoothDevice> = adapter.bondedDevices
            .filter { isDash(it.name) }
            .sortedBy { d -> val n = d.name?.lowercase().orEmpty(); if ("dev" in n || "test" in n) 1 else 0 }
    }
}
