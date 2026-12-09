package com.adrian.basculagarmin.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adrian.basculagarmin.Phase
import com.adrian.basculagarmin.UiState
import com.adrian.basculagarmin.ble.Protocol
import com.adrian.basculagarmin.data.Measurement
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val ES = Locale("es", "ES")
fun Double.f1(): String = String.format(ES, "%.1f", this)
fun Double.f2(): String = String.format(ES, "%.2f", this)
private fun fmtDate(ts: Long) = SimpleDateFormat("EEE d MMM · HH:mm", ES).format(Date(ts * 1000))

@Composable
fun HomeScreen(
    s: UiState,
    onWeigh: () -> Unit,
    onCancel: () -> Unit,
    onUploadAll: () -> Unit,
    onUpload: (Measurement) -> Unit,
    onToggle: (Measurement) -> Unit,
    onDelete: (Measurement) -> Unit,
    onPick: (Protocol.RemoteUser?) -> Unit,
    onPin: (Int?) -> Unit,
    onOpenSettings: () -> Unit,
) {
    val pending = s.measurements.count { !it.uploaded }
    LazyColumn(
        contentPadding = androidx.compose.foundation.layout.PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { WeighCard(s, onWeigh, onCancel) }
        if (!s.loggedIn) item {
            Card(colors = CardDefaults.cardColors(containerColor = CardBg), shape = RoundedCornerShape(14.dp)) {
                Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Conecta tu cuenta de Garmin para que las pesadas se suban solas.", Modifier.weight(1f), color = Mute)
                    TextButton(onClick = onOpenSettings) { Text("Conectar") }
                }
            }
        }
        if (s.measurements.size >= 2) item { TrendCard(s.measurements) }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Historial", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                if (s.uploading) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                else if (pending > 0 && s.loggedIn) TextButton(onClick = onUploadAll) {
                    Icon(Icons.Default.CloudUpload, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Subir $pending")
                }
            }
        }
        if (s.measurements.isEmpty()) item { Text("Todavía no hay pesadas.", color = Mute) }
        items(s.measurements, key = { "${it.ts}-${it.weight}" }) { m -> MeasurementRow(m, onUpload, onToggle, onDelete) }
        item { Spacer(Modifier.height(40.dp)) }
    }

    s.pinFor?.let { PinDialog(it, onPin) }

    s.pickUsers?.let { users ->
        AlertDialog(
            onDismissRequest = {},
            title = { Text("¿Cuál eres tú?") },
            text = {
                Column {
                    if (s.pickNeedsPin && users.isNotEmpty()) Text(
                        "Para usar un usuario que ya existe hace falta su código de 4 cifras (lo puso HealthForYou). " +
                            "Si no lo sabes, crea uno nuevo: es lo normal.", color = Mute, fontSize = 13.sp,
                        modifier = Modifier.padding(bottom = 8.dp))
                    Text(if (users.isEmpty()) "La báscula no tiene usuarios." else "Usuarios guardados en la báscula:", color = Mute, fontSize = 14.sp)
                    users.forEach { u ->
                        OutlinedButton(onClick = { onPick(u) }, Modifier.fillMaxWidth().padding(top = 8.dp)) {
                            Text("${if (s.pickNeedsPin) "P${u.uid} · " else ""}${u.name.ifBlank { "(sin nombre)" }} · nacido en ${u.year}")
                        }
                    }
                    if (s.pickCanCreate) Button(onClick = { onPick(null) }, Modifier.fillMaxWidth().padding(top = 12.dp)) {
                        Text("Crear usuario nuevo con mi perfil")
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = onCancel) { Text("Cancelar") } },
        )
    }
}

@Composable
private fun PinDialog(user: Protocol.RemoteUser, onPin: (Int?) -> Unit) {
    var pin by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = {},
        title = { Text("Código de P${user.uid} ${user.name}") },
        text = {
            Column {
                Text("Es el código de 4 cifras de ese usuario en la báscula.", color = Mute, fontSize = 13.sp)
                androidx.compose.material3.OutlinedTextField(
                    pin, { pin = it.filter(Char::isDigit).take(4) }, Modifier.fillMaxWidth().padding(top = 8.dp),
                    singleLine = true, label = { Text("Código") },
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.NumberPassword),
                )
            }
        },
        confirmButton = { TextButton(onClick = { onPin(pin.toIntOrNull()) }, enabled = pin.isNotEmpty()) { Text("Aceptar") } },
        dismissButton = { TextButton(onClick = { onPin(null) }) { Text("Cancelar") } },
    )
}

@Composable
private fun WeighCard(s: UiState, onWeigh: () -> Unit, onCancel: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = CardBg), shape = RoundedCornerShape(16.dp)) {
        Column(Modifier.fillMaxWidth().padding(18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            val shown = s.last?.weight ?: s.liveKg
            Row(verticalAlignment = Alignment.Bottom) {
                Text(shown?.f2() ?: "--,--", fontSize = 56.sp, fontWeight = FontWeight.Bold,
                    color = if (s.phase == Phase.BUSY && !s.liveStable) Txt.copy(alpha = 0.75f) else Txt)
                Text(" kg", fontSize = 20.sp, color = Mute, modifier = Modifier.padding(bottom = 12.dp))
            }
            Text(
                s.status, textAlign = TextAlign.Center,
                color = when (s.phase) { Phase.ERROR -> Bad; Phase.DONE -> Ok; else -> Mute },
                modifier = Modifier.padding(vertical = 6.dp),
            )
            s.last?.takeIf { it.hasComposition }?.let { m ->
                HorizontalDivider(Modifier.padding(vertical = 10.dp), color = Line)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    Stat("Grasa", "${m.fat.f1()} %"); Stat("Agua", "${m.water.f1()} %"); Stat("Músculo", "${m.muscleKg.f1()} kg")
                }
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                    Stat("Hueso", "${m.bone.f1()} kg"); Stat("IMC", m.bmi.f1()); Stat("Basal", "${m.bmr} kcal")
                }
            }
            Spacer(Modifier.height(14.dp))
            if (s.phase == Phase.BUSY) {
                OutlinedButton(onClick = onCancel, Modifier.fillMaxWidth().height(52.dp)) { Text("Cancelar") }
            } else {
                Button(onClick = onWeigh, Modifier.fillMaxWidth().height(52.dp)) {
                    Text(if (s.phase == Phase.DONE || s.phase == Phase.ERROR) "Pesarme otra vez" else "Pesarme", fontSize = 17.sp)
                }
            }
        }
    }
}

@Composable
private fun Stat(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
        Text(label, color = Mute, fontSize = 12.sp)
    }
}

@Composable
private fun TrendCard(all: List<Measurement>) {
    val pts = all.sortedBy { it.ts }.takeLast(30)
    val first = pts.first(); val last = pts.last()
    val diff = last.weight - first.weight
    Card(colors = CardDefaults.cardColors(containerColor = CardBg), shape = RoundedCornerShape(14.dp)) {
        Column(Modifier.padding(14.dp)) {
            Row {
                Text("Tendencia (${pts.size} pesadas)", color = Mute, fontSize = 13.sp, modifier = Modifier.weight(1f))
                Text((if (diff >= 0) "+" else "") + diff.f1() + " kg", fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                    color = if (kotlin.math.abs(diff) < 0.3) Mute else if (diff > 0) Warn else Ok)
            }
            val min = pts.minOf { it.weight }; val max = pts.maxOf { it.weight }
            val span = (max - min).coerceAtLeast(0.5)
            Canvas(Modifier.fillMaxWidth().height(70.dp).padding(top = 8.dp)) {
                val path = Path()
                pts.forEachIndexed { i, m ->
                    val x = if (pts.size == 1) 0f else size.width * i / (pts.size - 1)
                    val y = size.height * (1f - ((m.weight - min) / span).toFloat())
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                drawPath(path, Acc, style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round))
                val lx = size.width; val ly = size.height * (1f - ((last.weight - min) / span).toFloat())
                drawCircle(Acc, 4.dp.toPx(), Offset(lx, ly))
            }
            Row {
                Text(min.f1(), color = Mute, fontSize = 11.sp, modifier = Modifier.weight(1f))
                Text(max.f1(), color = Mute, fontSize = 11.sp)
            }
        }
    }
}

@Composable
private fun MeasurementRow(m: Measurement, onUpload: (Measurement) -> Unit, onToggle: (Measurement) -> Unit, onDelete: (Measurement) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    var confirmDel by remember { mutableStateOf(false) }
    Card(colors = CardDefaults.cardColors(containerColor = CardBg), shape = RoundedCornerShape(12.dp)) {
        Row(Modifier.padding(start = 14.dp, top = 10.dp, bottom = 10.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("${m.weight.f2()} kg", fontWeight = FontWeight.Bold, fontSize = 17.sp)
                    Spacer(Modifier.width(8.dp))
                    when {
                        m.uploaded -> Icon(Icons.Default.CloudDone, "En Garmin", tint = Ok, modifier = Modifier.size(16.dp))
                        m.uploadError != null -> Icon(Icons.Default.ErrorOutline, "Error", tint = Bad, modifier = Modifier.size(16.dp))
                        else -> Icon(Icons.Default.CloudUpload, "Pendiente", tint = Mute, modifier = Modifier.size(16.dp))
                    }
                }
                Text(fmtDate(m.ts), color = Mute, fontSize = 12.sp)
                if (m.hasComposition) Text("Grasa ${m.fat.f1()} % · Agua ${m.water.f1()} % · Músculo ${m.muscleKg.f1()} kg",
                    fontSize = 13.sp, modifier = Modifier.padding(top = 2.dp))
                else Text("Solo peso (sin bioimpedancia)", color = Mute, fontSize = 12.sp)
                m.uploadError?.takeIf { !m.uploaded }?.let { Text(it, color = Bad, fontSize = 12.sp) }
            }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "Opciones", tint = Mute) }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text(if (m.uploaded) "Subir otra vez" else "Subir a Garmin") }, onClick = { menu = false; onUpload(m) })
                    DropdownMenuItem(text = { Text(if (m.uploaded) "Marcar como pendiente" else "Marcar como subida") }, onClick = { menu = false; onToggle(m) })
                    DropdownMenuItem(text = { Text("Borrar del historial", color = Bad) }, onClick = { menu = false; confirmDel = true })
                }
            }
        }
    }
    if (confirmDel) AlertDialog(
        onDismissRequest = { confirmDel = false },
        title = { Text("¿Borrar esta pesada?") },
        text = { Text("Solo se borra del historial del móvil. Si ya está en Garmin, allí se queda.") },
        confirmButton = { TextButton(onClick = { confirmDel = false; onDelete(m) }) { Text("Borrar", color = Bad) } },
        dismissButton = { TextButton(onClick = { confirmDel = false }) { Text("Cancelar") } },
    )
}
