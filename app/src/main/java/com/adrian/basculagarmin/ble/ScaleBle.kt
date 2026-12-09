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
 * Conexión GATT genérica con la báscula. Serializa las operaciones (Android
 * solo admite una a la vez) y deja esperar notificaciones concretas.
 */
@SuppressLint("MissingPermission")
class ScaleBle(private val context: Context, private val log: (String) -> Unit) {
    companion object {
        val CCCD: UUID = uuid16(0x2902)
        /** Servicios por los que reconocemos una báscula aunque no anuncie nombre. */
        val SCALE_SERVICES = listOf(uuid16(0xFFE0), uuid16(0x181D), uuid16(0x181B), uuid16(0x181C))
        private val NAME_HINTS = listOf("sbf", "sanitas", "aicdscale", "bf7", "bf8", "bf9", "bf6", "bf5", "bf1", "libra")
        fun looksLikeScale(name: String?) = name != null && NAME_HINTS.any { name.lowercase().contains(it) }
    }

    private val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    val adapter get() = manager.adapter
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var gatt: BluetoothGatt? = null
    private val gattLock = Mutex()
    private var pendingOp: CompletableDeferred<Int>? = null
    private var connectDone: CompletableDeferred<Unit>? = null

    @Volatile
    var connected = false
        private set
    var deviceName: String? = null
        private set

    /** Se llama con cada notificación/indicación (característica, datos). */
    val listeners = mutableListOf<(UUID, ByteArray) -> Unit>()
    var onDisconnected: (() -> Unit)? = null

    private class Waiter(val pred: (UUID, ByteArray) -> Boolean, val onFrame: (UUID, ByteArray) -> Boolean, val onError: (Throwable) -> Unit)
    private val waiters = mutableListOf<Waiter>()

    // ------------------------------------------------------------------ escaneo

    /** Busca la báscula (hay que pisarla para que se despierte). */
    suspend fun scan(knownAddress: String?, timeoutMs: Long = 25_000): BluetoothDevice {
        val ad = adapter ?: throw ScaleException("Este móvil no tiene Bluetooth")
        val scanner = ad.bluetoothLeScanner ?: throw ScaleException("Bluetooth apagado")
        val bondedScales = try {
            ad.bondedDevices.filter { looksLikeScale(it.name) }.map { it.address }.toSet()
        } catch (e: Exception) { emptySet() }
        if (bondedScales.isNotEmpty()) log("emparejadas en el sistema: $bondedScales")
        // Si ya está conectada al móvil (sistema u otra app) no anuncia: usarla directamente.
        val alreadyConnected = try {
            manager.getConnectedDevices(BluetoothProfile.GATT)
                .firstOrNull { (knownAddress != null && it.address == knownAddress) || looksLikeScale(it.name) || it.address in bondedScales }
        } catch (e: Exception) { null }
        if (alreadyConnected != null) {
            log("ya conectada al sistema: ${alreadyConnected.name} ${alreadyConnected.address}")
            deviceName = try { alreadyConnected.name } catch (e: Exception) { null }
            return alreadyConnected
        }
        // Emparejada pero sin anunciarse: tras unos segundos de búsqueda, intentar conexión directa.
        val fallback = try {
            ad.bondedDevices.firstOrNull { (knownAddress != null && it.address == knownAddress) || it.address in bondedScales }
        } catch (e: Exception) { null }
        return try {
            withTimeout(if (fallback != null) 8_000 else timeoutMs) {
                suspendCancellableCoroutine { cont ->
                    val cb = object : ScanCallback() {
                        override fun onScanResult(callbackType: Int, result: ScanResult) {
                            val dev = result.device
                            val name = result.scanRecord?.deviceName ?: try { dev.name } catch (e: Exception) { null }
                            val uuids = result.scanRecord?.serviceUuids.orEmpty()
                            val hasService = SCALE_SERVICES.any { uuids.contains(ParcelUuid(it)) }
                            val match = if (knownAddress != null) dev.address == knownAddress
                            else looksLikeScale(name) || hasService || dev.address in bondedScales
                            if (match && cont.isActive) {
                                log("encontrada: ${name ?: "?"} ${dev.address}")
                                deviceName = name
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
            if (fallback != null) {
                log("no se anuncia; conexión directa a la emparejada ${fallback.address}")
                deviceName = try { fallback.name } catch (e2: Exception) { null }
                return fallback
            }
            throw ScaleException("No encuentro la báscula. Písala para que se encienda y vuelve a probar. Si HealthForYou está abierta en otro móvil o tablet, ciérrala.")
        }
    }

    // ------------------------------------------------------------------ conexión

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                log("GATT conectado (vínculo ${g.device.bondState})")
                if (connected) return // callback repetido de la misma conexión
                connected = true
                scope.launch { discover(g) }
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
            log("servicios ($status): " + g.services.joinToString { s -> short(s.uuid) })
            if (g.services.isNotEmpty()) connectDone?.complete(Unit)
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            pendingOp?.complete(status)
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            pendingOp?.complete(status)
        }

        @Deprecated("API < 33")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < 33) @Suppress("DEPRECATION") c.value?.let { onFrame(c.uuid, it.copyOf()) }
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            if (Build.VERSION.SDK_INT >= 33) onFrame(c.uuid, value.copyOf())
        }
    }

    /**
     * Descubre servicios con reintentos. Con básculas emparejadas Android cifra
     * el enlace justo al conectar y una búsqueda lanzada demasiado pronto se pierde.
     */
    private suspend fun discover(g: BluetoothGatt) {
        val bonded = g.device.bondState == BluetoothDevice.BOND_BONDED
        delay(if (bonded) 1_600 else 400)
        try { g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH) } catch (_: Exception) {}
        for (attempt in 1..4) {
            if (connectDone?.isCompleted != false || !connected) return
            if (attempt == 3) {
                // Caché GATT de Android desfasada: forzar recarga (método oculto, puede no existir)
                try {
                    val ok = g.javaClass.getMethod("refresh").invoke(g) as? Boolean
                    log("refresco de caché GATT: $ok"); delay(800)
                } catch (e: Exception) { log("sin refresco de caché") }
            }
            val ok = try { g.discoverServices() } catch (e: Exception) { false }
            log("buscando servicios (intento $attempt): $ok")
            for (i in 0 until 50) { if (connectDone?.isCompleted != false) return; delay(100) }
        }
    }

    suspend fun connect(device: BluetoothDevice) {
        val done = CompletableDeferred<Unit>()
        connectDone = done
        if (deviceName == null) deviceName = try { device.name } catch (e: Exception) { null }
        connected = false
        gatt?.let { try { it.close() } catch (_: Exception) {} }
        gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
        try {
            withTimeout(35_000) { done.await() }
        } catch (e: TimeoutCancellationException) {
            disconnect()
            throw ScaleException("La báscula no responde. Písala otra vez y reintenta.")
        }
    }

    fun hasService(svc: UUID): Boolean = gatt?.getService(svc) != null
    private fun chr(svc: UUID, c: UUID): BluetoothGattCharacteristic? = gatt?.getService(svc)?.getCharacteristic(c)
    fun hasChar(svc: UUID, c: UUID): Boolean = chr(svc, c) != null

    /** Activa notificaciones o indicaciones. Devuelve false si la característica no existe. */
    suspend fun enableNotify(svc: UUID, c: UUID): Boolean {
        val g = gatt ?: throw ScaleException("Conexión perdida")
        val ch = chr(svc, c) ?: return false
        g.setCharacteristicNotification(ch, true)
        val desc = ch.getDescriptor(CCCD) ?: return true
        val value = if (ch.properties and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0 &&
            ch.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY == 0)
            BluetoothGattDescriptor.ENABLE_INDICATION_VALUE else BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        gattOp("CCCD ${short(c)}") {
            if (Build.VERSION.SDK_INT >= 33) g.writeDescriptor(desc, value) == BluetoothGatt.GATT_SUCCESS
            else @Suppress("DEPRECATION") run { desc.value = value; g.writeDescriptor(desc) }
        }
        return true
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
        val status = try { withTimeout(6_000) { op.await() } } catch (e: TimeoutCancellationException) {
            throw ScaleException("La báscula no confirmó ($what)")
        }
        if (status != BluetoothGatt.GATT_SUCCESS) throw ScaleException("Error GATT $status ($what)")
    }

    suspend fun write(svc: UUID, c: UUID, data: ByteArray) {
        val g = gatt ?: throw ScaleException("No conectada")
        val ch = chr(svc, c) ?: throw ScaleException("La báscula no tiene ${short(c)}")
        log("→ ${short(c)} " + data.hex())
        val withResp = ch.properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0
        val type = if (withResp) BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT else BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        if (!withResp) {
            gattLock.withLock {
                if (Build.VERSION.SDK_INT >= 33) g.writeCharacteristic(ch, data, type)
                else @Suppress("DEPRECATION") run { ch.writeType = type; ch.value = data; g.writeCharacteristic(ch) }
                delay(60)
            }
            return
        }
        gattOp(short(c)) {
            if (Build.VERSION.SDK_INT >= 33) g.writeCharacteristic(ch, data, type) == BluetoothGatt.GATT_SUCCESS
            else @Suppress("DEPRECATION") run { ch.writeType = type; ch.value = data; g.writeCharacteristic(ch) }
        }
    }

    /** Escritura que puede fallar sin parar la sesión (datos opcionales). */
    suspend fun tryWrite(svc: UUID, c: UUID, data: ByteArray): Boolean = try {
        if (!hasChar(svc, c)) false else { write(svc, c, data); true }
    } catch (e: ScaleException) { log("aviso: ${e.message}"); false }

    private fun onFrame(c: UUID, d: ByteArray) {
        log("← ${short(c)} " + d.hex())
        listeners.toList().forEach { try { it(c, d) } catch (e: Exception) { log("listener: ${e.message}") } }
        val snapshot = synchronized(waiters) { waiters.toList() }
        for (w in snapshot) if (w.pred(c, d)) {
            if (w.onFrame(c, d)) synchronized(waiters) { waiters.remove(w) }
        }
    }

    private fun failWaiters(e: Throwable) {
        val all = synchronized(waiters) { waiters.toList().also { waiters.clear() } }
        all.forEach { it.onError(e) }
    }

    private fun add(w: Waiter) = synchronized(waiters) { waiters.add(w) }
    private fun remove(w: Waiter) = synchronized(waiters) { waiters.remove(w) }

    /** Prepara la espera de UNA notificación ANTES de escribir, para no perderla. */
    fun expect(c: UUID, pred: (ByteArray) -> Boolean): Pending<ByteArray> {
        val d = CompletableDeferred<ByteArray>()
        val w = Waiter({ u, b -> u == c && pred(b) }, { _, b -> d.complete(b); true }, { d.completeExceptionally(it) })
        add(w)
        return Pending(d) { remove(w) }
    }

    /** Recoge notificaciones de una característica hasta que [isLast] diga que es la última. */
    fun collect(c: UUID, accept: (ByteArray) -> Boolean, isLast: (ByteArray) -> Boolean): Pending<List<ByteArray>> {
        val d = CompletableDeferred<List<ByteArray>>()
        val frames = mutableListOf<ByteArray>()
        val w = Waiter({ u, b -> u == c && accept(b) }, { _, b ->
            frames += b
            val done = isLast(b)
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
}

