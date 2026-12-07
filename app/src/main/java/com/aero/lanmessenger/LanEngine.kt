package com.aero.lanmessenger

import android.content.Context
import android.net.wifi.WifiManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap

class LanEngine(private val context: Context) {

    companion object {
        const val UDP_PORT = 37020
        const val TCP_PORT = 37021
        const val APP_VERSION = "1.5.6"
        private const val PREFS_NAME = "aero_lan_prefs"
        private const val MAX_FRAME_SIZE = 32 * 1024 * 1024
    }

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    var username: String = prefs.getString("username", android.os.Build.MODEL ?: "Android User") ?: "Android User"
        private set
    var desk: String = prefs.getString("desk", "Mobile Station") ?: "Mobile Station"
        private set
    var passphrase: String = prefs.getString("passphrase", "AeroNetworkSecret") ?: "AeroNetworkSecret"
        private set
    var status: String = prefs.getString("status", "Available") ?: "Available"
        private set

    private val manualIps: MutableSet<String> = prefs.getStringSet("manual_ips", emptySet())?.toMutableSet() ?: mutableSetOf()

    private val crypto = CryptoManager(passphrase)
    private var multicastLock: WifiManager.MulticastLock? = null
    private var udpSocket: DatagramSocket? = null
    private var tcpServer: ServerSocket? = null
    private var running = false
    private var jobs = mutableListOf<Job>()

    private val peerMap = ConcurrentHashMap<String, PeerStation>()

    private val _localIp = MutableStateFlow(resolveLocalIp())
    val localIp: StateFlow<String> = _localIp.asStateFlow()

    private val _peers = MutableStateFlow<List<PeerStation>>(emptyList())
    val peers: StateFlow<List<PeerStation>> = _peers.asStateFlow()

    private val _messages = MutableStateFlow<Map<String, List<ChatMessage>>>(emptyMap())
    val messages: StateFlow<Map<String, List<ChatMessage>>> = _messages.asStateFlow()

    private val _unreadCounts = MutableStateFlow<Map<String, Int>>(emptyMap())
    val unreadCounts: StateFlow<Map<String, Int>> = _unreadCounts.asStateFlow()

    @Volatile
    var activeChannelId: String? = null

    fun start() {
        if (running) return
        running = true
        _localIp.value = resolveLocalIp()

        try {
            val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            multicastLock = wifi?.createMulticastLock("AeroLanMulticast")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (_: Exception) {}

        try {
            udpSocket = DatagramSocket(null).apply {
                reuseAddress = true
                broadcast = true
                bind(InetSocketAddress(UDP_PORT))
            }
        } catch (_: Exception) {}

        try {
            tcpServer = ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(TCP_PORT))
            }
        } catch (_: Exception) {}

        // Seed saved cross-subnet manual IPs so they appear and get probed immediately
        for (ip in manualIps) {
            if (!peerMap.containsKey(ip)) {
                peerMap[ip] = PeerStation(ip = ip, user = ip, desk = "Remote Subnet", isOnline = false)
            }
        }
        emitPeers()

        jobs += scope.launch { udpListenLoop() }
        jobs += scope.launch { tcpListenLoop() }
        jobs += scope.launch { beaconLoop() }
        jobs += scope.launch { watchdogLoop() }
    }

    fun stop() {
        running = false
        try {
            val bye = JSONObject().put("type", "OFFLINE").put("ip", _localIp.value).toString().toByteArray()
            udpSocket?.send(DatagramPacket(bye, bye.size, InetAddress.getByName("255.255.255.255"), UDP_PORT))
        } catch (_: Exception) {}

        jobs.forEach { it.cancel() }
        jobs.clear()
        try { udpSocket?.close() } catch (_: Exception) {}
        try { tcpServer?.close() } catch (_: Exception) {}
        try { multicastLock?.release() } catch (_: Exception) {}
    }

    fun updateProfile(newUser: String, newDesk: String, newPassphrase: String, newStatus: String) {
        username = newUser.ifBlank { "Android User" }
        desk = newDesk.ifBlank { "Mobile Station" }
        passphrase = newPassphrase.ifBlank { "AeroNetworkSecret" }
        status = newStatus
        crypto.setPassphrase(passphrase)

        prefs.edit()
            .putString("username", username)
            .putString("desk", desk)
            .putString("passphrase", passphrase)
            .putString("status", status)
            .apply()

        scope.launch { sendPresenceBeacon() }
    }

    fun clearUnread(channelId: String) {
        _unreadCounts.update { it - channelId }
    }

    fun addManualStationIps(rawIps: String, onResult: (String) -> Unit) {
        val ips = rawIps.split(",", ";", " ", "\n")
            .map { it.trim() }
            .filter { it.isNotEmpty() && it != _localIp.value }
        if (ips.isEmpty()) {
            onResult("Enter at least one valid IP (e.g. 172.16.12.6)")
            return
        }
        manualIps.addAll(ips)
        prefs.edit().putStringSet("manual_ips", manualIps.toSet()).apply()

        scope.launch {
            val results = mutableListOf<String>()
            for (ip in ips) {
                if (!peerMap.containsKey(ip)) {
                    peerMap[ip] = PeerStation(ip = ip, user = ip, desk = "Remote Subnet", isOnline = false)
                }
                val ok = probeSinglePeerTcp(ip)
                results += if (ok) "✅ $ip connected" else "❌ $ip unreachable (check router/firewall port 37021)"
            }
            emitPeers()
            kotlinx.coroutines.withContext(Dispatchers.Main) {
                onResult(results.joinToString("\n"))
            }
        }
    }

    fun sendChatMessage(channelId: String, text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return

        val isBroadcast = (channelId == "all")
        val tsSec = System.currentTimeMillis() / 1000.0
        val msg = ChatMessage(
            channelId = channelId,
            sender = username,
            content = clean,
            timestampMs = System.currentTimeMillis(),
            isMe = true,
            isBroadcast = isBroadcast
        )
        appendMessage(channelId, msg)

        scope.launch {
            val payloadJson = JSONObject().apply {
                put("type", if (isBroadcast) "BROADCAST" else "CHAT")
                put("sender", username)
                put("desk", desk)
                put("content", clean)
                put("timestamp", tsSec)
                if (isBroadcast) put("channel", "all")
            }
            val encrypted = crypto.encryptJson(payloadJson)

            if (isBroadcast) {
                for (target in getBroadcastTargets()) {
                    try {
                        udpSocket?.send(DatagramPacket(encrypted, encrypted.size, InetAddress.getByName(target), UDP_PORT))
                    } catch (_: Exception) {}
                }
                peerMap.keys.forEach { ip ->
                    if (ip != _localIp.value) {
                        sendTcpFrame(ip, encrypted)
                    }
                }
            } else {
                sendTcpFrame(channelId, encrypted)
            }
        }
    }

    private fun appendMessage(channelId: String, msg: ChatMessage) {
        _messages.update { current ->
            val list = current[channelId].orEmpty() + msg
            current + (channelId to list)
        }
        if (!msg.isMe && activeChannelId != channelId) {
            _unreadCounts.update { current ->
                current + (channelId to ((current[channelId] ?: 0) + 1))
            }
        }
    }

    private suspend fun beaconLoop() {
        var tick = 0
        while (running && scope.isActive) {
            _localIp.value = resolveLocalIp()
            sendPresenceBeacon()
            if (tick % 3 == 0) {
                probeOfflinePeersTcp()
            }
            tick++
            delay(4000)
        }
    }

    private fun sendPresenceBeacon() {
        val myIp = _localIp.value
        val data = JSONObject().apply {
            put("type", "HEARTBEAT")
            put("user", username)
            put("desk", desk)
            put("status", status)
            put("ip", myIp)
            put("version", APP_VERSION)
        }.toString().toByteArray(Charsets.UTF_8)

        val targets = (getBroadcastTargets() + peerMap.keys + manualIps).toSet()
        for (target in targets) {
            if (target == myIp || target == "127.0.0.1") continue
            try {
                udpSocket?.send(DatagramPacket(data, data.size, InetAddress.getByName(target), UDP_PORT))
            } catch (_: Exception) {}
        }
    }

    private fun probeSinglePeerTcp(ip: String): Boolean {
        return try {
            Socket().use { sock ->
                sock.connect(InetSocketAddress(ip, TCP_PORT), 2000)
                sock.soTimeout = 2000
                val probe = crypto.encryptJson(JSONObject().apply {
                    put("type", "HEARTBEAT")
                    put("user", username)
                    put("desk", desk)
                    put("status", status)
                    put("version", APP_VERSION)
                })
                writeFrame(DataOutputStream(sock.getOutputStream()), probe)
                val respBytes = readFrame(DataInputStream(sock.getInputStream()))
                val resp = crypto.decryptJson(respBytes)
                if (resp.optString("type") == "HEARTBEAT_ACK") {
                    upsertPeer(
                        ip = ip,
                        user = resp.optString("user", peerMap[ip]?.user ?: ip),
                        desk = resp.optString("desk", peerMap[ip]?.desk ?: "Station"),
                        status = resp.optString("status", "Available"),
                        version = resp.optString("version", APP_VERSION)
                    )
                    return true
                }
            }
            false
        } catch (_: Exception) {
            false
        }
    }

    private fun probeOfflinePeersTcp() {
        val myIp = _localIp.value
        val candidates = (peerMap.keys + manualIps).toSet()
        for (ip in candidates) {
            val peer = peerMap[ip]
            if (ip == myIp || (peer != null && peer.isOnline)) continue
            probeSinglePeerTcp(ip)
        }
    }

    private suspend fun watchdogLoop() {
        while (running && scope.isActive) {
            val now = System.currentTimeMillis()
            var changed = false
            for ((ip, peer) in peerMap) {
                if (peer.isOnline && now - peer.lastSeenMs > 20_000L) {
                    peerMap[ip] = peer.copy(isOnline = false)
                    changed = true
                }
            }
            if (changed) emitPeers()
            delay(2500)
        }
    }

    private suspend fun udpListenLoop() {
        val buf = ByteArray(65535)
        while (running && scope.isActive) {
            try {
                val pkt = DatagramPacket(buf, buf.size)
                udpSocket?.receive(pkt) ?: break
                val senderIp = pkt.address.hostAddress ?: continue
                if (senderIp == _localIp.value || senderIp.startsWith("127.")) continue
                val data = pkt.data.copyOfRange(0, pkt.length)

                val handledPlain = try {
                    val json = JSONObject(String(data, Charsets.UTF_8))
                    when (json.optString("type")) {
                        "HEARTBEAT" -> {
                            upsertPeer(
                                ip = senderIp,
                                user = json.optString("user", "Colleague"),
                                desk = json.optString("desk", "Station"),
                                status = json.optString("status", "Available"),
                                version = json.optString("version", "1.5.6")
                            )
                            true
                        }
                        "OFFLINE" -> {
                            peerMap[senderIp]?.let {
                                peerMap[senderIp] = it.copy(isOnline = false)
                                emitPeers()
                            }
                            true
                        }
                        else -> false
                    }
                } catch (_: Exception) {
                    false
                }

                if (!handledPlain) {
                    try {
                        val dec = crypto.decryptJson(data)
                        val mType = dec.optString("type")
                        if (mType == "BROADCAST" || mType == "CHAT") {
                            val sName = dec.optString("sender", "Colleague")
                            val content = dec.optString("content", "")
                            if (sName != username) {
                                val ch = if (mType == "BROADCAST") "all" else senderIp
                                appendMessage(
                                    ch,
                                    ChatMessage(
                                        channelId = ch,
                                        sender = sName,
                                        content = content,
                                        isMe = false,
                                        isBroadcast = (mType == "BROADCAST")
                                    )
                                )
                            }
                        }
                    } catch (_: Exception) {}
                }
            } catch (_: Exception) {
                if (!running) break
            }
        }
    }

    private suspend fun tcpListenLoop() {
        while (running && scope.isActive) {
            try {
                val client = tcpServer?.accept() ?: break
                scope.launch { handleTcpClient(client) }
            } catch (_: Exception) {
                if (!running) break
            }
        }
    }

    private fun handleTcpClient(sock: Socket) {
        sock.use { s ->
            try {
                s.soTimeout = 15_000
                val senderIp = s.inetAddress.hostAddress ?: return
                val din = DataInputStream(s.getInputStream())
                val dout = DataOutputStream(s.getOutputStream())
                val payload = readFrame(din)
                val msg = crypto.decryptJson(payload)
                val mType = msg.optString("type")

                if (senderIp != _localIp.value && !senderIp.startsWith("127.")) {
                    val sName = msg.optString("sender", msg.optString("user", peerMap[senderIp]?.user ?: "Colleague"))
                    val sDesk = msg.optString("desk", peerMap[senderIp]?.desk ?: "Station")
                    val sStat = msg.optString("status", peerMap[senderIp]?.status ?: "Available")
                    upsertPeer(senderIp, sName, sDesk, sStat, msg.optString("version", APP_VERSION))
                }

                when (mType) {
                    "HEARTBEAT" -> {
                        val ack = crypto.encryptJson(JSONObject().apply {
                            put("type", "HEARTBEAT_ACK")
                            put("user", username)
                            put("desk", desk)
                            put("status", status)
                            put("version", APP_VERSION)
                        })
                        writeFrame(dout, ack)
                    }
                    "CHAT", "BROADCAST" -> {
                        val isBcast = (mType == "BROADCAST") || msg.optBoolean("is_broadcast", false)
                        val ch = if (isBcast) "all" else senderIp
                        val sName = msg.optString("sender", "Colleague")
                        val content = msg.optString("content", "")
                        if (!(isBcast && sName == username)) {
                            appendMessage(
                                ch,
                                ChatMessage(
                                    channelId = ch,
                                    sender = sName,
                                    content = content,
                                    isMe = false,
                                    isBroadcast = isBcast
                                )
                            )
                        }
                        writeFrame(dout, crypto.encryptJson(JSONObject().put("status", "ACK")))
                    }
                    "GIF_MSG" -> {
                        val isBcast = msg.optBoolean("is_broadcast", false)
                        val ch = if (isBcast) "all" else senderIp
                        val sName = msg.optString("sender", "Colleague")
                        val gifName = msg.optString("gif_name", "GIF")
                        appendMessage(
                            ch,
                            ChatMessage(
                                channelId = ch,
                                sender = sName,
                                content = "🎞️ [GIF: $gifName]",
                                isMe = false,
                                isBroadcast = isBcast
                            )
                        )
                        writeFrame(dout, crypto.encryptJson(JSONObject().put("status", "ACK")))
                    }
                    else -> {
                        writeFrame(dout, crypto.encryptJson(JSONObject().put("status", "ACK")))
                    }
                }
            } catch (_: Exception) {}
        }
    }

    private fun upsertPeer(ip: String, user: String, desk: String, status: String, version: String) {
        peerMap[ip] = PeerStation(
            ip = ip,
            user = user,
            desk = desk,
            status = status,
            version = version,
            lastSeenMs = System.currentTimeMillis(),
            isOnline = true
        )
        emitPeers()
    }

    private fun emitPeers() {
        _peers.value = peerMap.values.sortedWith(compareByDescending<PeerStation> { it.isOnline }.thenBy { it.user })
    }

    private fun sendTcpFrame(targetIp: String, encryptedPayload: ByteArray) {
        try {
            Socket().use { s ->
                s.connect(InetSocketAddress(targetIp, TCP_PORT), 4000)
                s.soTimeout = 5000
                writeFrame(DataOutputStream(s.getOutputStream()), encryptedPayload)
                try { readFrame(DataInputStream(s.getInputStream())) } catch (_: Exception) {}
            }
        } catch (_: Exception) {}
    }

    private fun writeFrame(out: DataOutputStream, data: ByteArray) {
        out.writeInt(data.size)
        out.write(data)
        out.flush()
    }

    private fun readFrame(input: DataInputStream): ByteArray {
        val len = input.readInt()
        if (len < 0 || len > MAX_FRAME_SIZE) {
            throw IllegalArgumentException("Invalid frame size: $len")
        }
        val buf = ByteArray(len)
        input.readFully(buf)
        return buf
    }

    private fun getBroadcastTargets(): List<String> {
        val targets = linkedSetOf("255.255.255.255")
        val ip = _localIp.value
        val parts = ip.split(".")
        if (parts.size == 4 && ip != "127.0.0.1") {
            targets.add("${parts[0]}.${parts[1]}.${parts[2]}.255")
        }
        return targets.toList()
    }

    private fun resolveLocalIp(): String {
        return try {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback }
                .flatMap { it.inetAddresses.toList() }
                .firstOrNull { it is Inet4Address && !it.isLoopbackAddress }
                ?.hostAddress ?: "127.0.0.1"
        } catch (_: Exception) {
            "127.0.0.1"
        }
    }
}
