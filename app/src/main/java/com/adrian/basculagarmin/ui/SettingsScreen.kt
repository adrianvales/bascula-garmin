package com.adrian.basculagarmin.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adrian.basculagarmin.UiState
import com.adrian.basculagarmin.data.Profile

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = CardBg), shape = RoundedCornerShape(14.dp)) {
        Column(Modifier.fillMaxWidth().padding(14.dp)) {
            Text(title, color = Mute, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(8.dp))
            content()
        }
    }
}

@Composable
private fun SwitchRow(text: String, sub: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(text)
            Text(sub, color = Mute, fontSize = 12.sp)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
fun SettingsScreen(
    s: UiState,
    onLogin: () -> Unit,
    onImport: (String) -> Boolean,
    onLogout: () -> Unit,
    onSaveProfile: (Profile) -> Unit,
    onAutoUpload: (Boolean) -> Unit,
    onDeleteFromScale: (Boolean) -> Unit,
    onForgetScale: () -> Unit,
) {
    var showImport by remember { mutableStateOf(false) }
    var showLog by remember { mutableStateOf(false) }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Section("Cuenta de Garmin") {
            if (s.loggedIn) {
                Text("Conectado como ${s.garminName ?: "…"}", fontWeight = FontWeight.SemiBold)
                Text("Las pesadas van a Peso y composición corporal.", color = Mute, fontSize = 13.sp)
                TextButton(onClick = onLogout, contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
                    Text("Cerrar sesión", color = Bad)
                }
            } else {
                Text("Entras con la página oficial de Garmin (con 2FA si lo tienes). La contraseña no se guarda en la app.",
                    color = Mute, fontSize = 13.sp)
                Button(onClick = onLogin, Modifier.fillMaxWidth().padding(top = 8.dp)) { Text("Iniciar sesión en Garmin") }
                TextButton(onClick = { showImport = true }) { Text("Importar sesión del PC (garmin_tokens.json)") }
            }
        }

        ProfileSection(s.profile, onSaveProfile)

        Section("Opciones") {
            SwitchRow("Subir automáticamente", "Cada pesada nueva va a Garmin al terminar", s.autoUpload, onAutoUpload)
            SwitchRow("Vaciar la memoria de la báscula", "Borra de la báscula las pesadas ya copiadas al móvil", s.deleteFromScale, onDeleteFromScale)
        }

        Section("Báscula") {
            Text(if (s.scaleKnown) "Báscula y usuario recordados: conecta directa." else "Aún no hay báscula emparejada.",
                color = Mute, fontSize = 13.sp)
            if (s.scaleKnown) OutlinedButton(onClick = onForgetScale, Modifier.padding(top = 8.dp)) { Text("Olvidar báscula y usuario") }
        }

        Section("Diagnóstico") {
            TextButton(onClick = { showLog = !showLog }, contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
                Text(if (showLog) "Ocultar registro Bluetooth" else "Ver registro Bluetooth")
            }
            if (showLog) {
                val clip = LocalClipboardManager.current
                Text(s.log.takeLast(6000).ifBlank { "(vacío)" }, fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = Mute,
                    modifier = Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()))
                TextButton(onClick = { clip.setText(AnnotatedString(s.log)) }) { Text("Copiar registro") }
            }
        }
        Text("Protocolo de báscula basado en openScale (GPL-3.0). No oficial: ni Garmin ni Lidl tienen nada que ver.",
            color = Mute, fontSize = 11.sp, modifier = Modifier.padding(horizontal = 4.dp))
        Spacer(Modifier.height(30.dp))
    }

    if (showImport) {
        var txt by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showImport = false },
            title = { Text("Importar sesión del PC") },
            text = {
                Column {
                    Text("Abre en el PC el archivo C:\\Users\\<tú>\\.garminconnect\\garmin_tokens.json y pega aquí su contenido.",
                        color = Mute, fontSize = 13.sp)
                    OutlinedTextField(txt, { txt = it }, Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(min = 120.dp),
                        placeholder = { Text("{\"di_token\": …}") })
                }
            },
            confirmButton = { TextButton(onClick = { if (onImport(txt)) showImport = false }) { Text("Importar") } },
            dismissButton = { TextButton(onClick = { showImport = false }) { Text("Cancelar") } },
        )
    }
}

@Composable
private fun ProfileSection(p: Profile, onSave: (Profile) -> Unit) {
    var nick by remember(p) { mutableStateOf(p.nick) }
    var height by remember(p) { mutableStateOf(if (p.heightCm > 0) p.heightCm.toString() else "") }
    var day by remember(p) { mutableStateOf(if (p.birthYear > 0) p.birthDay.toString() else "") }
    var month by remember(p) { mutableStateOf(if (p.birthYear > 0) p.birthMonth.toString() else "") }
    var year by remember(p) { mutableStateOf(if (p.birthYear > 0) p.birthYear.toString() else "") }
    var male by remember(p) { mutableStateOf(p.male) }
    var act by remember(p) { mutableStateOf(p.activity.toFloat()) }
    val num = KeyboardOptions(keyboardType = KeyboardType.Number)
    val candidate = Profile(nick.take(3), height.toIntOrNull() ?: 0, year.toIntOrNull() ?: 0,
        (month.toIntOrNull() ?: 1).coerceIn(1, 12), (day.toIntOrNull() ?: 1).coerceIn(1, 31), male, act.toInt())
    val changed = candidate != p

    Section("Tu perfil (para crear tu usuario en la báscula)") {
        Text("La báscula calcula la grasa con estos datos. Si ya tienes usuario de HealthForYou se usa el suyo.",
            color = Mute, fontSize = 12.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(nick, { nick = it.take(3) }, Modifier.weight(1f), label = { Text("Iniciales") }, singleLine = true)
            OutlinedTextField(height, { height = it.filter(Char::isDigit).take(3) }, Modifier.weight(1f),
                label = { Text("Altura cm") }, singleLine = true, keyboardOptions = num)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
            OutlinedTextField(day, { day = it.filter(Char::isDigit).take(2) }, Modifier.weight(1f), label = { Text("Día") }, singleLine = true, keyboardOptions = num)
            OutlinedTextField(month, { month = it.filter(Char::isDigit).take(2) }, Modifier.weight(1f), label = { Text("Mes") }, singleLine = true, keyboardOptions = num)
            OutlinedTextField(year, { year = it.filter(Char::isDigit).take(4) }, Modifier.weight(1.4f), label = { Text("Año") }, singleLine = true, keyboardOptions = num)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
            FilterChip(selected = male, onClick = { male = true }, label = { Text("Hombre") })
            FilterChip(selected = !male, onClick = { male = false }, label = { Text("Mujer") })
        }
        val actNames = listOf("Ninguna", "Baja", "Media", "Alta", "Muy alta (deportista)")
        Text("Actividad: ${act.toInt()} · ${actNames[act.toInt() - 1]}", modifier = Modifier.padding(top = 8.dp))
        Slider(value = act, onValueChange = { act = it }, valueRange = 1f..5f, steps = 3)
        Button(onClick = { onSave(candidate) }, enabled = changed && candidate.isComplete, modifier = Modifier.fillMaxWidth()) {
            Text(if (!changed && p.isComplete) "Guardado" else "Guardar perfil")
        }
    }
}
