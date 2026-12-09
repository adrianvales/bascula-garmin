package com.adrian.basculagarmin.ui

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.adrian.basculagarmin.garmin.GarminClient

/** Busca el ticket "ST-..." en las respuestas JSON de la página de login de Garmin. */
private const val HOOK_JS = """
(function(){
  if (window.__bgHook) return; window.__bgHook = 1;
  function chk(t){ try {
    var m = /"serviceTicketId"\s*:\s*"(ST-[^"]+)"/.exec(t) || /[?&]ticket=(ST-[^"&\s<]+)/.exec(t);
    if (m && window.BG) BG.ticket(m[1]);
  } catch(e){} }
  var f = window.fetch;
  if (f) window.fetch = function(){ return f.apply(this, arguments).then(function(r){ try { r.clone().text().then(chk); } catch(e){} return r; }); };
  var s = XMLHttpRequest.prototype.send;
  XMLHttpRequest.prototype.send = function(){ this.addEventListener('load', function(){ try { chk(this.responseText); } catch(e){} }); return s.apply(this, arguments); };
})();
"""

private val TICKET_RE = Regex("""[?&]ticket=(ST-[^&#\s]+)""")

/**
 * Inicio de sesión con la página oficial de Garmin (como la app de Garmin Connect).
 * La contraseña y el código 2FA los escribes en la web de Garmin: la app solo
 * recoge el ticket final y lo canjea por el token.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun LoginScreen(onTicket: (ticket: String, serviceUrl: String, done: (Boolean) -> Unit) -> Unit, onClose: () -> Unit) {
    var iosMode by remember { mutableStateOf(true) }
    var loading by remember { mutableStateOf(true) }
    var exchanging by remember { mutableStateOf(false) }
    var reloadKey by remember { mutableStateOf(0) }

    val clientId = if (iosMode) GarminClient.IOS_CLIENT_ID else GarminClient.ANDROID_CLIENT_ID
    val service = if (iosMode) GarminClient.IOS_SERVICE_URL else GarminClient.ANDROID_SERVICE_URL

    Column(Modifier.fillMaxSize()) {
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        Box(Modifier.weight(1f)) {
            if (exchanging) {
                Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator()
                            Text("Conectando con Garmin…", Modifier.padding(top = 16.dp))
                        }
                    }
                }
            } else {
                androidx.compose.runtime.key(reloadKey, iosMode) {
                    AndroidView(modifier = Modifier.fillMaxSize(), factory = { ctx ->
                        val main = Handler(Looper.getMainLooper())
                        var fired = false
                        fun fire(t: String) = main.post {
                            if (fired) return@post
                            fired = true
                            exchanging = true
                            onTicket(t, service) { ok -> if (ok) onClose() else { fired = false; exchanging = false; reloadKey++ } }
                        }
                        CookieManager.getInstance().removeAllCookies(null)
                        CookieManager.getInstance().setAcceptCookie(true)
                        WebView(ctx).apply {
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.loadWithOverviewMode = true
                            settings.useWideViewPort = true
                            if (iosMode) settings.userAgentString = GarminClient.IOS_LOGIN_UA
                            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                            addJavascriptInterface(object {
                                @JavascriptInterface fun ticket(t: String) { fire(t) }
                            }, "BG")
                            if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT))
                                WebViewCompat.addDocumentStartJavaScript(this, HOOK_JS, setOf("https://sso.garmin.com"))
                            webViewClient = object : WebViewClient() {
                                private fun check(url: String?): Boolean {
                                    val t = url?.let { TICKET_RE.find(it)?.groupValues?.get(1) } ?: return false
                                    fire(t); return true
                                }
                                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                                    check(request.url.toString())
                                override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                                    loading = true
                                    if (check(url)) view.stopLoading()
                                }
                                override fun onPageFinished(view: WebView, url: String?) {
                                    loading = false
                                    view.evaluateJavascript(HOOK_JS, null)
                                }
                                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                                    check(request.url.toString())
                                    return null
                                }
                            }
                            loadUrl(GarminClient.loginUrl(clientId, service))
                        }
                    })
                }
            }
        }
        TextButton(onClick = { iosMode = !iosMode; reloadKey++ }, modifier = Modifier.padding(horizontal = 8.dp)) {
            Text(
                if (iosMode) "¿No avanza tras entrar? Probar el modo Android" else "Volver al modo normal",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}
