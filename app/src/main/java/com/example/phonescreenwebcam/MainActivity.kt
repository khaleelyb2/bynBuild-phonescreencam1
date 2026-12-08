package com.example.phonescreenwebcam

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.RadioButton
import android.widget.Spinner
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {

    private lateinit var usbMode: RadioButton
    private lateinit var wifiMode: RadioButton
    private lateinit var transportHint: TextView
    private lateinit var host: EditText
    private lateinit var port: EditText
    private lateinit var findPc: Button
    private lateinit var resolution: Spinner
    private lateinit var fps: Spinner
    private lateinit var quality: Spinner
    private lateinit var start: Button
    private lateinit var stop: Button
    private lateinit var status: TextView

    private var wifiHost: String = ""

    private val prefs by lazy { getSharedPreferences("phone_screen_webcam", Context.MODE_PRIVATE) }

    private val projectionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val data = result.data
            if (result.resultCode != Activity.RESULT_OK || data == null) {
                setUi(false, "Screen capture permission denied")
                return@registerForActivityResult
            }
            startStreaming(result.resultCode, data)
        }

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                launchProjection()
            } else {
                setUi(false, "Allow notifications to run the streaming service")
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        usbMode = findViewById(R.id.usbMode)
        wifiMode = findViewById(R.id.wifiMode)
        transportHint = findViewById(R.id.transportHint)
        host = findViewById(R.id.host)
        port = findViewById(R.id.port)
        findPc = findViewById(R.id.findPc)
        resolution = findViewById(R.id.resolution)
        fps = findViewById(R.id.fps)
        quality = findViewById(R.id.quality)
        start = findViewById(R.id.start)
        stop = findViewById(R.id.stop)
        status = findViewById(R.id.status)

        resolution.adapter = spinnerAdapter(R.array.resolutions)
        fps.adapter = spinnerAdapter(R.array.frame_rates)
        quality.adapter = spinnerAdapter(R.array.qualities)

        loadSettings()

        usbMode.setOnCheckedChangeListener { _, checked -> if (checked) updateTransportUi(true) }
        wifiMode.setOnCheckedChangeListener { _, checked -> if (checked) updateTransportUi(false) }
        start.setOnClickListener { requestStart() }
        stop.setOnClickListener {
            stopService(Intent(this, ScreenCaptureService::class.java))
            setUi(false, "Stopped")
        }
        findPc.setOnClickListener { discoverPc() }

        updateTransportUi(usbMode.isChecked)
    }

    override fun onResume() {
        super.onResume()
        if (ScreenCaptureService.isRunning) setUi(true, "Streaming")
    }

    private fun spinnerAdapter(arrayRes: Int): ArrayAdapter<CharSequence> =
        ArrayAdapter.createFromResource(this, arrayRes, R.layout.spinner_item).apply {
            setDropDownViewResource(R.layout.spinner_dropdown_item)
        }

    private fun updateTransportUi(usb: Boolean) {
        if (usb) {
            val current = host.text.toString().trim()
            if (current.isNotEmpty() && current != "127.0.0.1") wifiHost = current
            host.setText("127.0.0.1")
            host.isEnabled = false
            findPc.visibility = View.GONE
            transportHint.text = getString(R.string.usb_hint)
        } else {
            host.isEnabled = true
            if (host.text.toString().trim() == "127.0.0.1") host.setText(wifiHost)
            findPc.visibility = View.VISIBLE
            transportHint.text = getString(R.string.wifi_hint)
        }
    }

    private fun requestStart() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        launchProjection()
    }

    private fun launchProjection() {
        val portNumber = port.text.toString().toIntOrNull()
        if (wifiMode.isChecked && host.text.isBlank()) {
            status.text = "Enter the PC address, or use Find PC."
            return
        }
        if (portNumber == null || portNumber !in 1..65535) {
            status.text = "Enter a valid port."
            return
        }

        val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projectionLauncher.launch(manager.createScreenCaptureIntent())
    }

    private fun startStreaming(resultCode: Int, data: Intent) {
        val intent = Intent(this, ScreenCaptureService::class.java).apply {
            putExtra("resultCode", resultCode)
            putExtra("projectionData", data)
            putExtra("host", host.text.toString().trim())
            putExtra("port", port.text.toString().toInt())
            putExtra("maxDimension", when (resolution.selectedItemPosition) {
                1 -> 1920
                else -> 1280
            })
            putExtra("fps", when (fps.selectedItemPosition) {
                0 -> 15
                else -> 30
            })
            putExtra("quality", when (quality.selectedItemPosition) {
                0 -> 60
                1 -> 75
                else -> 88
            })
        }

        saveSettings()
        ContextCompat.startForegroundService(this, intent)
        setUi(true, "Starting…")
    }

    private fun discoverPc() {
        findPc.isEnabled = false
        status.text = "Searching for the PC…"

        thread(name = "PcDiscovery") {
            var socket: DatagramSocket? = null
            try {
                socket = DatagramSocket().apply {
                    broadcast = true
                    soTimeout = 1800
                }
                val payload = "PSWC_DISCOVER".toByteArray()
                val broadcast = InetAddress.getByName("255.255.255.255")
                socket.send(DatagramPacket(payload, payload.size, broadcast, 8099))

                val buffer = ByteArray(512)
                val packet = DatagramPacket(buffer, buffer.size)
                socket.receive(packet)
                val text = String(packet.data, 0, packet.length).trim()
                val parts = text.split("|")
                if (parts.size >= 3 && parts[0] == "PSWC") {
                    val ip = parts[1]
                    val pcPort = parts[2].toIntOrNull() ?: 8080
                    val name = parts.getOrNull(3) ?: "PC"
                    runOnUiThread {
                        host.setText(ip)
                        port.setText(pcPort.toString())
                        status.text = "Found $name at $ip"
                        findPc.isEnabled = true
                    }
                } else {
                    throw IllegalStateException("Unexpected discovery reply")
                }
            } catch (e: Exception) {
                runOnUiThread {
                    status.text = getString(R.string.discovery_failed)
                    findPc.isEnabled = true
                }
            } finally {
                socket?.close()
            }
        }
    }

    private fun setUi(running: Boolean, message: String) {
        status.text = "Status: $message"
        start.isEnabled = !running
        stop.isEnabled = running
        usbMode.isEnabled = !running
        wifiMode.isEnabled = !running
        resolution.isEnabled = !running
        fps.isEnabled = !running
        quality.isEnabled = !running
        host.isEnabled = !running && wifiMode.isChecked
        findPc.isEnabled = !running && wifiMode.isChecked
    }

    private fun loadSettings() {
        wifiHost = prefs.getString("wifiHost", "") ?: ""
        usbMode.isChecked = prefs.getBoolean("usb", true)
        wifiMode.isChecked = !usbMode.isChecked
        host.setText(if (usbMode.isChecked) "127.0.0.1" else wifiHost)
        port.setText(prefs.getInt("port", 8080).toString())
        resolution.setSelection(prefs.getInt("resolution", 0).coerceIn(0, 1))
        fps.setSelection(prefs.getInt("fps", 1).coerceIn(0, 1))
        quality.setSelection(prefs.getInt("quality", 1).coerceIn(0, 2))
    }

    private fun saveSettings() {
        val editor = prefs.edit()
        editor.putBoolean("usb", usbMode.isChecked)
        if (wifiMode.isChecked) editor.putString("wifiHost", host.text.toString().trim())
        editor.putInt("port", port.text.toString().toIntOrNull() ?: 8080)
        editor.putInt("resolution", resolution.selectedItemPosition)
        editor.putInt("fps", fps.selectedItemPosition)
        editor.putInt("quality", quality.selectedItemPosition)
        editor.apply()
    }
}
