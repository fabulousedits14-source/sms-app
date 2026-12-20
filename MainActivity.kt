package com.smsgateway

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.net.Inet4Address
import java.net.NetworkInterface
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {

    private lateinit var statusView: TextView
    private lateinit var urlView: TextView
    private lateinit var keyView: TextView
    private lateinit var logView: TextView
    private lateinit var toggle: Button
    private val handler = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() { refresh(); handler.postDelayed(this, 1500) }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun label(text: String, size: Float = 14f, bold: Boolean = false) = TextView(this).apply {
        this.text = text; textSize = size
        if (bold) setTypeface(null, Typeface.BOLD)
        setPadding(0, dp(4), 0, dp(4))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(36), dp(20), dp(20))
        }
        root.addView(label("SMS Gateway", 26f, true))
        statusView = label("", 16f, true).also { root.addView(it) }

        root.addView(label("Address (type this into the laptop program):").apply { setPadding(0, dp(14), 0, 0) })
        urlView = label("", 18f, true).also { root.addView(it) }

        root.addView(label("API key (tap to copy):").apply { setPadding(0, dp(10), 0, 0) })
        keyView = label("", 15f).apply {
            setTextIsSelectable(false)
            setOnClickListener {
                (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager)
                    .setPrimaryClip(ClipData.newPlainText("api key", Gateway.apiKey(this@MainActivity)))
                Toast.makeText(this@MainActivity, "API key copied", Toast.LENGTH_SHORT).show()
            }
        }.also { root.addView(it) }

        toggle = Button(this).apply { setOnClickListener { onToggle() } }.also { root.addView(it) }
        root.addView(Button(this).apply {
            text = "Generate new API key"
            setOnClickListener { Gateway.newApiKey(this@MainActivity); refresh() }
        })
        root.addView(Button(this).apply {
            text = "Keep running in background (battery)"
            setOnClickListener { askBattery() }
        })

        root.addView(label("Recent messages", 16f, true).apply { setPadding(0, dp(14), 0, 0) })
        logView = TextView(this).apply { typeface = Typeface.MONOSPACE; textSize = 12f }
        root.addView(logView)

        setContentView(ScrollView(this).apply { addView(root) })
        requestPerms()
    }

    override fun onResume() { super.onResume(); handler.post(tick) }
    override fun onPause() { super.onPause(); handler.removeCallbacks(tick) }

    private fun needed(): Array<String> {
        val l = arrayListOf(Manifest.permission.SEND_SMS, Manifest.permission.READ_PHONE_STATE)
        if (Build.VERSION.SDK_INT >= 33) l.add(Manifest.permission.POST_NOTIFICATIONS)
        return l.toTypedArray()
    }

    private fun hasSms() = checkSelfPermission(Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED

    private fun requestPerms() {
        val missing = needed().filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), 1)
    }

    private fun onToggle() {
        if (GatewayService.isRunning) {
            startService(Intent(this, GatewayService::class.java).setAction(GatewayService.ACTION_STOP))
        } else {
            if (!hasSms()) {
                Toast.makeText(this, "Allow the SMS permission first", Toast.LENGTH_LONG).show()
                requestPerms(); return
            }
            startForegroundService(Intent(this, GatewayService::class.java))
        }
        handler.postDelayed({ refresh() }, 400)
    }

    private fun askBattery() {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        if (pm.isIgnoringBatteryOptimizations(packageName)) {
            Toast.makeText(this, "Already unrestricted", Toast.LENGTH_SHORT).show(); return
        }
        startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
    }

    private fun localIp(): String? = try {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .firstOrNull { it is Inet4Address && it.isSiteLocalAddress }?.hostAddress
    } catch (e: Exception) { null }

    private fun refresh() {
        val running = GatewayService.isRunning
        statusView.text = when {
            running -> "● Running"
            GatewayService.lastError != null -> "● Stopped - ${GatewayService.lastError}"
            else -> "○ Stopped"
        }
        toggle.text = if (running) "Stop gateway" else "Start gateway"
        val ip = localIp()
        urlView.text = if (ip != null) "http://$ip:${Gateway.PORT}" else "No Wi-Fi/hotspot address found"
        keyView.text = Gateway.apiKey(this)

        val c = Gateway.counts()
        val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)
        val sb = StringBuilder()
        sb.append("queued ${Gateway.queue.size}   sent ${c["sent"] ?: 0}   failed ${c["failed"] ?: 0}\n\n")
        Gateway.recent(40).forEach {
            sb.append(fmt.format(Date(it.created))).append("  ").append(it.to).append("  ").append(it.status)
            it.error?.let { e -> sb.append("  ($e)") }
            sb.append('\n')
        }
        logView.text = sb.toString()
    }
}
