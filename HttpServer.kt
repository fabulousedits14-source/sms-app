package com.smsgateway

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.Executors

/** Tiny dependency-free HTTP/1.1 server exposing the gateway API. */
class HttpServer(private val port: Int, private val apiKey: () -> String) {

    private var server: ServerSocket? = null
    private val pool = Executors.newCachedThreadPool()

    fun start() {
        val ss = ServerSocket()
        ss.reuseAddress = true
        ss.bind(InetSocketAddress(port))
        server = ss
        pool.execute {
            while (!ss.isClosed) {
                try {
                    val s = ss.accept()
                    pool.execute { handle(s) }
                } catch (e: IOException) {
                    break
                }
            }
        }
    }

    fun stop() {
        try { server?.close() } catch (_: IOException) {}
        pool.shutdownNow()
    }

    // ---------- request handling ----------

    private class Req(val method: String, val path: String, val query: Map<String, String>,
                      val headers: Map<String, String>, val body: String)

    private fun handle(s: Socket) {
        s.use {
            try {
                s.soTimeout = 10_000
                val req = parse(s.getInputStream()) ?: return
                val (code, json) = route(req)
                respond(s, code, json)
            } catch (e: Exception) {
                try { respond(s, 400, JSONObject().put("error", e.message ?: "bad request")) } catch (_: Exception) {}
            }
        }
    }

    private fun route(r: Req): Pair<Int, JSONObject> {
        if (r.path == "/ping") return 200 to JSONObject().put("ok", true).put("app", "sms-gateway")

        val given = r.headers["x-api-key"]
            ?: r.headers["authorization"]?.removePrefix("Bearer ")?.trim()
        if (given == null || !MessageDigest.isEqual(given.toByteArray(), apiKey().toByteArray()))
            return 401 to JSONObject().put("error", "invalid or missing API key")

        return when {
            r.method == "GET" && (r.path == "/status" || r.path == "/") -> 200 to status()
            r.method == "GET" && r.path == "/messages" -> {
                val limit = (r.query["limit"]?.toIntOrNull() ?: 50).coerceIn(1, 500)
                val arr = JSONArray()
                Gateway.recent(limit).forEach { arr.put(msgJson(it)) }
                200 to JSONObject().put("messages", arr)
            }
            r.method == "POST" && r.path == "/send" -> send(JSONObject(r.body))
            r.method == "POST" && r.path == "/bulk" -> bulk(JSONObject(r.body))
            r.method == "POST" && r.path == "/cancel" -> {
                Gateway.clearQueue(); 200 to JSONObject().put("cancelled", true)
            }
            else -> 404 to JSONObject().put("error", "not found")
        }
    }

    private fun status() = JSONObject()
        .put("status", "running")
        .put("queued", Gateway.queue.size)
        .put("counts", JSONObject(Gateway.counts() as Map<*, *>))

    private fun msgJson(m: Gateway.Msg) = JSONObject()
        .put("id", m.id).put("to", m.to).put("status", m.status)
        .put("error", m.error ?: JSONObject.NULL)

    private fun cleanNumber(n: String): String {
        val c = n.replace(Regex("[\\s\\-().]"), "")
        require(Regex("^\\+?[0-9]{6,15}$").matches(c)) { "invalid phone number: $n" }
        return c
    }

    private fun delayOf(o: JSONObject): Long =
        if (o.has("delay_seconds")) (o.getDouble("delay_seconds") * 1000).toLong().coerceIn(500, 120_000)
        else Gateway.DEFAULT_DELAY_MS

    private fun simOf(o: JSONObject): Int? = if (o.has("sim")) o.getInt("sim") else null

    private fun checkText(t: String): String {
        require(t.isNotBlank()) { "message is empty" }
        require(t.length <= 1600) { "message too long (max 1600 chars)" }
        return t
    }

    private fun send(o: JSONObject): Pair<Int, JSONObject> {
        val m = Gateway.enqueue(cleanNumber(o.getString("to")), checkText(o.getString("message")), simOf(o), delayOf(o))
        return 202 to JSONObject().put("queued", 1).put("id", m.id)
    }

    /**
     * Two shapes:
     *  {"numbers": ["+2557..", ...], "message": "Hello"}            same text to everybody
     *  {"messages": [{"to": "+2557..", "message": "Hi Amina"}, ...]} personalised texts
     * Optional: "delay_seconds", "sim" (0 = SIM 1, 1 = SIM 2)
     */
    private fun bulk(o: JSONObject): Pair<Int, JSONObject> {
        val sim = simOf(o); val delay = delayOf(o)
        val items = ArrayList<Pair<String, String>>()
        if (o.has("numbers")) {
            val text = checkText(o.getString("message"))
            val a = o.getJSONArray("numbers")
            for (i in 0 until a.length()) items.add(cleanNumber(a.getString(i)) to text)
        } else {
            val a = o.getJSONArray("messages")
            for (i in 0 until a.length()) {
                val e = a.getJSONObject(i)
                items.add(cleanNumber(e.getString("to")) to checkText(e.getString("message")))
            }
        }
        require(items.isNotEmpty()) { "no recipients" }
        require(items.size <= 1000) { "max 1000 messages per request" }
        val ids = JSONArray()
        items.forEach { (to, text) -> ids.put(Gateway.enqueue(to, text, sim, delay).id) }
        return 202 to JSONObject().put("queued", items.size).put("ids", ids)
    }

    // ---------- minimal HTTP parsing / writing ----------

    private fun readLine(i: InputStream): String? {
        val b = ByteArrayOutputStream()
        while (true) {
            val c = i.read()
            if (c == -1) return if (b.size() == 0) null else b.toString("ISO-8859-1")
            if (c == '\n'.code) break
            if (c != '\r'.code) b.write(c)
            if (b.size() > 16_384) throw IOException("header too long")
        }
        return b.toString("ISO-8859-1")
    }

    private fun parse(i: InputStream): Req? {
        val first = readLine(i) ?: return null
        val p = first.split(" ")
        if (p.size < 2) return null
        val headers = HashMap<String, String>()
        while (true) {
            val line = readLine(i) ?: break
            if (line.isEmpty()) break
            val idx = line.indexOf(':')
            if (idx > 0) headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
        }
        val len = headers["content-length"]?.toIntOrNull() ?: 0
        if (len > 1_000_000) throw IOException("body too large")
        val body = ByteArray(len)
        var read = 0
        while (read < len) {
            val n = i.read(body, read, len - read)
            if (n < 0) break
            read += n
        }
        val target = p[1]
        val qi = target.indexOf('?')
        val path = if (qi >= 0) target.substring(0, qi) else target
        val query = HashMap<String, String>()
        if (qi >= 0) target.substring(qi + 1).split("&").forEach {
            val kv = it.split("=", limit = 2)
            if (kv.size == 2) query[kv[0]] = kv[1]
        }
        return Req(p[0].uppercase(), path, query, headers, String(body, Charsets.UTF_8))
    }

    private fun respond(s: Socket, code: Int, json: JSONObject) {
        val reason = when (code) { 200 -> "OK"; 202 -> "Accepted"; 400 -> "Bad Request"; 401 -> "Unauthorized"; 404 -> "Not Found"; else -> "Error" }
        val bytes = json.toString().toByteArray(Charsets.UTF_8)
        val out = s.getOutputStream()
        out.write(("HTTP/1.1 $code $reason\r\nContent-Type: application/json; charset=utf-8\r\n" +
                "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n").toByteArray())
        out.write(bytes)
        out.flush()
    }
}
