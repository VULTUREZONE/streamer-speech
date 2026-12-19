package com.ice.streamerspeech

import com.google.gson.Gson
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class ObsOverlayServer(private val port: Int = 8765) {

    data class ObsMsg(
        val seq: Long,
        val platform: String,
        val role: String,
        val author: String,
        val text: String,
        val speakText: String,
        val avatarUrl: String = ""
    )

    private val gson = Gson()
    private val running = AtomicBoolean(false)
    private val executor = Executors.newCachedThreadPool()
    private var serverSocket: ServerSocket? = null
    private val seqGen = AtomicLong(0)
    private val recentMessages = ArrayDeque<ObsMsg>()

    @Volatile var chatOn: Boolean = true
    @Volatile var voiceOn: Boolean = false
    @Volatile var speechRate: Float = 1.0f
    @Volatile var pitch: Float = 1.0f
    @Volatile var clearToken: Long = 0L

    fun getOverlayUrl(): String {
        return "http://${getLocalIpAddress()}:$port/obs"
    }

    fun start() {
        if (running.getAndSet(true)) return
        executor.execute {
            try {
                serverSocket = ServerSocket(port)
                while (running.get()) {
                    val client = serverSocket?.accept() ?: break
                    executor.execute { handleClient(client) }
                }
            } catch (_: Exception) {
                running.set(false)
            }
        }
    }

    fun stop() {
        running.set(false)
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null
    }

    fun publishMessage(msg: ChatMessage, speakText: String?) {
        val item = ObsMsg(
            seq = seqGen.incrementAndGet(),
            platform = msg.platform.badge,
            role = msg.primaryRoleLabel() ?: "",
            author = msg.author,
            text = msg.text,
            speakText = speakText ?: "",
            avatarUrl = msg.avatarUrl
        )
        synchronized(recentMessages) {
            recentMessages.addLast(item)
            while (recentMessages.size > 25) {
                recentMessages.removeFirst()
            }
        }
    }

    fun triggerClearOrSkip() {
        clearToken = System.currentTimeMillis()
    }

    private fun handleClient(socket: Socket) {
        try {
            socket.soTimeout = 3000
            val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
            val reqLine = reader.readLine() ?: return
            val path = reqLine.split(" ").getOrNull(1)?.substringBefore("?") ?: "/obs"
            val out = socket.getOutputStream()

            when (path) {
                "/state" -> {
                    val snapshot = synchronized(recentMessages) { recentMessages.toList() }
                    val payload = mapOf(
                        "chatOn" to chatOn,
                        "voiceOn" to voiceOn,
                        "rate" to speechRate,
                        "pitch" to pitch,
                        "clearToken" to clearToken,
                        "messages" to snapshot
                    )
                    sendResponse(out, "200 OK", "application/json; charset=utf-8", gson.toJson(payload))
                }
                else -> {
                    sendResponse(out, "200 OK", "text/html; charset=utf-8", OBS_HTML)
                }
            }
        } catch (_: Exception) {
        } finally {
            try { socket.close() } catch (_: Exception) {}
        }
    }

    private fun sendResponse(out: OutputStream, status: String, contentType: String, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val header = buildString {
            append("HTTP/1.1 $status\r\n")
            append("Content-Type: $contentType\r\n")
            append("Access-Control-Allow-Origin: *\r\n")
            append("Cache-Control: no-cache\r\n")
            append("Content-Length: ${bytes.size}\r\n")
            append("Connection: close\r\n\r\n")
        }.toByteArray(Charsets.UTF_8)
        out.write(header)
        out.write(bytes)
        out.flush()
    }

    private fun getLocalIpAddress(): String {
        try {
            val ifaces = NetworkInterface.getNetworkInterfaces()
            while (ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (!addr.isLoopbackAddress && addr is Inet4Address) {
                        return addr.hostAddress ?: "127.0.0.1"
                    }
                }
            }
        } catch (_: Exception) {
        }
        return "127.0.0.1"
    }

    companion object {
        private val OBS_HTML = """<!DOCTYPE html>
<html>
<head>
<meta charset="utf-8" />
<title>StreamerSpeech OBS Overlay</title>
<style>
  html, body { margin:0; padding:0; background:transparent; font-family: system-ui, -apple-system, sans-serif; overflow:hidden; }
  #feed { display:flex; flex-direction:column; gap:6px; padding:12px; max-width:440px; }
  .row { display:flex; align-items:flex-start; gap:8px; background:rgba(15,18,26,0.86); color:#f8fafc; border-left:3px solid #6366f1; border-radius:8px; padding:7px 10px; font-size:14px; line-height:1.3; backdrop-filter:blur(4px); }
  .avatar { width:24px; height:24px; border-radius:50%; object-fit:cover; flex-shrink:0; margin-top:2px; background:#252c3d; }
  .content { flex:1; min-width:0; }
  .row.YT { border-left-color:#ef4444; }
  .row.TW { border-left-color:#9146ff; }
  .row.KK { border-left-color:#53fc18; }
  .meta { font-size:11px; color:#94a3b8; margin-bottom:2px; font-weight:700; }
  .badge { display:inline-block; padding:1px 5px; border-radius:4px; font-size:9px; margin-right:5px; color:#fff; background:#334155; }
  .badge.YT { background:#ef4444; }
  .badge.TW { background:#9146ff; }
  .badge.KK { background:#53fc18; color:#000; }
  .role { background:#f59e0b; color:#000; }
</style>
</head>
<body>
<div id="feed"></div>
<script>
let lastSeq = 0;
let lastClear = 0;
const feed = document.getElementById('feed');

function speak(text, rate, pitch) {
  if (!text || !('speechSynthesis' in window)) return;
  try {
    const u = new SpeechSynthesisUtterance(text);
    u.rate = Math.min(2, Math.max(0.6, rate || 1));
    u.pitch = Math.min(1.6, Math.max(0.6, pitch || 1));
    window.speechSynthesis.speak(u);
  } catch (e) {}
}

async function poll() {
  try {
    const r = await fetch('/state', { cache: 'no-store' });
    const d = await r.json();
    feed.style.display = d.chatOn ? 'flex' : 'none';
    if (d.clearToken && d.clearToken !== lastClear) {
      lastClear = d.clearToken;
      if ('speechSynthesis' in window) window.speechSynthesis.cancel();
    }
    const msgs = d.messages || [];
    if (lastSeq === 0 && msgs.length > 0) {
      lastSeq = msgs[msgs.length - 1].seq;
    } else {
      for (const m of msgs) {
        if (m.seq <= lastSeq) continue;
        lastSeq = m.seq;
        if (d.voiceOn && m.speakText) speak(m.speakText, d.rate, d.pitch);
      }
    }
    if (d.chatOn) {
      feed.innerHTML = '';
      msgs.slice(-10).forEach(m => {
        const div = document.createElement('div');
        div.className = 'row ' + m.platform;
        if (m.avatarUrl) {
          const img = document.createElement('img');
          img.className = 'avatar';
          img.src = m.avatarUrl;
          img.onerror = () => { img.style.display = 'none'; };
          div.appendChild(img);
        }
        const wrap = document.createElement('div');
        wrap.className = 'content';
        const meta = document.createElement('div');
        meta.className = 'meta';
        meta.innerHTML = '<span class="badge ' + m.platform + '">' + m.platform + '</span>' +
          (m.role ? '<span class="badge role">' + m.role + '</span>' : '') + m.author;
        const body = document.createElement('div');
        body.textContent = m.text;
        wrap.appendChild(meta);
        wrap.appendChild(body);
        div.appendChild(wrap);
        feed.appendChild(div);
      });
    }
  } catch (e) {}
}
setInterval(poll, 700);
poll();
</script>
</body>
</html>"""
    }
}
