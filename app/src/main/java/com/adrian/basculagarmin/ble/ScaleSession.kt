package com.adrian.basculagarmin.ble

import com.adrian.basculagarmin.data.Measurement
import com.adrian.basculagarmin.data.Profile
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlin.random.Random

/** Lo que la sesión necesita de la interfaz. */
interface SessionUi {
    fun status(text: String)
    fun liveWeight(kg: Double, stable: Boolean)
    /** Devuelve el usuario elegido, o null para crear uno nuevo. */
    suspend fun pickUser(users: List<Protocol.RemoteUser>, canCreate: Boolean, needsPin: Boolean): Protocol.RemoteUser?
    /** Código de 4 cifras (consentimiento) de un usuario ya existente; null = cancelar. */
    suspend fun askPin(user: Protocol.RemoteUser): Int?
}

/** Usuario de la báscula recordado entre sesiones. */
data class LinkedUser(val uid: Long, val pin: Int?)

class SessionResult(val address: String, val linked: LinkedUser, val measurements: List<Measurement>, val battery: Int)

/**
 * Conecta, mira qué protocolo habla la báscula y lanza la sesión que toca:
 * - Beurer/Sanitas antiguo (0xFFE0): Silvercrest SBF75, Sanitas SBF70.
 * - Perfil estándar + Beurer (0x181C/0xFFFF): Silvercrest SBF76/SBF77, Beurer BF950.
 */
class ScaleSession(private val ble: ScaleBle, private val ui: SessionUi, private val log: (String) -> Unit) {

    suspend fun run(
        knownAddress: String?,
        known: LinkedUser?,
        profile: Profile,
        deleteFromScale: Boolean,
        onLinked: (LinkedUser) -> Unit,
        onMeasurement: (Measurement) -> Unit,
    ): SessionResult {
        ui.status("Buscando la báscula… písala para encenderla")
        val device = ble.scan(knownAddress)
        ui.status("Conectando…")
        ble.connect(device)
        log("modelo: ${ble.deviceName}")
        return when {
            ble.hasService(LEGACY_SVC) -> legacy(device.address, known, profile, deleteFromScale, onLinked, onMeasurement)
            ble.hasService(StandardProtocol.SVC_USER) || ble.hasService(StandardProtocol.SVC_WEIGHT) ->
                standard(device.address, known, profile, onLinked, onMeasurement)
            else -> throw ScaleException("Esta báscula (${ble.deviceName ?: "?"}) usa un protocolo que la app aún no conoce. Mándame el registro.")
        }
    }

    // =====================================================================
    // SBF76 / SBF77 / BF950: perfil estándar de báscula
    // =====================================================================

    private suspend fun standard(
        address: String, known: LinkedUser?, profile: Profile,
        onLinked: (LinkedUser) -> Unit, onMeasurement: (Measurement) -> Unit,
    ): SessionResult {
        val P = StandardProtocol
        val start = System.currentTimeMillis() / 1000
        var myIndex: Int? = known?.uid?.toInt()
        val got = mutableListOf<Measurement>()
        val liveDone = CompletableDeferred<Unit>()
        val lock = Any()
        val scope = CoroutineScope(Dispatchers.IO)

        val merger = StandardMerger({ myIndex }, profile.heightCm) { m ->
            log("medición: ${m.ts} ${m.weight} kg, grasa ${m.fat} %")
            onMeasurement(m); got += m
            if (m.ts >= start - 120) liveDone.complete(Unit)
        }
        ble.listeners.clear()
        ble.listeners += { c, d ->
            when (c) {
                P.CHR_WEIGHT -> P.parseWeight(d)?.let { p ->
                    synchronized(lock) { merger.onWeight(p) }
                    p.weight?.let { ui.liveWeight(it, true) }
                    // Si no llega composición (calcetines, pies secos), cerrar la pesada igualmente.
                    scope.launch { delay(6_000); synchronized(lock) { merger.flush() } }
                }
                P.CHR_BODY -> P.parseBody(d)?.let { p -> synchronized(lock) { merger.onBody(p) } }
            }
        }
        ble.onDisconnected = { synchronized(lock) { merger.flush() }; liveDone.complete(Unit) }

        // Suscripciones
        if (!ble.enableNotify(P.SVC_USER, P.CHR_UCP)) throw ScaleException("La báscula no tiene control de usuarios (2A9F)")
        ble.enableNotify(P.SVC_WEIGHT, P.CHR_WEIGHT)
        ble.enableNotify(P.SVC_BODY, P.CHR_BODY)
        val hasList = ble.enableNotify(P.SVC_BEURER, P.CHR_USER_LIST)
        ble.tryWrite(P.SVC_TIME, P.CHR_TIME, P.currentTime())

        suspend fun ucp(op: Int, data: ByteArray): StandardProtocol.UcpResponse {
            val r = ble.expect(P.CHR_UCP) { P.parseUcp(it)?.op == op }
            try { ble.write(P.SVC_USER, P.CHR_UCP, data) } catch (e: ScaleException) {
                r.cancel()
                throw ScaleException("${e.message}. Si pide emparejar, acepta; si no, empareja la báscula en Ajustes → Bluetooth.")
            }
            return P.parseUcp(r.await(10_000, "control de usuario"))!!
        }

        var linked: LinkedUser? = null
        if (known?.pin != null) {
            ui.status("Identificándote en la báscula…")
            val r = ucp(P.UCP_CONSENT, P.consent(known.uid.toInt(), known.pin))
            if (r.result == P.RESULT_OK) linked = known
            else log("consentimiento rechazado (${r.result}); hay que volver a elegir usuario")
        }

        var isNew = false
        if (linked == null) {
            ui.status("Leyendo usuarios…")
            val users = if (!hasList) emptyList() else {
                val col = ble.collect(P.CHR_USER_LIST, { true }, { P.listStatus(it) != null })
                ble.write(P.SVC_BEURER, P.CHR_USER_LIST, byteArrayOf(0))
                try { col.await(10_000, "lista de usuarios").mapNotNull { P.parseListUser(it) } } catch (e: ScaleException) { emptyList() }
            }
            log("usuarios: " + users.joinToString { "P${it.index} ${it.initials} ${it.year} ${it.heightCm}cm" })
            val choice = ui.pickUser(users.map { Protocol.RemoteUser(it.index.toLong(), it.initials, it.year) }, users.size < 8, needsPin = true)
            if (choice == null) {
                if (!profile.isComplete) throw ScaleException("Rellena tu perfil en Ajustes antes de crear un usuario")
                ui.status("Creando tu usuario en la báscula…")
                val code = Random.nextInt(0, 10_000)
                val r = ucp(P.UCP_REGISTER, P.register(code))
                val idx = r.param
                if (r.result != P.RESULT_OK || idx == null) throw ScaleException(
                    if (r.result == P.RESULT_FAILED) "La báscula está llena (máx. 8 usuarios). Borra alguno desde HealthForYou." else "La báscula no dejó crear el usuario (${r.result})")
                val c = ucp(P.UCP_CONSENT, P.consent(idx, code))
                if (c.result != P.RESULT_OK) throw ScaleException("La báscula no aceptó el usuario nuevo (${c.result})")
                linked = LinkedUser(idx.toLong(), code)
                isNew = true
            } else {
                val pin = ui.askPin(choice) ?: throw ScaleException("Cancelado")
                val c = ucp(P.UCP_CONSENT, P.consent(choice.uid.toInt(), pin))
                if (c.result != P.RESULT_OK) throw ScaleException("Código incorrecto para ${choice.name}. Si no lo sabes, crea un usuario nuevo.")
                linked = LinkedUser(choice.uid, pin)
            }
        }
        val me: LinkedUser = linked
        myIndex = me.uid.toInt()
        onLinked(me)

        if (isNew) {
            ui.status("Guardando tu perfil en la báscula…")
            ble.tryWrite(P.SVC_USER, P.CHR_DOB, P.dob(profile.birthYear, profile.birthMonth, profile.birthDay))
            ble.tryWrite(P.SVC_USER, P.CHR_GENDER, byteArrayOf(if (profile.male) 0 else 1))
            ble.tryWrite(P.SVC_USER, P.CHR_HEIGHT, P.height(profile.heightCm))
            ble.tryWrite(P.SVC_BEURER, P.CHR_ACTIVITY, byteArrayOf(profile.activity.coerceIn(1, 5).toByte()))
            val ini = profile.nick.uppercase().filter { it in 'A'..'Z' || it in '0'..'9' }.take(3)
            if (ini.isNotEmpty()) ble.tryWrite(P.SVC_BEURER, P.CHR_INITIALS, ini.toByteArray(Charsets.US_ASCII))
            ble.tryWrite(P.SVC_USER, P.CHR_CHANGE_INC, byteArrayOf(1, 0, 0, 0))
        }

        ui.status(if (isNew) "Súbete descalzo para la medición de referencia" else "Súbete descalzo y quieto")
        ble.tryWrite(P.SVC_BEURER, P.CHR_TAKE_MEAS, byteArrayOf(0))
        try {
            withTimeout(120_000) { liveDone.await() }
        } catch (e: TimeoutCancellationException) {
            if (got.isEmpty()) throw ScaleException("No llegó ninguna medición. Repite: pisa la báscula cuando lo pida.")
        }
        delay(1_500) // por si llega la composición justo detrás del peso
        synchronized(lock) { merger.flush() }
        if (got.isEmpty()) throw ScaleException("La báscula se apagó sin mandar la medición. Repite.")
        return SessionResult(address, me, got.toList(), 0)
    }

    // =====================================================================
    // SBF75 / SBF70: protocolo antiguo Beurer/Sanitas
    // =====================================================================

    private suspend fun legacy(
        address: String, known: LinkedUser?, profile: Profile, deleteFromScale: Boolean,
        onLinked: (LinkedUser) -> Unit, onMeasurement: (Measurement) -> Unit,
    ): SessionResult {
        val scope = CoroutineScope(Dispatchers.IO)
        ble.listeners.clear()
        ble.listeners += { c, d ->
            if (c == LEGACY_CHR) {
                if (Protocol.needsAck(d)) scope.launch {
                    try { ble.write(LEGACY_SVC, LEGACY_CHR, Protocol.ack(d)) } catch (e: Exception) { log("ACK: ${e.message}") }
                }
                if (d.size >= 5 && Protocol.u8(d, 0) == Protocol.START && Protocol.u8(d, 1) == Protocol.WEIGHT)
                    ui.liveWeight(Protocol.be16(d, 3) * 0.05, Protocol.u8(d, 2) == 0)
            }
        }
        ble.onDisconnected = null
        if (!ble.enableNotify(LEGACY_SVC, LEGACY_CHR)) throw ScaleException("La báscula no admite notificaciones")

        suspend fun write(data: ByteArray) = ble.write(LEGACY_SVC, LEGACY_CHR, data)
        suspend fun request(data: ByteArray, ackCmd: Int, ms: Long = 8_000): ByteArray {
            val p = ble.expect(LEGACY_CHR) { Protocol.isScaleAck(it, ackCmd) }
            try { write(data) } catch (e: Exception) { p.cancel(); throw e }
            return p.await(ms, "%02x".format(ackCmd))
        }
        fun parts(cmd: Int) = ble.collect(LEGACY_CHR,
            { it.size >= 4 && Protocol.u8(it, 0) == Protocol.START && Protocol.u8(it, 1) == cmd },
            { Protocol.u8(it, 3) == Protocol.u8(it, 2) })

        // 1. Saludo, hora, estado y unidad
        val init = ble.expect(LEGACY_CHR) { Protocol.u8(it, 0) == Protocol.alt(6) }
        write(Protocol.bytes(Protocol.alt(6), 0x01))
        init.await(8_000, "saludo")
        write(Protocol.setTime(System.currentTimeMillis() / 1000))
        val st = request(Protocol.cmd(Protocol.STATUS, *Protocol.uid(0)), Protocol.STATUS)
        val battery = Protocol.u8(st, 4)
        log("batería $battery %, unidad ${Protocol.u8(st, 7)}")
        if (Protocol.u8(st, 7) != 1) request(Protocol.cmd(Protocol.SET_UNIT, 1), Protocol.SET_UNIT)

        // 2. Usuarios
        ui.status("Leyendo usuarios…")
        val ulParts = parts(Protocol.USER_INFO)
        val ul = request(Protocol.cmd(Protocol.USER_LIST), Protocol.USER_LIST)
        val count = Protocol.u8(ul, 4)
        val max = Protocol.u8(ul, 5).takeIf { it > 0 } ?: 8
        val users = if (count == 0) { ulParts.cancel(); emptyList() }
        else ulParts.await(15_000, "usuarios").map { Protocol.parseUserInfo(it) }
        log("usuarios: " + users.joinToString { "${it.name}/${it.year}/${it.uid}" })

        var user = users.firstOrNull { it.uid == known?.uid }
        var isNew = false
        if (user == null) {
            ui.status("Elige tu usuario")
            user = ui.pickUser(users, users.size < max, needsPin = false)
            if (user == null) {
                if (!profile.isComplete) throw ScaleException("Rellena tu perfil en Ajustes antes de crear un usuario")
                val uid = (users.maxOfOrNull { it.uid } ?: 100L).coerceAtLeast(100L) + 1
                ui.status("Creando tu usuario en la báscula…")
                val r = request(Protocol.userAdd(uid, profile.nick, profile.birthYear, profile.birthMonth - 1,
                    profile.birthDay, profile.heightCm, profile.male, profile.activity), Protocol.USER_ADD)
                if (Protocol.u8(r, 3) != 0) throw ScaleException("La báscula no admite más usuarios")
                user = Protocol.RemoteUser(uid, profile.nick.uppercase().take(3), profile.birthYear)
                isNew = true
            }
        }
        val linked = LinkedUser(user.uid, null)
        onLinked(linked)

        val got = mutableListOf<Measurement>()
        // 3. Pesadas guardadas
        if (!isNew) {
            ui.status("Recuperando pesadas guardadas…")
            val saved = parts(Protocol.SAVED)
            val ack = request(Protocol.cmd(Protocol.GET_SAVED, *Protocol.uid(user.uid)), Protocol.GET_SAVED)
            if (Protocol.u8(ack, 3) == 0) saved.cancel()
            else {
                val list = Protocol.parseSavedFrames(saved.await(20_000, "pesadas guardadas"))
                log("guardadas: ${list.size}")
                list.forEach { onMeasurement(it); got += it }
                if (list.isNotEmpty() && deleteFromScale) request(Protocol.cmd(Protocol.DEL_SAVED, *Protocol.uid(user.uid)), Protocol.DEL_SAVED)
            }
        }

        // 4. Medición en vivo
        ui.status(if (isNew) "Súbete descalzo para la medición de referencia" else "Súbete descalzo y quieto")
        val live = parts(Protocol.MEAS)
        val dm = request(Protocol.cmd(Protocol.DO_MEAS, *Protocol.uid(user.uid)), Protocol.DO_MEAS)
        if (Protocol.u8(dm, 3) != 0) {
            live.cancel()
            if (got.isEmpty()) throw ScaleException("La báscula no aceptó la medición. Bájate, espera a que se apague y repite.")
        } else {
            val m = Protocol.parseLiveFrames(live.await(120_000, "medición"))
            log("medición: ${m.weight} kg, grasa ${m.fat}")
            onMeasurement(m); got += m
            if (deleteFromScale) try {
                request(Protocol.cmd(Protocol.DEL_SAVED, *Protocol.uid(user.uid)), Protocol.DEL_SAVED)
            } catch (e: Exception) { log("borrado: ${e.message}") }
        }
        return SessionResult(address, linked, got, battery)
    }

    companion object {
        val LEGACY_SVC = uuid16(0xFFE0)
        val LEGACY_CHR = uuid16(0xFFE1)
    }
}
