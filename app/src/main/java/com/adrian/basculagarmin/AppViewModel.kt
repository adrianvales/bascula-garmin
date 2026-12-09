package com.adrian.basculagarmin

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.adrian.basculagarmin.ble.LinkedUser
import com.adrian.basculagarmin.ble.Protocol
import com.adrian.basculagarmin.ble.ScaleBle
import com.adrian.basculagarmin.ble.ScaleSession
import com.adrian.basculagarmin.ble.SessionUi
import com.adrian.basculagarmin.data.Measurement
import com.adrian.basculagarmin.data.Profile
import com.adrian.basculagarmin.data.Store
import com.adrian.basculagarmin.garmin.FitWeight
import com.adrian.basculagarmin.garmin.GarminClient
import com.adrian.basculagarmin.garmin.GarminTokens
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

enum class Phase { IDLE, BUSY, DONE, ERROR }

data class UiState(
    val phase: Phase = Phase.IDLE,
    val status: String = "Pulsa «Pesarme» y pisa la báscula",
    val liveKg: Double? = null,
    val liveStable: Boolean = false,
    val last: Measurement? = null,
    val measurements: List<Measurement> = emptyList(),
    val pickUsers: List<Protocol.RemoteUser>? = null,
    val pickCanCreate: Boolean = false,
    val pickNeedsPin: Boolean = false,
    val pinFor: Protocol.RemoteUser? = null,
    val garminName: String? = null,
    val loggedIn: Boolean = false,
    val uploading: Boolean = false,
    val message: String? = null,
    val profile: Profile = Profile(),
    val autoUpload: Boolean = true,
    val deleteFromScale: Boolean = true,
    val scaleKnown: Boolean = false,
    val log: String = "",
)

class AppViewModel(app: Application) : AndroidViewModel(app) {
    private val store = Store(app)
    private val garmin = GarminClient(store.tokens) { store.tokens = it; refreshAccount() }
    private val ble = ScaleBle(app) { log(it) }
    private var sessionJob: Job? = null
    private var pickDeferred: CompletableDeferred<Protocol.RemoteUser?>? = null
    private var pinDeferred: CompletableDeferred<Int?>? = null
    private val uploadLock = Mutex()
    private val logBuf = StringBuilder()

    private val _s = MutableStateFlow(
        UiState(
            measurements = store.measurements.sortedByDescending { it.ts },
            garminName = store.garminName, loggedIn = store.tokens != null, profile = store.profile,
            autoUpload = store.autoUpload, deleteFromScale = store.deleteFromScale, scaleKnown = store.scaleAddress != null,
        )
    )
    val state: StateFlow<UiState> = _s.asStateFlow()

    init {
        ble.onDisconnected = { log("desconectada") }
        if (store.tokens != null && store.autoUpload) uploadPending(silent = true)
    }

    private fun log(s: String) {
        synchronized(logBuf) {
            logBuf.append(s).append('\n')
            if (logBuf.length > 20_000) logBuf.delete(0, logBuf.length - 15_000)
        }
        _s.update { it.copy(log = synchronized(logBuf) { logBuf.toString() }) }
    }

    private fun refreshAccount() = _s.update { it.copy(loggedIn = store.tokens != null, garminName = if (store.tokens == null) null else store.garminName) }

    fun dismissMessage() = _s.update { it.copy(message = null) }
    private fun toast(m: String) = _s.update { it.copy(message = m) }

    // ---------------------------------------------------------------- báscula

    fun weigh() {
        if (sessionJob?.isActive == true) return
        _s.update { it.copy(phase = Phase.BUSY, liveKg = null, liveStable = false, last = null) }
        sessionJob = viewModelScope.launch(Dispatchers.IO) {
            val ui = object : SessionUi {
                override fun status(text: String) = _s.update { it.copy(status = text) }
                override fun liveWeight(kg: Double, stable: Boolean) = _s.update {
                    it.copy(liveKg = kg, liveStable = stable, status = if (stable) "Midiendo composición… no te bajes" else "Pesando…")
                }
                override suspend fun pickUser(users: List<Protocol.RemoteUser>, canCreate: Boolean, needsPin: Boolean): Protocol.RemoteUser? {
                    val d = CompletableDeferred<Protocol.RemoteUser?>()
                    pickDeferred = d
                    _s.update { it.copy(pickUsers = users, pickCanCreate = canCreate, pickNeedsPin = needsPin) }
                    return try { d.await() } finally { _s.update { it.copy(pickUsers = null) } }
                }
                override suspend fun askPin(user: Protocol.RemoteUser): Int? {
                    val d = CompletableDeferred<Int?>()
                    pinDeferred = d
                    _s.update { it.copy(pinFor = user) }
                    return try { d.await() } finally { _s.update { it.copy(pinFor = null) } }
                }
            }
            try {
                val known = store.remoteUid?.let { LinkedUser(it, store.scalePin) }
                val res = ScaleSession(ble, ui) { log(it) }.run(
                    store.scaleAddress, known, store.profile, store.deleteFromScale,
                    onLinked = { l -> store.remoteUid = l.uid; store.scalePin = l.pin },
                ) { m -> addMeasurement(m) }
                store.scaleAddress = res.address
                val last = res.measurements.maxByOrNull { it.ts }
                _s.update {
                    it.copy(phase = Phase.DONE, last = last, scaleKnown = true,
                        status = when {
                            last == null -> "Sin pesadas nuevas"
                            res.battery in 1..15 -> "Listo. Ojo: batería de la báscula al ${res.battery} %"
                            else -> "Listo"
                        })
                }
                if (store.autoUpload && garmin.isLoggedIn) uploadPending(silent = false)
            } catch (e: kotlinx.coroutines.CancellationException) {
                _s.update { it.copy(phase = Phase.IDLE, status = "Cancelado") }
            } catch (e: Exception) {
                log("ERROR ${e.message}")
                _s.update { it.copy(phase = Phase.ERROR, status = e.message ?: "Error") }
            } finally {
                ble.disconnect()
            }
        }
    }

    fun weighError(msg: String) = _s.update { it.copy(phase = Phase.ERROR, status = msg) }

    fun cancelWeigh() {
        pickDeferred?.cancel()
        pinDeferred?.cancel()
        sessionJob?.cancel()
        ble.disconnect()
    }

    fun pickUser(u: Protocol.RemoteUser?) { pickDeferred?.complete(u) }
    fun answerPin(pin: Int?) { pinDeferred?.complete(pin) }

    private fun addMeasurement(m: Measurement) {
        if (m.weight < 10) return
        val list = store.measurements.toMutableList()
        if (list.any { it.sameAs(m) }) return
        list += m
        store.measurements = list
        _s.update { it.copy(measurements = list.sortedByDescending { x -> x.ts }) }
    }

    fun deleteMeasurement(m: Measurement) {
        val list = store.measurements.filterNot { it.ts == m.ts && it.weight == m.weight }
        store.measurements = list
        _s.update { it.copy(measurements = list.sortedByDescending { x -> x.ts }) }
    }

    fun toggleUploaded(m: Measurement) = updateMeasurement(m) { it.copy(uploaded = !it.uploaded, uploadError = null) }

    private fun updateMeasurement(m: Measurement, f: (Measurement) -> Measurement) {
        val list = store.measurements.map { if (it.ts == m.ts && it.weight == m.weight) f(it) else it }
        store.measurements = list
        _s.update { it.copy(measurements = list.sortedByDescending { x -> x.ts }) }
    }

    // ---------------------------------------------------------------- Garmin

    fun uploadOne(m: Measurement) = upload(listOf(m), silent = false)

    fun uploadPending(silent: Boolean = false) = upload(store.measurements.filter { !it.uploaded }, silent)

    private fun upload(list: List<Measurement>, silent: Boolean) {
        if (list.isEmpty()) { if (!silent) toast("No hay nada pendiente"); return }
        if (!garmin.isLoggedIn) { if (!silent) toast("Primero inicia sesión en Garmin (Ajustes)"); return }
        viewModelScope.launch(Dispatchers.IO) {
            uploadLock.withLock {
                _s.update { it.copy(uploading = true) }
                var ok = 0; var lastErr: String? = null
                for (m in list.sortedBy { it.ts }) {
                    try {
                        garmin.uploadFit(FitWeight.encode(m))
                        updateMeasurement(m) { it.copy(uploaded = true, uploadError = null) }
                        ok++
                    } catch (e: Exception) {
                        lastErr = e.message
                        log("subida: ${e.message}")
                        updateMeasurement(m) { it.copy(uploadError = e.message) }
                        if (!garmin.isLoggedIn) break
                    }
                }
                _s.update { it.copy(uploading = false) }
                if (!silent || lastErr != null) toast(
                    if (lastErr == null) (if (ok == 1) "Subida a Garmin ✔" else "$ok pesadas subidas a Garmin ✔")
                    else "Subidas $ok de ${list.size}. $lastErr"
                )
            }
        }
    }

    /** Ticket capturado en la pantalla de login. */
    fun onLoginTicket(ticket: String, serviceUrl: String, done: (Boolean) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            val ok = try {
                garmin.exchangeTicket(ticket, serviceUrl)
                fetchName(); true
            } catch (e: Exception) {
                log("login: ${e.message}"); toast(e.message ?: "No se pudo iniciar sesión"); false
            }
            withContext(Dispatchers.Main) { done(ok) }
            if (ok && store.autoUpload) uploadPending(silent = true)
        }
    }

    /** Pegar el garmin_tokens.json del PC (por si el login web falla). */
    fun importTokens(json: String): Boolean {
        val t = GarminTokens.fromJson(json) ?: run { toast("Eso no parece un garmin_tokens.json"); return false }
        garmin.setTokens(t)
        viewModelScope.launch(Dispatchers.IO) {
            try { fetchName(); toast("Sesión importada ✔"); if (store.autoUpload) uploadPending(silent = true) }
            catch (e: Exception) { toast("La sesión importada no vale: ${e.message}"); garmin.logout() }
        }
        return true
    }

    private fun fetchName() {
        val name = garmin.displayName()
        store.garminName = name
        _s.update { it.copy(garminName = name, loggedIn = true) }
    }

    fun logout() { garmin.logout(); store.garminName = null; refreshAccount() }

    // ---------------------------------------------------------------- ajustes

    fun saveProfile(p: Profile) { store.profile = p; _s.update { it.copy(profile = p) } }
    fun setAutoUpload(v: Boolean) { store.autoUpload = v; _s.update { it.copy(autoUpload = v) } }
    fun setDeleteFromScale(v: Boolean) { store.deleteFromScale = v; _s.update { it.copy(deleteFromScale = v) } }
    fun forgetScale() { store.scaleAddress = null; store.remoteUid = null; store.scalePin = null; _s.update { it.copy(scaleKnown = false) }; toast("Báscula y usuario olvidados") }

    override fun onCleared() { ble.close(); super.onCleared() }
}
