package com.adrian.basculagarmin.ble

import com.adrian.basculagarmin.data.Measurement
import com.adrian.basculagarmin.data.Profile

/** Lo que la sesión necesita de la interfaz. */
interface SessionUi {
    fun status(text: String)
    fun liveWeight(kg: Double, stable: Boolean)
    /** Devuelve el usuario elegido, o null para crear uno nuevo. */
    suspend fun pickUser(users: List<Protocol.RemoteUser>, canCreate: Boolean): Protocol.RemoteUser?
}

/**
 * Secuencia completa con la báscula (igual que openScale):
 * INIT → hora → estado/unidad → usuarios → pesadas guardadas → medición en vivo.
 */
class ScaleSession(
    private val ble: ScaleBle,
    private val ui: SessionUi,
    private val log: (String) -> Unit,
) {
    class Result(val address: String, val user: Protocol.RemoteUser, val measurements: List<Measurement>, val battery: Int)

    suspend fun run(
        knownAddress: String?,
        knownUid: Long?,
        profile: Profile,
        deleteFromScale: Boolean,
        onMeasurement: (Measurement) -> Unit,
    ): Result {
        ui.status("Buscando la báscula… písala para encenderla")
        val device = ble.scan(knownAddress)
        ui.status("Conectando…")
        ble.onLiveWeight = { kg, stable -> ui.liveWeight(kg, stable) }
        ble.connect(device)

        // 1. Saludo (respuesta con el byte alternativo 0xE6)
        val init = ble.expectFrame { Protocol.u8(it, 0) == Protocol.alt(6) }
        ble.write(Protocol.bytes(Protocol.alt(6), 0x01))
        init.await(8_000, "saludo")

        // 2. Hora (para que las pesadas guardadas tengan fecha correcta)
        ble.write(Protocol.setTime(System.currentTimeMillis() / 1000))

        // 3. Estado y unidad (kg)
        val st = ble.request(Protocol.cmd(Protocol.STATUS, *Protocol.uid(0)), Protocol.STATUS)
        val battery = Protocol.u8(st, 4)
        log("batería $battery %, unidad ${Protocol.u8(st, 7)}")
        if (Protocol.u8(st, 7) != 1) ble.request(Protocol.cmd(Protocol.SET_UNIT, 1), Protocol.SET_UNIT)

        // 4. Usuarios de la báscula
        ui.status("Leyendo usuarios…")
        val parts = ble.expectParts(Protocol.USER_INFO)
        val ul = ble.request(Protocol.cmd(Protocol.USER_LIST), Protocol.USER_LIST)
        val count = Protocol.u8(ul, 4)
        val max = Protocol.u8(ul, 5).takeIf { it > 0 } ?: 8
        val users = if (count == 0) { parts.cancel(); emptyList() }
        else parts.await(15_000, "usuarios").map { Protocol.parseUserInfo(it) }
        log("usuarios: " + users.joinToString { "${it.name}/${it.year}/${it.uid}" })

        var user = users.firstOrNull { it.uid == knownUid }
        var isNew = false
        if (user == null) {
            ui.status("Elige tu usuario")
            user = ui.pickUser(users, users.size < max)
            if (user == null) {
                if (!profile.isComplete) throw ScaleException("Rellena tu perfil en Ajustes antes de crear un usuario")
                val uid = (users.maxOfOrNull { it.uid } ?: 100L).coerceAtLeast(100L) + 1
                ui.status("Creando tu usuario en la báscula…")
                val r = ble.request(Protocol.userAdd(uid, profile.nick, profile.birthYear, profile.birthMonth - 1,
                    profile.birthDay, profile.heightCm, profile.male, profile.activity), Protocol.USER_ADD)
                if (Protocol.u8(r, 3) != 0) throw ScaleException("La báscula no admite más usuarios")
                user = Protocol.RemoteUser(uid, profile.nick.uppercase().take(3), profile.birthYear)
                isNew = true
            }
        }

        val got = mutableListOf<Measurement>()

        // 5. Pesadas guardadas en la memoria de la báscula
        if (!isNew) {
            ui.status("Recuperando pesadas guardadas…")
            val saved = ble.expectParts(Protocol.SAVED)
            val ack = ble.request(Protocol.cmd(Protocol.GET_SAVED, *Protocol.uid(user.uid)), Protocol.GET_SAVED)
            if (Protocol.u8(ack, 3) == 0) saved.cancel()
            else {
                val list = Protocol.parseSavedFrames(saved.await(20_000, "pesadas guardadas"))
                log("guardadas: ${list.size}")
                list.forEach { onMeasurement(it); got += it }
                if (list.isNotEmpty() && deleteFromScale)
                    ble.request(Protocol.cmd(Protocol.DEL_SAVED, *Protocol.uid(user.uid)), Protocol.DEL_SAVED)
            }
            try {
                val det = ble.request(Protocol.cmd(Protocol.USER_DETAILS, *Protocol.uid(user.uid)), Protocol.USER_DETAILS)
                if (Protocol.u8(det, 3) == 0) log("perfil báscula: ${Protocol.u8(det, 10)} cm, act ${Protocol.u8(det, 11) and 0x0F}")
            } catch (e: Exception) { log("detalles: ${e.message}") }
        }

        // 6. Medición en vivo
        ui.status(if (isNew) "Súbete descalzo para la medición de referencia" else "Súbete descalzo y quieto")
        val live = ble.expectParts(Protocol.MEAS)
        val dm = ble.request(Protocol.cmd(Protocol.DO_MEAS, *Protocol.uid(user.uid)), Protocol.DO_MEAS)
        if (Protocol.u8(dm, 3) != 0) {
            live.cancel()
            if (got.isEmpty()) throw ScaleException("La báscula no aceptó la medición. Bájate, espera a que se apague y repite.")
        } else {
            val m = Protocol.parseLiveFrames(live.await(120_000, "medición"))
            log("medición: ${m.weight} kg, grasa ${m.fat}")
            onMeasurement(m); got += m
            if (deleteFromScale) try {
                ble.request(Protocol.cmd(Protocol.DEL_SAVED, *Protocol.uid(user.uid)), Protocol.DEL_SAVED)
            } catch (e: Exception) { log("borrado: ${e.message}") }
        }
        return Result(device.address, user, got, battery)
    }
}
