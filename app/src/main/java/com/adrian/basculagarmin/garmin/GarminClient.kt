package com.adrian.basculagarmin.garmin

import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject
import java.util.Base64
import java.util.concurrent.TimeUnit

/** Sesión de Garmin Connect (token DI de la app móvil). */
data class GarminTokens(val accessToken: String, val refreshToken: String?, val clientId: String) {
    fun toJson(): String = JSONObject().put("di_token", accessToken).put("di_refresh_token", refreshToken ?: JSONObject.NULL)
        .put("di_client_id", clientId).toString()

    companion object {
        /** Acepta el garmin_tokens.json de la librería garminconnect (PC). */
        fun fromJson(s: String): GarminTokens? = try {
            val o = JSONObject(s.trim())
            val at = o.getString("di_token")
            GarminTokens(at, o.optString("di_refresh_token").takeIf { it.isNotBlank() && it != "null" },
                o.optString("di_client_id").takeIf { it.isNotBlank() && it != "null" } ?: GarminClient.jwtClientId(at) ?: GarminClient.DI_CLIENT_IDS[0])
        } catch (e: Exception) { null }
    }
}

class GarminException(message: String, val status: Int = 0) : Exception(message)

/**
 * Cliente mínimo de Garmin Connect, el mismo camino que usa la librería
 * python-garminconnect: ticket de SSO -> token DI -> connectapi.garmin.com.
 */
class GarminClient(
    private var tokens: GarminTokens?,
    private val onTokensChanged: (GarminTokens?) -> Unit,
) {
    companion object {
        const val SSO = "https://sso.garmin.com"
        const val CONNECTAPI = "https://connectapi.garmin.com"
        const val DI_TOKEN_URL = "https://diauth.garmin.com/di-oauth2-service/oauth/token"
        const val DI_GRANT_TYPE = "https://connectapi.garmin.com/di-oauth2-service/oauth/grant/service_ticket"
        val DI_CLIENT_IDS = listOf(
            "GARMIN_CONNECT_MOBILE_ANDROID_DI_2025Q2",
            "GARMIN_CONNECT_MOBILE_ANDROID_DI_2024Q4",
            "GARMIN_CONNECT_MOBILE_ANDROID_DI",
            "GARMIN_CONNECT_MOBILE_IOS_DI",
        )

        // Pantalla de login móvil (la que usa la app oficial dentro de un WebView)
        const val IOS_CLIENT_ID = "GCM_IOS_DARK"
        const val IOS_SERVICE_URL = "https://mobile.integration.garmin.com/gcm/ios"
        const val IOS_LOGIN_UA = "Mozilla/5.0 (iPhone; CPU iPhone OS 18_7 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Mobile/15E148"
        const val ANDROID_CLIENT_ID = "GCM_ANDROID_DARK"
        const val ANDROID_SERVICE_URL = "https://mobile.integration.garmin.com/gcm/android"

        fun loginUrl(clientId: String, service: String): String =
            "$SSO/mobile/sso/en_US/sign-in?clientId=$clientId&service=" + java.net.URLEncoder.encode(service, "UTF-8")

        private const val NATIVE_UA = "GCM-Android-5.23"
        private const val NATIVE_X_UA = "com.garmin.android.apps.connectmobile/5.23; ; Google/sdk_gphone64_arm64/google; Android/33; Dalvik/2.1.0"

        fun jwtPayload(token: String): JSONObject? = try {
            val p = token.split(".")[1]
            JSONObject(String(Base64.getUrlDecoder().decode(p + "=".repeat((4 - p.length % 4) % 4))))
        } catch (e: Exception) { null }

        fun jwtClientId(token: String): String? = jwtPayload(token)?.optString("client_id")?.takeIf { it.isNotBlank() }

        /** Segundos unix en que caduca el token (0 si no se sabe). */
        fun jwtExp(token: String): Long = jwtPayload(token)?.optLong("exp", 0L) ?: 0L

        private fun basic(clientId: String) = "Basic " + Base64.getEncoder().encodeToString("$clientId:".toByteArray())
    }

    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS).readTimeout(40, TimeUnit.SECONDS).writeTimeout(40, TimeUnit.SECONDS)
        .build()

    val isLoggedIn: Boolean get() = tokens != null

    private fun Request.Builder.native(): Request.Builder = this
        .header("User-Agent", NATIVE_UA)
        .header("X-Garmin-User-Agent", NATIVE_X_UA)
        .header("X-Garmin-Paired-App-Version", "10861")
        .header("X-Garmin-Client-Platform", "Android")
        .header("X-App-Ver", "10861")
        .header("X-Lang", "en")
        .header("X-GCExperience", "GC5")
        .header("Accept-Language", "en-US,en;q=0.9")

    private fun diPost(clientId: String, form: Map<String, String>): Response {
        val body = FormBody.Builder().apply { form.forEach { (k, v) -> add(k, v) } }.build()
        val req = Request.Builder().url(DI_TOKEN_URL).native()
            .header("Authorization", basic(clientId))
            .header("Accept", "application/json")
            .header("Cache-Control", "no-cache")
            .post(body).build()
        return http.newCall(req).execute()
    }

    /** Ticket "ST-..." del login -> token DI. Bloqueante: llamar fuera del hilo principal. */
    fun exchangeTicket(ticket: String, serviceUrl: String): GarminTokens {
        var last = ""
        for (cid in DI_CLIENT_IDS) {
            diPost(cid, mapOf("client_id" to cid, "service_ticket" to ticket, "grant_type" to DI_GRANT_TYPE, "service_url" to serviceUrl)).use { r ->
                if (r.code == 429) throw GarminException("Garmin está limitando los intentos. Espera unos minutos.", 429)
                val text = r.body?.string().orEmpty()
                if (r.isSuccessful) {
                    try {
                        val o = JSONObject(text)
                        val at = o.getString("access_token")
                        val t = GarminTokens(at, o.optString("refresh_token").takeIf { it.isNotBlank() }, jwtClientId(at) ?: cid)
                        setTokens(t)
                        return t
                    } catch (e: Exception) { last = "respuesta rara" }
                } else last = "HTTP ${r.code}"
            }
        }
        throw GarminException("No se pudo canjear el inicio de sesión ($last)")
    }

    fun setTokens(t: GarminTokens?) { tokens = t; onTokensChanged(t) }
    fun logout() = setTokens(null)

    private fun refresh() {
        val t = tokens ?: throw GarminException("No has iniciado sesión en Garmin", 401)
        val rt = t.refreshToken ?: throw GarminException("La sesión de Garmin caducó. Vuelve a iniciar sesión.", 401)
        diPost(t.clientId, mapOf("grant_type" to "refresh_token", "client_id" to t.clientId, "refresh_token" to rt)).use { r ->
            if (!r.isSuccessful) {
                if (r.code == 400 || r.code == 401) setTokens(null)
                throw GarminException("La sesión de Garmin caducó (${r.code}). Vuelve a iniciar sesión.", 401)
            }
            val o = JSONObject(r.body?.string().orEmpty())
            val at = o.getString("access_token")
            setTokens(GarminTokens(at, o.optString("refresh_token").takeIf { it.isNotBlank() } ?: rt, jwtClientId(at) ?: t.clientId))
        }
    }

    private fun ensureFresh() {
        val t = tokens ?: throw GarminException("No has iniciado sesión en Garmin", 401)
        val exp = jwtExp(t.accessToken)
        if (exp > 0 && exp - System.currentTimeMillis() / 1000 < 300) refresh()
    }

    private fun call(build: () -> Request.Builder): String {
        ensureFresh()
        fun once(): Response = http.newCall(build().native()
            .header("Authorization", "Bearer ${tokens!!.accessToken}")
            .header("Accept", "application/json").build()).execute()
        var r = once()
        if (r.code == 401) { r.close(); refresh(); r = once() }
        r.use {
            val text = it.body?.string().orEmpty()
            if (it.code == 409) return text // ya existía (duplicado): lo damos por bueno
            if (!it.isSuccessful) {
                val detail = try { JSONObject(text).optString("message") } catch (e: Exception) { "" }
                val msg = when (it.code) {
                    412 -> "Garmin pide aceptar el consentimiento de subida de datos en la web de Garmin Connect"
                    429 -> "Garmin está limitando las peticiones. Prueba en unos minutos."
                    else -> "Garmin respondió ${it.code}" + if (detail.isNotBlank()) ": $detail" else ""
                }
                throw GarminException(msg, it.code)
            }
            return text
        }
    }

    /** Nombre visible de la cuenta (también sirve para comprobar que la sesión vale). */
    fun displayName(): String {
        val o = JSONObject(call { Request.Builder().url("$CONNECTAPI/userprofile-service/socialProfile").get() })
        return o.optString("fullName").ifBlank { o.optString("displayName").ifBlank { "Garmin" } }
    }

    /** Sube un FIT de báscula: aparece en Peso y composición corporal. */
    fun uploadFit(fit: ByteArray, fileName: String = "body_composition.fit") {
        call {
            val body = MultipartBody.Builder().setType(MultipartBody.FORM)
                .addFormDataPart("file", fileName, fit.toRequestBody("application/octet-stream".toMediaType()))
                .build()
            Request.Builder().url("$CONNECTAPI/upload-service/upload").post(body)
        }
    }
}
