package com.aero.lanmessenger

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.BitmapFactory
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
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
import org.json.JSONArray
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
import java.util.concurrent.atomic.AtomicBoolean

class LanEngine(private val context: Context) {

    companion object {
        const val UDP_PORT = 37020
        const val TCP_PORT = 37021
        const val APP_VERSION = "1.6.2"
        private const val PREFS_NAME = "aero_lan_prefs"
        private const val HISTORY_KEY = "chat_history_json"
        private const val MAX_FRAME_SIZE = 32 * 1024 * 1024
        private const val SAMPLE_RATE = 16000
    }

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _settings = MutableStateFlow(loadSettings())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    val username: String get() = _settings.value.username
    val desk: String get() = _settings.value.desk
    val passphrase: String get() = _settings.value.passphrase
    val status: String get() = _settings.value.status

    private val manualIps: MutableSet<String> = prefs.getStringSet("manual_ips", emptySet())?.toMutableSet() ?: mutableSetOf()

    private val crypto = CryptoManager(passphrase)
    private var multicastLock: WifiManager.MulticastLock? = null
    private var udpSocket: DatagramSocket? = null
    private var tcpServer: ServerSocket? = null
    private val running = AtomicBoolean(false)
    private var jobs = mutableListOf<Job>()

    private val peerMap = ConcurrentHashMap<String, PeerStation>()

    private val _localIp = MutableStateFlow(resolveLocalIp())
    val localIp: StateFlow<String> = _localIp.asStateFlow()

    private val _peers = MutableStateFlow<List<PeerStation>>(emptyList())
    val peers: StateFlow<List<PeerStation>> = _peers.asStateFlow()

    private val _messages = MutableStateFlow<Map<String, List<ChatMessage>>>(loadChatHistory())
    val messages: StateFlow<Map<String, List<ChatMessage>>> = _messages.asStateFlow()

    private val _unreadCounts = MutableStateFlow<Map<String, Int>>(emptyMap())
    val unreadCounts: StateFlow<Map<String, Int>> = _unreadCounts.asStateFlow()

    private val _voiceCall = MutableStateFlow(VoiceCallState())
    val voiceCall: StateFlow<VoiceCallState> = _voiceCall.asStateFlow()

    private val _screenShare = MutableStateFlow(ScreenShareState())
    val screenShare: StateFlow<ScreenShareState> = _screenShare.asStateFlow()

    @Volatile
    var activeChannelId: String? = null

    // Active Voice Call state
    @Volatile private var activeCallSocket: Socket? = null
    @Volatile private var pendingCallDecision: ((Boolean) -> Unit)? = null
    private val callRunning = AtomicBoolean(false)
    private val callMuted = AtomicBoolean(false)

    // Active Screen Share state
    @Volatile private var activeScreenSocket: Socket? = null
    @Volatile private var pendingScreenDecision: ((Boolean) -> Unit)? = null
    private val screenRunning = AtomicBoolean(false)
    private val screenSendLock = Any()

    private fun loadSettings(): AppSettings {
        return AppSettings(
            username = prefs.getString("username", android.os.Build.MODEL ?: "Android User") ?: "Android User",
            desk = prefs.getString("desk", "Mobile Station") ?: "Mobile Station",
            passphrase = prefs.getString("passphrase", "AeroNetworkSecret") ?: "AeroNetworkSecret",
            status = prefs.getString("status", "Available") ?: "Available",
            darkTheme = prefs.getBoolean("dark_theme", true),
            soundAlerts = prefs.getBoolean("sound_alerts", true),
            speakerphoneByDefault = prefs.getBoolean("speakerphone_default", true),
            autoAcceptScreenShare = prefs.getBoolean("auto_accept_screen", false),
            autoReconnect = prefs.getBoolean("auto_reconnect", true)
        )
    }

    fun updateSettings(newSettings: AppSettings) {
        val clean = newSettings.copy(
            username = newSettings.username.ifBlank { "Android User" },
            desk = newSettings.desk.ifBlank { "Mobile Station" },
            passphrase = newSettings.passphrase.ifBlank { "AeroNetworkSecret" }
        )
        _settings.value = clean
        crypto.setPassphrase(clean.passphrase)
        prefs.edit()
            .putString("username", clean.username)
            .putString("desk", clean.desk)
            .putString("passphrase", clean.passphrase)
            .putString("status", clean.status)
            .putBoolean("dark_theme", clean.darkTheme)
            .putBoolean("sound_alerts", clean.soundAlerts)
            .putBoolean("speakerphone_default", clean.speakerphoneByDefault)
            .putBoolean("auto_accept_screen", clean.autoAcceptScreenShare)
            .putBoolean("auto_reconnect", clean.autoReconnect)
            .apply()
        scope.launch { sendPresenceBeacon() }
    }

    fun updateProfile(newUser: String, newDesk: String, newPassphrase: String, newStatus: String) {
        updateSettings(
            _settings.value.copy(
                username = newUser,
                desk = newDesk,
                passphrase = newPassphrase,
                status = newStatus
            )
        )
    }

    fun start() {
        if (!running.compareAndSet(false, true)) return
        _localIp.value = resolveLocalIp()
        openSockets()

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

    private fun openSockets() {
        try {
            val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            if (multicastLock == null) {
                multicastLock = wifi?.createMulticastLock("AeroLanMulticast")?.apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }
        } catch (_: Exception) {}

        try {
            if (udpSocket == null || udpSocket?.isClosed == true) {
                udpSocket = DatagramSocket(null).apply {
                    reuseAddress = true
                    broadcast = true
                    bind(InetSocketAddress(UDP_PORT))
                }
            }
        } catch (_: Exception) {}

        try {
            if (tcpServer == null || tcpServer?.isClosed == true) {
                tcpServer = ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(TCP_PORT))
                }
            }
        } catch (_: Exception) {}
    }

    fun restartNetwork() {
        scope.launch {
            try { udpSocket?.close() } catch (_: Exception) {}
            try { tcpServer?.close() } catch (_: Exception) {}
            udpSocket = null
            tcpServer = null
            _localIp.value = resolveLocalIp()
            openSockets()
            sendPresenceBeacon()
            probeOfflinePeersTcp()
        }
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        endVoiceCall()
        endScreenShare()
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

    fun clearUnread(channelId: String) {
        _unreadCounts.update { it - channelId }
    }

    fun clearChannelHistory(channelId: String) {
        _messages.update { it - channelId }
        saveChatHistory()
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
                        sendTcpFrameWithRetry(ip, encrypted)
                    }
                }
            } else {
                val tcpOk = sendTcpFrameWithRetry(channelId, encrypted)
                if (!tcpOk) {
                    // Robust UDP fallback if TCP 37021 is temporarily unreachable
                    try {
                        udpSocket?.send(DatagramPacket(encrypted, encrypted.size, InetAddress.getByName(channelId), UDP_PORT))
                    } catch (_: Exception) {}
                }
            }
        }
    }

    // ==================== VOICE CALLS ====================

    fun startVoiceCall(peerIp: String, peerName: String) {
        if (callRunning.get()) return
        _voiceCall.value = VoiceCallState(
            active = true,
            incoming = false,
            peerIp = peerIp,
            peerName = peerName,
            statusText = "Calling $peerName...",
            muted = false,
            speakerOn = _settings.value.speakerphoneByDefault
        )
        callMuted.set(false)

        scope.launch {
            try {
                val sock = Socket()
                sock.connect(InetSocketAddress(peerIp, TCP_PORT), 6000)
                sock.soTimeout = 30_000
                val din = DataInputStream(sock.getInputStream())
                val dout = DataOutputStream(sock.getOutputStream())
                writeFrame(dout, crypto.encryptJson(JSONObject().apply {
                    put("type", "VOICE_CALL_OFFER")
                    put("sender", username)
                    put("desk", desk)
                }))
                val resp = crypto.decryptJson(readFrame(din))
                if (resp.optString("status") == "ACCEPTED") {
                    activeCallSocket = sock
                    runVoiceCallSession(sock, peerIp, peerName)
                } else {
                    sock.close()
                    _voiceCall.value = VoiceCallState()
                }
            } catch (_: Exception) {
                _voiceCall.value = VoiceCallState()
            }
        }
    }

    fun acceptIncomingCall() {
        pendingCallDecision?.invoke(true)
        pendingCallDecision = null
    }

    fun declineIncomingCall() {
        pendingCallDecision?.invoke(false)
        pendingCallDecision = null
        _voiceCall.value = VoiceCallState()
    }

    fun toggleMute() {
        val next = !callMuted.get()
        callMuted.set(next)
        _voiceCall.update { it.copy(muted = next) }
    }

    fun toggleSpeaker() {
        val next = !_voiceCall.value.speakerOn
        _voiceCall.update { it.copy(speakerOn = next) }
        try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            am?.isSpeakerphoneOn = next
        } catch (_: Exception) {}
    }

    fun endVoiceCall() {
        callRunning.set(false)
        pendingCallDecision?.invoke(false)
        pendingCallDecision = null
        try { activeCallSocket?.close() } catch (_: Exception) {}
        activeCallSocket = null
        try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            am?.mode = AudioManager.MODE_NORMAL
        } catch (_: Exception) {}
        _voiceCall.value = VoiceCallState()
    }

    @SuppressLint("MissingPermission")
    private fun runVoiceCallSession(sock: Socket, peerIp: String, peerName: String) {
        callRunning.set(true)
        _voiceCall.update {
            it.copy(
                active = true,
                incoming = false,
                peerIp = peerIp,
                peerName = peerName,
                statusText = "Connected",
                speakerOn = _settings.value.speakerphoneByDefault
            )
        }
        try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            am?.mode = AudioManager.MODE_IN_COMMUNICATION
            am?.isSpeakerphoneOn = _settings.value.speakerphoneByDefault
        } catch (_: Exception) {}

        val din = DataInputStream(sock.getInputStream())
        val dout = DataOutputStream(sock.getOutputStream())
        val minRecBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT).coerceAtLeast(1280)
        val minPlayBuf = AudioTrack.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT).coerceAtLeast(1280)

        val recorder = try {
            AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minRecBuf)
        } catch (_: Exception) { null }

        val player = try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(minPlayBuf)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        } catch (_: Exception) { null }

        val sendJob = scope.launch {
            try {
                recorder?.startRecording()
                val buf = ByteArray(1280)
                while (callRunning.get() && !sock.isClosed) {
                    val n = recorder?.read(buf, 0, buf.size) ?: -1
                    if (n > 0 && !callMuted.get()) {
                        val enc = crypto.encryptBytes(buf.copyOfRange(0, n))
                        writeFrame(dout, enc)
                    } else if (callMuted.get()) {
                        delay(40)
                    }
                }
            } catch (_: Exception) {
                callRunning.set(false)
            }
        }

        try {
            sock.soTimeout = 10_000
            player?.play()
            while (callRunning.get() && !sock.isClosed) {
                val frame = readFrame(din)
                val pcm = crypto.decryptBytes(frame)
                player?.write(pcm, 0, pcm.size)
            }
        } catch (_: Exception) {
        } finally {
            callRunning.set(false)
            sendJob.cancel()
            try { recorder?.stop(); recorder?.release() } catch (_: Exception) {}
            try { player?.stop(); player?.release() } catch (_: Exception) {}
            endVoiceCall()
        }
    }

    // ==================== SCREEN SHARING ====================

    fun requestScreenShare(peerIp: String, peerName: String) {
        if (screenRunning.get()) return
        _screenShare.value = ScreenShareState(
            active = true,
            incomingOffer = false,
            peerIp = peerIp,
            peerName = peerName,
            statusText = "Requesting screen from $peerName..."
        )
        scope.launch {
            try {
                val sock = Socket()
                sock.connect(InetSocketAddress(peerIp, TCP_PORT), 6000)
                sock.soTimeout = 50_000
                val din = DataInputStream(sock.getInputStream())
                val dout = DataOutputStream(sock.getOutputStream())
                writeFrame(dout, crypto.encryptJson(JSONObject().apply {
                    put("type", "SCREEN_OFFER")
                    put("mode", "request")
                    put("sender", username)
                    put("desk", desk)
                }))
                val resp = crypto.decryptJson(readFrame(din))
                if (resp.optString("status") == "ACCEPTED") {
                    val allowCtrl = resp.optBoolean("allow_control", false)
                    activeScreenSocket = sock
                    runScreenViewerLoop(sock, peerIp, peerName, allowCtrl)
                } else {
                    sock.close()
                    _screenShare.value = ScreenShareState()
                }
            } catch (_: Exception) {
                _screenShare.value = ScreenShareState()
            }
        }
    }

    fun acceptIncomingScreenShare() {
        pendingScreenDecision?.invoke(true)
        pendingScreenDecision = null
    }

    fun declineIncomingScreenShare() {
        pendingScreenDecision?.invoke(false)
        pendingScreenDecision = null
        _screenShare.value = ScreenShareState()
    }

    fun sendRemoteTouch(event: String, normX: Float, normY: Float, button: String = "left") {
        val sock = activeScreenSocket ?: return
        if (!screenRunning.get() || !_screenShare.value.allowControl) return
        scope.launch {
            try {
                val json = JSONObject().apply {
                    put("type", "INPUT")
                    put("event", event)
                    put("x", normX.coerceIn(0f, 1f).toDouble())
                    put("y", normY.coerceIn(0f, 1f).toDouble())
                    if (event == "mouse_down" || event == "mouse_up") {
                        put("button", button)
                    }
                }
                val enc = crypto.encryptJson(json)
                synchronized(screenSendLock) {
                    writeFrame(DataOutputStream(sock.getOutputStream()), enc)
                }
            } catch (_: Exception) {}
        }
    }

    fun endScreenShare() {
        screenRunning.set(false)
        pendingScreenDecision?.invoke(false)
        pendingScreenDecision = null
        val sock = activeScreenSocket
        activeScreenSocket = null
        if (sock != null && !sock.isClosed) {
            scope.launch {
                try {
                    val enc = crypto.encryptJson(JSONObject().put("type", "SCREEN_STOP"))
                    synchronized(screenSendLock) {
                        writeFrame(DataOutputStream(sock.getOutputStream()), enc)
                    }
                } catch (_: Exception) {}
                try { sock.close() } catch (_: Exception) {}
            }
        }
        _screenShare.value = ScreenShareState()
    }

    private fun runScreenViewerLoop(sock: Socket, peerIp: String, peerName: String, allowCtrl: Boolean) {
        screenRunning.set(true)
        _screenShare.value = ScreenShareState(
            active = true,
            incomingOffer = false,
            peerIp = peerIp,
            peerName = peerName,
            allowControl = allowCtrl,
            statusText = if (allowCtrl) "Remote Control Active" else "View Only"
        )
        try {
            sock.soTimeout = 10_000
            val din = DataInputStream(sock.getInputStream())
            while (screenRunning.get() && !sock.isClosed) {
                val raw = readFrame(din)
                val plain = crypto.decryptBytes(raw)
                if (plain.isNotEmpty() && plain[0] == '{'.code.toByte()) {
                    try {
                        val j = JSONObject(String(plain, Charsets.UTF_8))
                        if (j.optString("type") == "SCREEN_STOP") break
                    } catch (_: Exception) {}
                } else {
                    val bmp = BitmapFactory.decodeByteArray(plain, 0, plain.size)
                    if (bmp != null) {
                        _screenShare.update { it.copy(frame = bmp) }
                    }
                }
            }
        } catch (_: Exception) {
        } finally {
            endScreenShare()
        }
    }

    // ==================== PERSISTENCE & MESSAGING ====================

    private fun appendMessage(channelId: String, msg: ChatMessage) {
        _messages.update { current ->
            val list = (current[channelId].orEmpty() + msg).takeLast(200)
            current + (channelId to list)
        }
        saveChatHistory()
        if (!msg.isMe && activeChannelId != channelId) {
            _unreadCounts.update { current ->
                current + (channelId to ((current[channelId] ?: 0) + 1))
            }
        }
    }

    private fun saveChatHistory() {
        try {
            val root = JSONObject()
            for ((ch, list) in _messages.value) {
                val arr = JSONArray()
                for (m in list.takeLast(100)) {
                    arr.put(JSONObject().apply {
                        put("id", m.id)
                        put("sender", m.sender)
                        put("content", m.content)
                        put("ts", m.timestampMs)
                        put("isMe", m.isMe)
                        put("isBroadcast", m.isBroadcast)
                    })
                }
                root.put(ch, arr)
            }
            prefs.edit().putString(HISTORY_KEY, root.toString()).apply()
        } catch (_: Exception) {}
    }

    private fun loadChatHistory(): Map<String, List<ChatMessage>> {
        val raw = prefs.getString(HISTORY_KEY, null) ?: return emptyMap()
        return try {
            val root = JSONObject(raw)
            val result = mutableMapOf<String, List<ChatMessage>>()
            val keys = root.keys()
            while (keys.hasNext()) {
                val ch = keys.next()
                val arr = root.getJSONArray(ch)
                val list = mutableListOf<ChatMessage>()
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    list.add(
                        ChatMessage(
                            id = o.optString("id"),
                            channelId = ch,
                            sender = o.optString("sender"),
                            content = o.optString("content"),
                            timestampMs = o.optLong("ts"),
                            isMe = o.optBoolean("isMe"),
                            isBroadcast = o.optBoolean("isBroadcast")
                        )
                    )
                }
                result[ch] = list
            }
            result
        } catch (_: Exception) {
            emptyMap()
        }
    }

    // ==================== NETWORK LOOPS ====================

    private suspend fun beaconLoop() {
        var tick = 0
        while (running.get() && scope.isActive) {
            val newIp = resolveLocalIp()
            if (newIp != _localIp.value) {
                _localIp.value = newIp
                if (_settings.value.autoReconnect) {
                    openSockets()
                }
            }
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
        while (running.get() && scope.isActive) {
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
        while (running.get() && scope.isActive) {
            try {
                val pkt = DatagramPacket(buf, buf.size)
                val sock = udpSocket
                if (sock == null) {
                    delay(1000)
                    continue
                }
                sock.receive(pkt)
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
                                version = json.optString("version", APP_VERSION)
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
                } catch (_: Exception) { false }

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
                if (!running.get()) break
                delay(500)
            }
        }
    }

    private suspend fun tcpListenLoop() {
        while (running.get() && scope.isActive) {
            try {
                val srv = tcpServer
                if (srv == null) {
                    delay(1000)
                    continue
                }
                val client = srv.accept()
                scope.launch { handleTcpClient(client) }
            } catch (_: Exception) {
                if (!running.get()) break
                delay(500)
            }
        }
    }

    private fun handleTcpClient(sock: Socket) {
        var keepOpen = false
        try {
            sock.soTimeout = 15_000
            val senderIp = sock.inetAddress.hostAddress ?: return
            val din = DataInputStream(sock.getInputStream())
            val dout = DataOutputStream(sock.getOutputStream())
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
                    writeFrame(dout, crypto.encryptJson(JSONObject().apply {
                        put("type", "HEARTBEAT_ACK")
                        put("user", username)
                        put("desk", desk)
                        put("status", status)
                        put("version", APP_VERSION)
                    }))
                }
                "CHAT", "BROADCAST" -> {
                    val isBcast = (mType == "BROADCAST") || msg.optBoolean("is_broadcast", false)
                    val ch = if (isBcast) "all" else senderIp
                    val sName = msg.optString("sender", "Colleague")
                    val content = msg.optString("content", "")
                    if (!(isBcast && sName == username)) {
                        appendMessage(ch, ChatMessage(channelId = ch, sender = sName, content = content, isMe = false, isBroadcast = isBcast))
                    }
                    writeFrame(dout, crypto.encryptJson(JSONObject().put("status", "ACK")))
                }
                "GIF_MSG" -> {
                    val isBcast = msg.optBoolean("is_broadcast", false)
                    val ch = if (isBcast) "all" else senderIp
                    val sName = msg.optString("sender", "Colleague")
                    val gifName = msg.optString("gif_name", "GIF")
                    appendMessage(ch, ChatMessage(channelId = ch, sender = sName, content = "🎞️ [GIF: $gifName]", isMe = false, isBroadcast = isBcast))
                    writeFrame(dout, crypto.encryptJson(JSONObject().put("status", "ACK")))
                }
                "VOICE_CALL_OFFER" -> {
                    val sName = msg.optString("sender", peerMap[senderIp]?.user ?: senderIp)
                    if (callRunning.get()) {
                        writeFrame(dout, crypto.encryptJson(JSONObject().put("status", "BUSY")))
                    } else {
                        val latch = java.util.concurrent.CountDownLatch(1)
                        var accepted = false
                        pendingCallDecision = { ok ->
                            accepted = ok
                            latch.countDown()
                        }
                        _voiceCall.value = VoiceCallState(
                            active = true,
                            incoming = true,
                            peerIp = senderIp,
                            peerName = sName,
                            statusText = "Incoming Voice Call from $sName"
                        )
                        latch.await(35, java.util.concurrent.TimeUnit.SECONDS)
                        pendingCallDecision = null
                        if (accepted) {
                            writeFrame(dout, crypto.encryptJson(JSONObject().put("status", "ACCEPTED")))
                            keepOpen = true
                            activeCallSocket = sock
                            runVoiceCallSession(sock, senderIp, sName)
                        } else {
                            writeFrame(dout, crypto.encryptJson(JSONObject().put("status", "DECLINED")))
                            _voiceCall.value = VoiceCallState()
                        }
                    }
                }
                "SCREEN_OFFER" -> {
                    val sName = msg.optString("sender", peerMap[senderIp]?.user ?: senderIp)
                    val mode = msg.optString("mode", "share")
                    if (mode == "share" && !screenRunning.get()) {
                        var accepted = _settings.value.autoAcceptScreenShare
                        if (!accepted) {
                            val latch = java.util.concurrent.CountDownLatch(1)
                            pendingScreenDecision = { ok ->
                                accepted = ok
                                latch.countDown()
                            }
                            _screenShare.value = ScreenShareState(
                                active = true,
                                incomingOffer = true,
                                peerIp = senderIp,
                                peerName = sName,
                                statusText = "$sName wants to share their screen"
                            )
                            latch.await(45, java.util.concurrent.TimeUnit.SECONDS)
                            pendingScreenDecision = null
                        }
                        if (accepted) {
                            writeFrame(dout, crypto.encryptJson(JSONObject().put("status", "ACCEPTED").put("allow_control", false)))
                            keepOpen = true
                            activeScreenSocket = sock
                            runScreenViewerLoop(sock, senderIp, sName, false)
                        } else {
                            writeFrame(dout, crypto.encryptJson(JSONObject().put("status", "DECLINED")))
                            _screenShare.value = ScreenShareState()
                        }
                    } else {
                        writeFrame(dout, crypto.encryptJson(JSONObject().put("status", "DECLINED").put("reason", "Mobile screen hosting not supported")))
                    }
                }
                else -> {
                    writeFrame(dout, crypto.encryptJson(JSONObject().put("status", "ACK")))
                }
            }
        } catch (_: Exception) {
        } finally {
            if (!keepOpen) {
                try { sock.close() } catch (_: Exception) {}
            }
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

    private fun sendTcpFrameWithRetry(targetIp: String, encryptedPayload: ByteArray): Boolean {
        for (attempt in 1..2) {
            try {
                Socket().use { s ->
                    s.connect(InetSocketAddress(targetIp, TCP_PORT), 3500)
                    s.soTimeout = 5000
                    writeFrame(DataOutputStream(s.getOutputStream()), encryptedPayload)
                    try { readFrame(DataInputStream(s.getInputStream())) } catch (_: Exception) {}
                }
                return true
            } catch (_: Exception) {
                if (attempt == 1) Thread.sleep(250)
            }
        }
        return false
    }

    private fun writeFrame(dout: DataOutputStream, data: ByteArray) {
        dout.writeInt(data.size)
        dout.write(data)
        dout.flush()
    }

    private fun readFrame(din: DataInputStream): ByteArray {
        val len = din.readInt()
        if (len <= 0 || len > MAX_FRAME_SIZE) throw IllegalStateException("Invalid frame size: $len")
        val buf = ByteArray(len)
        din.readFully(buf)
        return buf
    }

    private fun resolveLocalIp(): String {
        return try {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback }
                .flatMap { it.inetAddresses.toList() }
                .firstOrNull { it is Inet4Address && !it.isLoopbackAddress }
                ?.hostAddress ?: "0.0.0.0"
        } catch (_: Exception) {
            "0.0.0.0"
        }
    }

    private fun getBroadcastTargets(): List<String> {
        val targets = mutableSetOf("255.255.255.255")
        val ip = _localIp.value
        val parts = ip.split(".")
        if (parts.size == 4) {
            targets.add("${parts[0]}.${parts[1]}.${parts[2]}.255")
        }
        return targets.toList()
    }
}
