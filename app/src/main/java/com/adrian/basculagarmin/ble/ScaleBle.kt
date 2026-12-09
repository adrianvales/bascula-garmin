package com.adrian.basculagarmin.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.ParcelUuid
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import java.util.UUID
import kotlin.coroutines.resume

class ScaleException(message: String) : Exception(message)

/**
 * Conexión GATT con la báscula. Serializa las escrituras (Android solo admite
 * una operación GATT a la vez), responde solo a los ACK que pide la báscula y
 * deja esperar marcos concretos con [waitFor] / [collect].
 */
@SuppressLint("MissingPermission")
class ScaleBle(private val context: Context, private val log: (String) -> Unit) {
    companion object {
        val SERVICE: UUID = UUID.fromString("0000ffe0-0000-1000-8000-00805f9b34fb")
        val CHAR: UUID = UUID.fromString("0000ffe1-0000-1000-8000-00805f9b34fb")
        val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        private val NAME_HINTS = listOf("sbf", "sanitas", "aicdscale", "bf700", "bf710", "bf800", "libra")
        fun looksLikeScale(name: String?) = name != null && NAME_HINTS.any { name.lowercase().contains(it) }
    }

    private val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    val adapter get() = manager.adapter
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var gatt: BluetoothGatt? = null
    private var chr: BluetoothGattCharacteristic? = null
    private val gattLock = Mutex()
    private var pendingOp: CompletableDeferred<Int>? = null
    private var connectDone: CompletableDeferred<Unit>? = null
    @Volatile
    var connected = false
        private set

    var onLiveWeight: ((Double, Boolean) -> Unit)? = null
    var onDisconnected: (() -> Unit)? = null

    private class Waiter(val pred: (ByteArray) -> Boolean, val onFrame: (ByteArray) -> Boolean, val onError: (Throwable) -> Unit)
    private val waiters = mutableListOf<Waiter>()

    // ------------------------------------------------------------------ escaneo

    /** Busca la báscula (hay que pisarla para que se despierte). */
    suspend fun scan(knownAddress: String?, timeoutMs: Long = 25_000): BluetoothDevice {
        val scanner = adapter?.bluetoothLeScanner ?: throw ScaleException("Bluetooth apagado")
        return try {
            withTimeout(timeoutMs) {
                suspendCancellableCoroutine { cont ->
                    val cb = object : ScanCallback() {
                        override fun onScanResult(callbackType: Int, result: ScanResult) {
                            val dev = result.device
                            val name = result.scanRecord?.deviceName ?: dev.name
                            val hasService = result.scanRecord?.serviceUuids?.contains(ParcelUuid(SERVICE)) == true
                            val match = if (knownAddress != null) dev.address == knownAddress else looksLikeScale(name) || hasService
                            if (match && cont.isActive) {
                                log("encontrada: ${name ?: "?"} ${dev.address}")
                                try { scanner.stopScan(this) } catch (_: Exception) {}
                                cont.resume(dev)
                            }
                        }
                        override fun onScanFailed(errorCode: Int) {
                            if (cont.isActive) cont.resumeWith(Result.failure(ScaleException("Fallo al buscar ($errorCode)")))
                        }
                    }
                    val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
                    scanner.startScan(null, settings, cb)
                    cont.invokeOnCancellation { try { scanner.stopScan(cb) } catch (_: Exception) {} }
                }
            }
        } catch (e: TimeoutCancellationException) {
            throw ScaleException("No encuentro la báscula. Písala para que se encienda y vuelve a probar.")
        }
    }

    // ------------------------------------------------------------------ conexión

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                log("GATT conectado")
                connected = true
                g.discoverServices()
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
                log("desconectada (estado $status)")
                val wasConnected = connected
                connected = false
                connectDone?.completeExceptionally(ScaleException("No se pudo conectar ($status). Vuelve a pisar la báscula."))
                pendingOp?.completeExceptionally(ScaleException("La báscula se desconectó"))
                failWaiters(ScaleException("La báscula se desconectó"))
                try { g.close() } catch (_: Exception) {}
                if (gatt === g) gatt = null
                if (wasConnected) onDisconnected?.invoke()
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            val c = g.getService(SERVICE)?.getCharacteristic(CHAR)
            if (c == null) {
                connectDone?.completeExceptionally(ScaleException("Este aparato no tiene el servicio de la báscula (FFE0)"))
                return
            }
            chr = c
            connectDone?.complete(Unit)
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            pendingOp?.complete(status)
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            pendingOp?.complete(status)
        }

        @Deprecated("API < 33")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < 33) @Suppress("DEPRECATION") c.value?.let { onFrame(it.copyOf()) }
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            if (Build.VERSION.SDK_INT >= 33) onFrame(value.copyOf())
        }
    }

    suspend fun connect(device: BluetoothDevice) {
        val done = CompletableDeferred<Unit>()
        connectDone = done
        gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
        try {
            withTimeout(15_000) { done.await() }
        } catch (e: TimeoutCancellationException) {
            disconnect()
            throw ScaleException("La báscula no responde. Písala otra vez y reintenta.")
        }
        // Activar notificaciones
        val g = gatt ?: throw ScaleException("Conexión perdida")
        val c = chr ?: throw ScaleException("Característica no encontrada")
        g.setCharacteristicNotification(c, true)
        val desc = c.getDescriptor(CCCD) ?: throw ScaleException("La báscula no admite notificaciones")
        val value = if (c.properties and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0 &&
            c.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY == 0)
            BluetoothGattDescriptor.ENABLE_INDICATION_VALUE else BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        gattOp("CCCD") {
            if (Build.VERSION.SDK_INT >= 33) g.writeDescriptor(desc, value) == BluetoothGatt.GATT_SUCCESS
            else @Suppress("DEPRECATION") run { desc.value = value; g.writeDescriptor(desc) }
        }
        delay(150)
    }

    fun disconnect() {
        val g = gatt ?: return
        try { g.disconnect() } catch (_: Exception) {}
        scope.launch { delay(600); try { g.close() } catch (_: Exception) {}; if (gatt === g) gatt = null }
        connected = false
    }

    fun close() { disconnect(); scope.cancel() }

    // ------------------------------------------------------------------ E/S

    private suspend fun gattOp(what: String, start: () -> Boolean) = gattLock.withLock {
        val op = CompletableDeferred<Int>()
        pendingOp = op
        var ok = false
        for (attempt in 0 until 3) {
            if (start()) { ok = true; break }
            delay(80) // el stack aún está ocupado; reintentar
        }
        if (!ok) throw ScaleException("No se pudo escribir ($what)")
        val status = try { withTimeout(5_000) { op.await() } } catch (e: TimeoutCancellationException) {
            throw ScaleException("La báscula no confirmó ($what)")
        }
        if (status != BluetoothGatt.GATT_SUCCESS) throw ScaleException("Error GATT $status ($what)")
    }

    suspend fun write(data: ByteArray) {
        val g = gatt ?: throw ScaleException("No conectada")
        val c = chr ?: throw ScaleException("No conectada")
        log("→ " + data.hex())
        gattOp("%02x".format(data[1].toInt() and 0xFF)) {
            if (Build.VERSION.SDK_INT >= 33)
                g.writeCharacteristic(c, data, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == BluetoothGatt.GATT_SUCCESS
            else @Suppress("DEPRECATION") run {
                c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                c.value = data
                g.writeCharacteristic(c)
            }
        }
    }

    private fun onFrame(d: ByteArray) {
        log("← " + d.hex())
        if (Protocol.needsAck(d)) scope.launch { try { write(Protocol.ack(d)) } catch (e: Exception) { log("ACK: ${e.message}") } }
        if (d.size >= 5 && Protocol.u8(d, 0) == Protocol.START && Protocol.u8(d, 1) == Protocol.WEIGHT)
            onLiveWeight?.invoke(Protocol.be16(d, 3) * 0.05, Protocol.u8(d, 2) == 0)
        val snapshot = synchronized(waiters) { waiters.toList() }
        for (w in snapshot) if (w.pred(d)) {
            val finished = w.onFrame(d)
            if (finished) synchronized(waiters) { waiters.remove(w) }
        }
    }

    private fun failWaiters(e: Throwable) {
        val all = synchronized(waiters) { waiters.toList().also { waiters.clear() } }
        all.forEach { it.onError(e) }
    }

    private fun add(w: Waiter) = synchronized(waiters) { waiters.add(w) }
    private fun remove(w: Waiter) = synchronized(waiters) { waiters.remove(w) }

    /** Prepara la espera de un marco ANTES de escribir, para no perderlo. */
    fun expectFrame(pred: (ByteArray) -> Boolean): Pending<ByteArray> {
        val d = CompletableDeferred<ByteArray>()
        val w = Waiter(pred, { d.complete(it); true }, { d.completeExceptionally(it) })
        add(w)
        return Pending(d) { remove(w) }
    }

    /** Recoge marcos multiparte de un comando hasta que parte actual == total. */
    fun expectParts(cmd: Int): Pending<List<ByteArray>> {
        val d = CompletableDeferred<List<ByteArray>>()
        val frames = mutableListOf<ByteArray>()
        val w = Waiter({ it.size >= 4 && Protocol.u8(it, 0) == Protocol.START && Protocol.u8(it, 1) == cmd }, {
            frames += it
            val done = Protocol.u8(it, 3) == Protocol.u8(it, 2)
            if (done) d.complete(frames.toList())
            done
        }, { d.completeExceptionally(it) })
        add(w)
        return Pending(d) { remove(w) }
    }

    class Pending<T>(private val d: CompletableDeferred<T>, private val cancelFn: () -> Unit) {
        suspend fun await(timeoutMs: Long, what: String): T = try {
            withTimeout(timeoutMs) { d.await() }
        } catch (e: TimeoutCancellationException) {
            cancelFn(); throw ScaleException("La báscula no respondió ($what)")
        }
        fun cancel() = cancelFn()
    }

    /** Escribe un comando y espera el ACK de la báscula para ese comando. */
    suspend fun request(data: ByteArray, ackCmd: Int, timeoutMs: Long = 8_000): ByteArray {
        val p = expectFrame { Protocol.isScaleAck(it, ackCmd) }
        try { write(data) } catch (e: Exception) { p.cancel(); throw e }
        return p.await(timeoutMs, "%02x".format(ackCmd))
    }
}

fun ByteArray.hex(): String = joinToString("") { "%02x".format(it.toInt() and 0xFF) }
