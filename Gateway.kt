package com.smsgateway

import android.app.Activity
import android.content.Context
import android.telephony.SmsManager
import java.security.SecureRandom
import java.util.Collections
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicLong

/** Shared state: the outgoing queue, the message log and the API key. */
object Gateway {
    const val PORT = 8080
    const val DEFAULT_DELAY_MS = 3000L

    class Msg(
        val id: Long,
        val to: String,
        val text: String,
        val sim: Int?,
        val delayMs: Long,
    ) {
        @Volatile var status = "queued"      // queued -> sending -> sent | failed
        @Volatile var error: String? = null
        @Volatile var parts = 1
        @Volatile var okParts = 0
        val created = System.currentTimeMillis()
    }

    val queue = LinkedBlockingQueue<Msg>()
    private val ids = AtomicLong(System.currentTimeMillis() / 1000)

    private val msgs: MutableMap<Long, Msg> = Collections.synchronizedMap(
        object : LinkedHashMap<Long, Msg>() {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Msg>?) = size > 500
        }
    )

    fun enqueue(to: String, text: String, sim: Int?, delayMs: Long): Msg {
        val m = Msg(ids.incrementAndGet(), to, text, sim, delayMs)
        msgs[m.id] = m
        queue.add(m)
        return m
    }

    fun recent(limit: Int): List<Msg> = synchronized(msgs) { msgs.values.toList() }.takeLast(limit).reversed()

    fun counts(): Map<String, Int> = synchronized(msgs) {
        msgs.values.groupingBy { it.status }.eachCount()
    }

    fun clearQueue() {
        val drained = ArrayList<Msg>()
        queue.drainTo(drained)
        drained.forEach { it.status = "failed"; it.error = "cancelled" }
    }

    /** Called from the SMS "sent" broadcast, once per message part. */
    fun onSentResult(id: Long, resultCode: Int) {
        val m = msgs[id] ?: return
        if (resultCode != Activity.RESULT_OK) {
            m.status = "failed"
            m.error = when (resultCode) {
                SmsManager.RESULT_ERROR_GENERIC_FAILURE -> "generic failure (check balance / SIM)"
                SmsManager.RESULT_ERROR_NO_SERVICE -> "no network service"
                SmsManager.RESULT_ERROR_RADIO_OFF -> "radio off / airplane mode"
                SmsManager.RESULT_ERROR_NULL_PDU -> "invalid message"
                else -> "error code $resultCode"
            }
        } else {
            m.okParts++
            if (m.okParts >= m.parts && m.status != "failed") m.status = "sent"
        }
    }

    fun apiKey(ctx: Context): String {
        val p = ctx.getSharedPreferences("gw", Context.MODE_PRIVATE)
        p.getString("key", null)?.let { return it }
        return newApiKey(ctx)
    }

    fun newApiKey(ctx: Context): String {
        val bytes = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val key = bytes.joinToString("") { "%02x".format(it) }
        ctx.getSharedPreferences("gw", Context.MODE_PRIVATE).edit().putString("key", key).apply()
        return key
    }
}
