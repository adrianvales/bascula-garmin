package com.adrian.basculagarmin

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.adrian.basculagarmin.ui.AppTheme
import com.adrian.basculagarmin.ui.Bg
import com.adrian.basculagarmin.ui.HomeScreen
import com.adrian.basculagarmin.ui.LoginScreen
import com.adrian.basculagarmin.ui.Mute
import com.adrian.basculagarmin.ui.SettingsScreen
import com.adrian.basculagarmin.ui.Txt

private enum class Screen { HOME, SETTINGS, LOGIN }

private fun blePermissions(): Array<String> =
    if (Build.VERSION.SDK_INT >= 31) arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
    else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

private fun hasAll(ctx: Context, perms: Array<String>) =
    perms.all { ContextCompat.checkSelfPermission(ctx, it) == PackageManager.PERMISSION_GRANTED }

class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            AppTheme {
                val s by vm.state.collectAsStateWithLifecycle()
                var screen by remember { mutableStateOf(Screen.HOME) }
                val snack = remember { SnackbarHostState() }
                val ctx = LocalContext.current

                LaunchedEffect(s.message) {
                    s.message?.let { snack.showSnackbar(it); vm.dismissMessage() }
                }

                val enableBt = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
                    val ad = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
                    if (ad?.isEnabled == true) vm.weigh()
                }
                fun startWeigh() {
                    val ad = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
                    if (ad == null) { vm.weighError("Este móvil no tiene Bluetooth"); return }
                    if (Build.VERSION.SDK_INT in 28..30) {
                        val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as android.location.LocationManager
                        if (!lm.isLocationEnabled) {
                            vm.weighError("Activa la ubicación: en este Android hace falta para buscar Bluetooth")
                            try { ctx.startActivity(Intent(android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS)) } catch (_: Exception) {}
                            return
                        }
                    }
                    if (!ad.isEnabled) {
                        try { enableBt.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) }
                        catch (e: SecurityException) { vm.weighError("Activa el Bluetooth") }
                    } else vm.weigh()
                }
                val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
                    if (res.values.all { it }) startWeigh()
                    else vm.weighError("Sin permiso de Bluetooth no puedo hablar con la báscula")
                }
                val onWeigh = {
                    val perms = blePermissions()
                    if (hasAll(ctx, perms)) startWeigh() else permLauncher.launch(perms)
                }

                BackHandler(enabled = screen != Screen.HOME) {
                    screen = if (screen == Screen.LOGIN) Screen.SETTINGS else Screen.HOME
                }

                Scaffold(
                    containerColor = Bg,
                    snackbarHost = { SnackbarHost(snack) },
                    topBar = {
                        TopAppBar(
                            colors = TopAppBarDefaults.topAppBarColors(containerColor = Bg, titleContentColor = Txt),
                            title = {
                                Text(when (screen) {
                                    Screen.HOME -> "Báscula → Garmin"
                                    Screen.SETTINGS -> "Ajustes"
                                    Screen.LOGIN -> "Garmin Connect"
                                })
                            },
                            navigationIcon = {
                                if (screen != Screen.HOME) IconButton(onClick = {
                                    screen = if (screen == Screen.LOGIN) Screen.SETTINGS else Screen.HOME
                                }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Atrás", tint = Txt) }
                            },
                            actions = {
                                if (screen == Screen.HOME) IconButton(onClick = { screen = Screen.SETTINGS }) {
                                    Icon(Icons.Default.Settings, "Ajustes", tint = Mute)
                                }
                            },
                        )
                    },
                ) { pad ->
                    Box(Modifier.padding(pad)) {
                        when (screen) {
                            Screen.HOME -> HomeScreen(
                                s = s,
                                onWeigh = onWeigh,
                                onCancel = vm::cancelWeigh,
                                onUploadAll = { vm.uploadPending() },
                                onUpload = vm::uploadOne,
                                onToggle = vm::toggleUploaded,
                                onDelete = vm::deleteMeasurement,
                                onPick = vm::pickUser,
                                onPin = vm::answerPin,
                                onOpenSettings = { screen = Screen.SETTINGS },
                            )
                            Screen.SETTINGS -> SettingsScreen(
                                s = s,
                                onLogin = { screen = Screen.LOGIN },
                                onImport = vm::importTokens,
                                onLogout = vm::logout,
                                onSaveProfile = vm::saveProfile,
                                onAutoUpload = vm::setAutoUpload,
                                onDeleteFromScale = vm::setDeleteFromScale,
                                onForgetScale = vm::forgetScale,
                            )
                            Screen.LOGIN -> LoginScreen(
                                onTicket = vm::onLoginTicket,
                                onClose = { screen = Screen.SETTINGS },
                            )
                        }
                    }
                }
            }
        }
    }
}
