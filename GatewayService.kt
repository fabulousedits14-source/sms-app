package com.smsgateway

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import java.util.concurrent.TimeUnit

class GatewayService : Service() {

    companion object {
        const val ACTION_STOP = "com.smsgateway.STOP"
        private const val ACTION_SENT = "com.smsgateway.SMS_SENT"
        private const val CHANNEL = "gateway"
        @Volatile var isRunning = false
        @Volatile var lastError: String? = null
    }

    private var http: HttpServer? = null
    private var worker: Thread? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var receiverRegistered = false

    private val sentReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            Gateway.onSentResult(i.getLongExtra("id", -1), resultCode)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (isRunning) return START_STICKY

        val n = buildNotification()
        if (Build.VERSION.SDK_INT >= 34)
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(1, n)

        try {
            http = HttpServer(Gateway.PORT) { Gateway.apiKey(this) }.also { it.start() }
        } catch (e: Exception) {
            lastError = "Could not start server: ${e.message}"
            stopSelf()
            return START_NOT_STICKY
        }
        lastError = null

        val filter = IntentFilter(ACTION_SENT)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(sentReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else registerReceiver(sentReceiver, filter)
        receiverRegistered = true

        wakeLock = (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "smsgateway:worker").apply { acquire() }

        isRunning = true
        worker = Thread({ workLoop() }, "sms-worker").also { it.start() }
        return START_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        worker?.interrupt()
        http?.stop()
        if (receiverRegistered) try { unregisterReceiver(sentReceiver) } catch (_: Exception) {}
        wakeLock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    private fun workLoop() {
        try {
            while (isRunning) {
                val m = Gateway.queue.poll(1, TimeUnit.SECONDS) ?: continue
                send(m)
                Thread.sleep(m.delayMs)
            }
        } catch (_: InterruptedException) {
        }
    }

    @Suppress("DEPRECATION")
    private fun smsManager(sim: Int?): SmsManager {
        if (sim != null) {
            val sub = getSystemService(SubscriptionManager::class.java)
            val info = sub.activeSubscriptionInfoList?.firstOrNull { it.simSlotIndex == sim }
            if (info != null) {
                return if (Build.VERSION.SDK_INT >= 31)
                    getSystemService(SmsManager::class.java).createForSubscriptionId(info.subscriptionId)
                else SmsManager.getSmsManagerForSubscriptionId(info.subscriptionId)
            }
        }
        return if (Build.VERSION.SDK_INT >= 31) getSystemService(SmsManager::class.java)
        else SmsManager.getDefault()
    }

    private fun send(m: Gateway.Msg) {
        try {
            val sm = smsManager(m.sim)
            val parts = sm.divideMessage(m.text)
            m.parts = parts.size
            m.status = "sending"
            val sent = ArrayList<PendingIntent>()
            for (i in parts.indices) {
                val intent = Intent(ACTION_SENT).setPackage(packageName).putExtra("id", m.id)
                sent.add(
                    PendingIntent.getBroadcast(
                        this, (m.id % 1_000_000).toInt() * 10 + i, intent,
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                    )
                )
            }
            if (parts.size == 1) sm.sendTextMessage(m.to, null, m.text, sent[0], null)
            else sm.sendMultipartTextMessage(m.to, null, parts, sent, null)
        } catch (e: Exception) {
            m.status = "failed"
            m.error = e.message ?: e.javaClass.simpleName
        }
    }

    private fun buildNotification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "SMS Gateway", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setContentTitle("SMS Gateway is running")
            .setContentText("Port ${Gateway.PORT} - waiting for messages to send")
            .setSmallIcon(android.R.drawable.sym_action_email)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }
}
