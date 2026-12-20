package com.boat

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

private const val TARGET_DEVICE_NAME = "ESP32_LAUNCH"
private val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")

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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContent {
            var throttle by remember { mutableFloatStateOf(0f) }
            var steering by remember { mutableFloatStateOf(0f) }
            var lastPacket by remember { mutableStateOf("S") }

            LaunchedEffect(connectedState, throttle, steering) {
                if (!connectedState) return@LaunchedEffect
                while (isActive) {
                    val pkt = buildPacket(throttle, steering)
                    lastPacket = pkt
                    sendPacket(pkt)
                    delay(80L)
                }
            }

            Surface(
                modifier = Modifier.fillMaxSize(),
                color = Color(0xFF0F172A)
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
                        modifier = Modifier
                            .width(120.dp)
                            .fillMaxHeight()
                    )

                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            text = statusState,
                            color = if (connectedState) Color(0xFF4ADE80) else Color(0xFFF87171),
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold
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
                                    steering = 0f
                                    sendPacket("S")
                                    disconnect()
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFDC2626))
                            ) {
                                Text("STOP")
                            }
                        }
                    }

                    SteeringWheel(
                        value = steering,
                        onValueChange = { steering = it },
                        modifier = Modifier.size(220.dp)
                    )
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

private fun buildPacket(throttle: Float, steering: Float): String {
    val tMag = (abs(throttle) * 99f).roundToInt().coerceIn(0, 99)
    val sMag = (abs(steering) * 99f).roundToInt().coerceIn(0, 99)
    if (tMag == 0 && sMag == 0) return "S"

    val dirFB = if (throttle >= 0f) 'F' else 'B'
    val dirLR = if (steering >= 0f) 'R' else 'L'
    return "$dirFB${tMag.toString().padStart(2, '0')}$dirLR${sMag.toString().padStart(2, '0')}"
}

@Composable
private fun LatchingThrottleSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val shape = RoundedCornerShape(16.dp)
    BoxWithConstraints(
        modifier = modifier
            .clip(shape)
            .background(Color(0xFF1E293B))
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
                .background(Color(0xFF334155))
        )
        Box(
            modifier = Modifier
                .offset(y = with(density) { (knobY - 24.dp.toPx()).toDp() })
                .fillMaxWidth()
                .height(48.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(Color(0xFF38BDF8)),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "${(value * 100).roundToInt()}%",
                color = Color(0xFF0F172A),
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
private fun SteeringWheel(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    var isDragging by remember { mutableStateOf(false) }

    LaunchedEffect(isDragging) {
        if (!isDragging) {
            while (abs(value) > 0.02f) {
                onValueChange(value * 0.65f)
                delay(20L)
            }
            onValueChange(0f)
        }
    }

    Canvas(
        modifier = modifier
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragStart = { isDragging = true },
                    onDragEnd = { isDragging = false },
                    onDragCancel = { isDragging = false }
                ) { change, dragAmount ->
                    change.consume()
                    val delta = (dragAmount.x / (size.width * 0.45f))
                    onValueChange((value + delta).coerceIn(-1f, 1f))
                }
            }
    ) {
        val radius = size.minDimension / 2f - 18f
        val center = Offset(size.width / 2f, size.height / 2f)
        val angleRad = (value * 90f) * (PI / 180.0)

        drawCircle(
            color = Color(0xFF38BDF8),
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
