package com.boat

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.OutputStream
import java.util.UUID
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

private const val TARGET_DEVICE_NAME = "ESP32_LAUNCH"
private val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")

private data class BoatTheme(
    val id: String,
    val label: String,
    val bg: Color,
    val panel: Color,
    val track: Color,
    val accent: Color
)

private val BOAT_THEMES = listOf(
    BoatTheme("slate", "Slate", Color(0xFF0F172A), Color(0xFF1E293B), Color(0xFF334155), Color(0xFF38BDF8)),
    BoatTheme("oled", "OLED", Color(0xFF050505), Color(0xFF141414), Color(0xFF262626), Color(0xFF22D3EE)),
    BoatTheme("marine", "Marine", Color(0xFF06283D), Color(0xFF0B3B59), Color(0xFF1363DF), Color(0xFF47B5FF)),
    BoatTheme("carbon", "Carbon", Color(0xFF18181B), Color(0xFF27272A), Color(0xFF3F3F46), Color(0xFFF59E0B))
)

class MainActivity : ComponentActivity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var socket: BluetoothSocket? = null
    private var outputStream: OutputStream? = null

    private var statusState by mutableStateOf("Disconnected")
    private var connectedState by mutableStateOf(false)

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            connectToEsp32()
        }

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("boat_settings", Context.MODE_PRIVATE)

        setContent {
            var throttle by remember { mutableFloatStateOf(0f) }
            var steeringDeg by remember { mutableFloatStateOf(0f) }
            var lastPacket by remember { mutableStateOf("S") }

            var maxSteerDeg by remember { mutableFloatStateOf(prefs.getFloat("max_steer", 60f)) }
            var txDelayMs by remember { mutableLongStateOf(prefs.getLong("tx_delay", 80L)) }
            var autoCenter by remember { mutableStateOf(prefs.getBoolean("auto_center", true)) }
            var themeId by remember { mutableStateOf(prefs.getString("theme_id", "slate") ?: "slate") }
            var showSettings by remember { mutableStateOf(false) }

            val currentTheme = BOAT_THEMES.firstOrNull { it.id == themeId } ?: BOAT_THEMES.first()

            LaunchedEffect(maxSteerDeg) {
                steeringDeg = steeringDeg.coerceIn(-maxSteerDeg, maxSteerDeg)
            }

            LaunchedEffect(connectedState, throttle, steeringDeg, maxSteerDeg, txDelayMs) {
                if (!connectedState) return@LaunchedEffect
                while (isActive) {
                    val pkt = buildPacket(throttle, steeringDeg, maxSteerDeg)
                    lastPacket = pkt
                    sendPacket(pkt)
                    delay(txDelayMs)
                }
            }

            val steerLimitInt = maxSteerDeg.roundToInt().coerceAtLeast(1)
            val steerMag = abs(steeringDeg).roundToInt().coerceIn(0, steerLimitInt)
            val steerDir = when {
                steerMag == 0 -> "C"
                steeringDeg > 0f -> "R"
                else -> "L"
            }

            Surface(
                modifier = Modifier.fillMaxSize(),
                color = currentTheme.bg
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    LatchingThrottleSlider(
                        value = throttle,
                        onValueChange = { throttle = it },
                        panelColor = currentTheme.panel,
                        trackColor = currentTheme.track,
                        accentColor = currentTheme.accent,
                        bgColor = currentTheme.bg,
                        modifier = Modifier
                            .width(120.dp)
                            .fillMaxHeight()
                    )

                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = statusState,
                            color = if (connectedState) Color(0xFF4ADE80) else Color(0xFFF87171),
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "STEER: $steerDir $steerMag / $steerLimitInt",
                            color = currentTheme.accent,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "TX: $lastPacket",
                            color = Color(0xFFCBD5E1),
                            fontSize = 16.sp
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Button(onClick = { ensurePermissionsAndConnect() }) {
                                Text("CONNECT")
                            }
                            Button(
                                onClick = {
                                    throttle = 0f
                                    steeringDeg = 0f
                                    sendPacket("S")
                                    disconnect()
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFDC2626))
                            ) {
                                Text("STOP")
                            }
                            Button(
                                onClick = { showSettings = true },
                                colors = ButtonDefaults.buttonColors(containerColor = currentTheme.panel)
                            ) {
                                Text("SETTINGS")
                            }
                        }
                    }

                    SteeringWheel(
                        angleDeg = steeringDeg,
                        maxAngleDeg = maxSteerDeg,
                        autoCenter = autoCenter,
                        accentColor = currentTheme.accent,
                        onAngleChange = { steeringDeg = it.coerceIn(-maxSteerDeg, maxSteerDeg) },
                        modifier = Modifier.size(220.dp)
                    )
                }
            }

            if (showSettings) {
                ModalBottomSheet(
                    onDismissRequest = { showSettings = false },
                    containerColor = currentTheme.panel,
                    contentColor = Color.White
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text("Controller Settings", fontSize = 20.sp, fontWeight = FontWeight.Bold)

                        Text("Max Steering Angle: ${maxSteerDeg.roundToInt()}°")
                        Slider(
                            value = maxSteerDeg,
                            onValueChange = { maxSteerDeg = it.roundToInt().toFloat() },
                            valueRange = 30f..90f
                        )

                        Text("TX Send Interval: ${txDelayMs} ms")
                        Slider(
                            value = txDelayMs.toFloat(),
                            onValueChange = { txDelayMs = (it / 10f).roundToInt().toLong().coerceIn(40L, 250L) * 10L },
                            valueRange = 40f..250f
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Auto-Center Steering")
                            Switch(checked = autoCenter, onCheckedChange = { autoCenter = it })
                        }

                        Text("Background Theme")
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            BOAT_THEMES.forEach { theme ->
                                FilterChip(
                                    selected = theme.id == themeId,
                                    onClick = { themeId = theme.id },
                                    label = { Text(theme.label) }
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End
                        ) {
                            Button(onClick = {
                                prefs.edit()
                                    .putFloat("max_steer", maxSteerDeg)
                                    .putLong("tx_delay", txDelayMs)
                                    .putBoolean("auto_center", autoCenter)
                                    .putString("theme_id", themeId)
                                    .apply()
                                showSettings = false
                            }) {
                                Text("SAVE")
                            }
                        }
                        Spacer(modifier = Modifier.height(16.dp))
                    }
                }
            }
        }
    }

    private fun ensurePermissionsAndConnect() {
        val needed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            listOf(
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.BLUETOOTH_SCAN
            )
        } else {
            listOf(Manifest.permission.BLUETOOTH)
        }.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }

        if (needed.isNotEmpty()) {
            permissionLauncher.launch(needed.toTypedArray())
        } else {
            connectToEsp32()
        }
    }

    @SuppressLint("MissingPermission")
    private fun connectToEsp32() {
        scope.launch {
            withContext(Dispatchers.Main) {
                statusState = "Connecting..."
                connectedState = false
            }
            try {
                disconnect()
                val manager = getSystemService(BluetoothManager::class.java)
                val adapter: BluetoothAdapter? = manager?.adapter
                if (adapter == null || !adapter.isEnabled) {
                    withContext(Dispatchers.Main) { statusState = "BT Off" }
                    return@launch
                }

                val device: BluetoothDevice? = adapter.bondedDevices?.firstOrNull {
                    it.name == TARGET_DEVICE_NAME
                }
                if (device == null) {
                    withContext(Dispatchers.Main) { statusState = "Pair ESP32_LAUNCH" }
                    return@launch
                }

                val btSocket = device.createRfcommSocketToServiceRecord(SPP_UUID)
                adapter.cancelDiscovery()
                btSocket.connect()

                socket = btSocket
                outputStream = btSocket.outputStream

                withContext(Dispatchers.Main) {
                    connectedState = true
                    statusState = "Connected"
                }
            } catch (_: Exception) {
                disconnect()
                withContext(Dispatchers.Main) {
                    connectedState = false
                    statusState = "Connect Failed"
                }
            }
        }
    }

    private fun sendPacket(packet: String) {
        scope.launch {
            try {
                outputStream?.write(packet.toByteArray(Charsets.US_ASCII))
                outputStream?.flush()
            } catch (_: Exception) {
                disconnect()
                withContext(Dispatchers.Main) {
                    connectedState = false
                    statusState = "Disconnected"
                }
            }
        }
    }

    private fun disconnect() {
        try { outputStream?.close() } catch (_: Exception) {}
        try { socket?.close() } catch (_: Exception) {}
        outputStream = null
        socket = null
    }

    override fun onDestroy() {
        sendPacket("S")
        disconnect()
        scope.cancel()
        super.onDestroy()
    }
}

private fun buildPacket(throttle: Float, steeringDeg: Float, maxSteerDeg: Float): String {
    val tMag = (abs(throttle) * 99f).roundToInt().coerceIn(0, 99)
    val denom = maxSteerDeg.coerceAtLeast(1f)
    val sMag = ((abs(steeringDeg) / denom) * 99f).roundToInt().coerceIn(0, 99)
    if (tMag == 0 && sMag == 0) return "S"

    val dirFB = if (throttle >= 0f) 'F' else 'B'
    val dirLR = if (steeringDeg >= 0f) 'R' else 'L'
    return "$dirFB${tMag.toString().padStart(2, '0')}$dirLR${sMag.toString().padStart(2, '0')}"
}

@Composable
private fun LatchingThrottleSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    panelColor: Color,
    trackColor: Color,
    accentColor: Color,
    bgColor: Color,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val shape = RoundedCornerShape(16.dp)
    BoxWithConstraints(
        modifier = modifier
            .clip(shape)
            .background(panelColor)
            .padding(12.dp)
            .pointerInput(Unit) {
                detectDragGestures { change, _ ->
                    change.consume()
                    val h = size.height.toFloat().coerceAtLeast(1f)
                    val norm = 1f - (change.position.y / h) * 2f
                    onValueChange(norm.coerceIn(-1f, 1f))
                }
            }
    ) {
        val trackHeightPx = with(density) { maxHeight.toPx() }
        val knobY = ((1f - value) / 2f) * trackHeightPx

        Box(
            modifier = Modifier
                .width(10.dp)
                .fillMaxHeight()
                .align(Alignment.Center)
                .clip(RoundedCornerShape(5.dp))
                .background(trackColor)
        )
        Box(
            modifier = Modifier
                .offset(y = with(density) { (knobY - 24.dp.toPx()).toDp() })
                .fillMaxWidth()
                .height(48.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(accentColor),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "${(value * 100).roundToInt()}%",
                color = bgColor,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
private fun SteeringWheel(
    angleDeg: Float,
    maxAngleDeg: Float,
    autoCenter: Boolean,
    accentColor: Color,
    onAngleChange: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    var isDragging by remember { mutableStateOf(false) }
    val latestAngle by rememberUpdatedState(angleDeg)
    val latestOnChange by rememberUpdatedState(onAngleChange)

    LaunchedEffect(isDragging, autoCenter) {
        if (!isDragging && autoCenter) {
            while (abs(latestAngle) > 0.8f) {
                latestOnChange(latestAngle * 0.72f)
                delay(16L)
            }
            latestOnChange(0f)
        }
    }

    Canvas(
        modifier = modifier
            .pointerInput(maxAngleDeg) {
                var lastTouchAngleDeg: Float? = null
                detectDragGestures(
                    onDragStart = { offset ->
                        isDragging = true
                        val center = Offset(size.width / 2f, size.height / 2f)
                        val rad = atan2(offset.y - center.y, offset.x - center.x)
                        lastTouchAngleDeg = Math.toDegrees(rad.toDouble()).toFloat()
                    },
                    onDragEnd = {
                        lastTouchAngleDeg = null
                        isDragging = false
                    },
                    onDragCancel = {
                        lastTouchAngleDeg = null
                        isDragging = false
                    }
                ) { change, _ ->
                    change.consume()
                    val center = Offset(size.width / 2f, size.height / 2f)
                    val rad = atan2(change.position.y - center.y, change.position.x - center.x)
                    val currentDeg = Math.toDegrees(rad.toDouble()).toFloat()

                    val prevDeg = lastTouchAngleDeg
                    if (prevDeg != null) {
                        var delta = currentDeg - prevDeg
                        if (delta > 180f) delta -= 360f
                        if (delta < -180f) delta += 360f
                        latestOnChange((latestAngle + delta).coerceIn(-maxAngleDeg, maxAngleDeg))
                    }
                    lastTouchAngleDeg = currentDeg
                }
            }
    ) {
        val radius = size.minDimension / 2f - 18f
        val center = Offset(size.width / 2f, size.height / 2f)
        val angleRad = angleDeg * (PI / 180.0)

        drawCircle(
            color = accentColor,
            radius = radius,
            center = center,
            style = Stroke(width = 18f)
        )

        val spokeEnd = Offset(
            x = center.x + (radius * cos(angleRad - PI / 2)).toFloat(),
            y = center.y + (radius * sin(angleRad - PI / 2)).toFloat()
        )
        drawLine(
            color = Color(0xFFF8FAFC),
            start = center,
            end = spokeEnd,
            strokeWidth = 14f,
            cap = StrokeCap.Round
        )
    }
}
