package com.aero.lanmessenger

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import java.io.BufferedOutputStream
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.ImageReader
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.provider.OpenableColumns
import android.util.Base64
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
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
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

class LanEngine(private val context: Context) {

    companion object {
        const val UDP_PORT = 37020
        const val TCP_PORT = 37021
        const val APP_VERSION = "1.7.5"
        private const val VENDOR_PUB_HEX = "da967dadc2144c38d840d11653ca9f88973511a8e07abff1a4ebadc07d636e8f"
        private const val HW_HASH_SALT = "AeroHW2026!Salt:"
        private const val PREFS_NAME = "aero_lan_prefs"
        private const val HISTORY_KEY = "chat_history_json"
        private const val GROUPS_KEY = "groups_json"
        private const val MAX_FRAME_SIZE = 32 * 1024 * 1024
        private const val SAMPLE_RATE = 16000
    }

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _settings = MutableStateFlow(loadSettings())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private val _incomingFileOffer = MutableStateFlow(IncomingFileOfferState())
    val incomingFileOffer: StateFlow<IncomingFileOfferState> = _incomingFileOffer.asStateFlow()
    private var pendingFileDecision: ((Boolean, Uri?) -> Unit)? = null

    private val _fileTransfer = MutableStateFlow(FileTransferState())
    val fileTransfer: StateFlow<FileTransferState> = _fileTransfer.asStateFlow()
    private val fileTransferCancelled = AtomicBoolean(false)

    fun cancelFileTransfer() {
        fileTransferCancelled.set(true)
    }

    fun dismissFileTransfer() {
        _fileTransfer.value = FileTransferState()
    }

    fun retryLastFileTransfer() {
        val st = _fileTransfer.value
        val uriStr = st.retryUriString
        val ch = st.channelId
        _fileTransfer.value = FileTransferState()
        if (!uriStr.isNullOrBlank() && ch.isNotBlank()) {
            sendFile(ch, Uri.parse(uriStr))
        }
    }

    fun acceptIncomingFileOffer(treeUri: Uri? = null) {
        _incomingFileOffer.value = IncomingFileOfferState()
        pendingFileDecision?.invoke(true, treeUri)
        pendingFileDecision = null
    }

    fun declineIncomingFileOffer() {
        _incomingFileOffer.value = IncomingFileOfferState()
        pendingFileDecision?.invoke(false, null)
        pendingFileDecision = null
    }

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
    private val groupMap = ConcurrentHashMap<String, GroupChannel>()
    private val blockedPeers = ConcurrentHashMap<String, Long>().apply {
        val raw = prefs.getString("blocked_peers_json", "{}") ?: "{}"
        try {
            val obj = JSONObject(raw)
            val now = System.currentTimeMillis()
            obj.keys().forEach { ip ->
                val until = obj.optLong(ip, 0L)
                if (until > now) put(ip, until)
            }
        } catch (_: Exception) {}
    }
    private val _blockedVersion = MutableStateFlow(0)
    val blockedVersion: StateFlow<Int> = _blockedVersion.asStateFlow()

    private val _localIp = MutableStateFlow(resolveLocalIp())
    val localIp: StateFlow<String> = _localIp.asStateFlow()

    private val _peers = MutableStateFlow<List<PeerStation>>(emptyList())
    val peers: StateFlow<List<PeerStation>> = _peers.asStateFlow()

    private val _groups = MutableStateFlow<List<GroupChannel>>(emptyList())
    val groups: StateFlow<List<GroupChannel>> = _groups.asStateFlow()

    private val _incomingGroupInvite = MutableStateFlow(GroupInviteState())
    val incomingGroupInvite: StateFlow<GroupInviteState> = _incomingGroupInvite.asStateFlow()

    private val _messages = MutableStateFlow<Map<String, List<ChatMessage>>>(loadChatHistory())
    val messages: StateFlow<Map<String, List<ChatMessage>>> = _messages.asStateFlow()

    private val _unreadCounts = MutableStateFlow<Map<String, Int>>(emptyMap())
    val unreadCounts: StateFlow<Map<String, Int>> = _unreadCounts.asStateFlow()

    private val _voiceCall = MutableStateFlow(VoiceCallState())
    val voiceCall: StateFlow<VoiceCallState> = _voiceCall.asStateFlow()

    private val _screenShare = MutableStateFlow(ScreenShareState())
    val screenShare: StateFlow<ScreenShareState> = _screenShare.asStateFlow()

    private val _updateState = MutableStateFlow(UpdateState())
    val updateState: StateFlow<UpdateState> = _updateState.asStateFlow()

    @Volatile
    var activeChannelId: String? = null

    @Volatile
    var onNotifyMessage: ((channelId: String, title: String, body: String) -> Unit)? = null

    // Active Voice Call state
    @Volatile private var activeCallSocket: Socket? = null
    var onCallStateChanged: ((Boolean, String, Boolean) -> Unit)? = null
    @Volatile private var pendingCallDecision: ((Boolean) -> Unit)? = null
    private val callRunning = AtomicBoolean(false)
    private val callMuted = AtomicBoolean(false)
    private val useFrontCam = AtomicBoolean(true)
    private val videoPaused = AtomicBoolean(false)
    @Volatile private var videoQualityMode: String = "HD"
    private val cameraRestartSignal = AtomicBoolean(false)

    // Active Screen Share state
    @Volatile private var activeScreenSocket: Socket? = null
    @Volatile private var pendingScreenDecision: ((Boolean) -> Unit)? = null
    private val screenRunning = AtomicBoolean(false)
    private val screenSendLock = Any()
    var onMediaProjectionForeground: ((Boolean, String) -> Unit)? = null
    var onRequestMediaProjection: (((Int, Intent?) -> Unit) -> Unit)? = null
    @Volatile private var mediaProjection: MediaProjection? = null
    @Volatile private var virtualDisplay: VirtualDisplay? = null
    @Volatile private var screenImageReader: ImageReader? = null
    @Volatile private var screenHandlerThread: HandlerThread? = null

    // Voice Note recording
    private val voiceNoteRecording = AtomicBoolean(false)
    private var voiceNoteBuffer: ByteArrayOutputStream? = null

    init {
        loadGroups()
    }

    private fun loadSettings(): AppSettings {
        return AppSettings(
            username = prefs.getString("username", Build.MODEL ?: "Android User") ?: "Android User",
            desk = prefs.getString("desk", "Mobile Station") ?: "Mobile Station",
            passphrase = prefs.getString("passphrase", "AeroNetworkSecret") ?: "AeroNetworkSecret",
            status = prefs.getString("status", "Available") ?: "Available",
            darkTheme = prefs.getBoolean("dark_theme", true),
            soundAlerts = prefs.getBoolean("sound_alerts", true),
            speakerphoneByDefault = prefs.getBoolean("speakerphone_default", true),
            autoAcceptScreenShare = prefs.getBoolean("auto_accept_screen", false),
            autoAcceptFiles = prefs.getBoolean("auto_accept_files", false),
            autoReconnect = prefs.getBoolean("auto_reconnect", true),
            showBackgroundNotification = prefs.getBoolean("show_bg_notif", false),
            dndEnabled = prefs.getBoolean("dnd_enabled", false),
            extraSubnets = prefs.getString("extra_subnets", "") ?: "",
            licenseKey = prefs.getString("license_key", "") ?: "",
            licenseTier = prefs.getString("license_tier", "Free / Trial") ?: "Free / Trial",
            isDelegatedLicense = prefs.getBoolean("is_delegated_license", false),
            updateUrl = prefs.getString("update_url", "http://172.16.12.6:37022/android_version.json")
                ?: "http://172.16.12.6:37022/android_version.json",
            avatarColorHex = prefs.getLong("avatar_color", 0xFF16A34AL)
        )
    }

    fun updateSettings(newSettings: AppSettings) {
        val clean = newSettings.copy(
            username = newSettings.username.ifBlank { "Android User" },
            desk = newSettings.desk.ifBlank { "Mobile Station" },
            passphrase = newSettings.passphrase.ifBlank { "AeroNetworkSecret" },
            updateUrl = newSettings.updateUrl.ifBlank { "http://172.16.12.6:37022/android_version.json" }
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
            .putBoolean("auto_accept_files", clean.autoAcceptFiles)
            .putBoolean("auto_reconnect", clean.autoReconnect)
            .putBoolean("show_bg_notif", clean.showBackgroundNotification)
            .putBoolean("dnd_enabled", clean.dndEnabled)
            .putString("extra_subnets", clean.extraSubnets.trim())
            .putString("license_key", clean.licenseKey)
            .putString("license_tier", clean.licenseTier)
            .putBoolean("is_delegated_license", clean.isDelegatedLicense)
            .putString("update_url", clean.updateUrl)
            .putLong("avatar_color", clean.avatarColorHex)
            .apply()
        scope.launch { sendPresenceBeacon() }
    }

    // ==================== LICENSING ====================

    private fun hashHardwareId(hwId: String): String {
        val norm = hwId.trim().replace("-", ":").uppercase(Locale.US)
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest((HW_HASH_SALT + norm).toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    @SuppressLint("HardwareIds")
    private fun getDeviceHardwareIds(): Set<String> {
        val ids = mutableSetOf<String>()
        try {
            val androidId = android.provider.Settings.Secure.getString(
                context.contentResolver,
                android.provider.Settings.Secure.ANDROID_ID
            )
            if (!androidId.isNullOrBlank()) {
                ids.add(androidId.trim().uppercase(Locale.US))
            }
        } catch (_: Exception) {}
        try {
            val ifaces = NetworkInterface.getNetworkInterfaces()
            while (ifaces != null && ifaces.hasMoreElements()) {
                val nif = ifaces.nextElement()
                val mac = nif.hardwareAddress ?: continue
                if (mac.size == 6) {
                    val macStr = mac.joinToString(":") { "%02X".format(it) }
                    if (macStr != "02:00:00:00:00:00" && !macStr.startsWith("00:00:00")) {
                        ids.add(macStr)
                    }
                }
            }
        } catch (_: Exception) {}
        return ids
    }

    fun isLicensed(): Boolean {
        val s = _settings.value
        if (s.isDelegatedLicense) {
            val lastSeen = prefs.getLong("delegated_last_seen_ms", 0L)
            if (lastSeen > 0L && System.currentTimeMillis() - lastSeen > 30L * 86_400_000L) {
                return false
            }
        }
        return verifyEd25519License(
            s.licenseKey,
            enforceHardware = !s.isDelegatedLicense
        ).first
    }

    private fun verifyEd25519License(rawKey: String, enforceHardware: Boolean = true): Triple<Boolean, String, String> {
        val keyStr = rawKey.trim()
        if (!keyStr.startsWith("AERO-LIC-")) {
            return Triple(false, "Free / Trial", "Invalid license key format (must start with AERO-LIC-).")
        }
        val body = keyStr.removePrefix("AERO-LIC-")
        val dotIdx = body.indexOf('.')
        if (dotIdx <= 0 || dotIdx >= body.length - 1) {
            return Triple(false, "Free / Trial", "Malformed license key structure.")
        }
        val pB64 = body.substring(0, dotIdx)
        val sB64 = body.substring(dotIdx + 1)
        return try {
            val rawPayload = Base64.decode(pB64, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
            val sigBytes = Base64.decode(sB64, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
            val pubBytes = ByteArray(VENDOR_PUB_HEX.length / 2) { i ->
                VENDOR_PUB_HEX.substring(i * 2, i * 2 + 2).toInt(16).toByte()
            }
            val spec = net.i2p.crypto.eddsa.spec.EdDSANamedCurveTable.getByName("Ed25519")
            val pubKey = net.i2p.crypto.eddsa.EdDSAPublicKey(
                net.i2p.crypto.eddsa.spec.EdDSAPublicKeySpec(pubBytes, spec)
            )
            val verifier = net.i2p.crypto.eddsa.EdDSAEngine(java.security.MessageDigest.getInstance("SHA-512"))
            verifier.initVerify(pubKey)
            verifier.update(rawPayload)
            if (!verifier.verify(sigBytes)) {
                return Triple(false, "Free / Trial", "Invalid cryptographic signature.")
            }
            val json = JSONObject(String(rawPayload, Charsets.UTF_8))

            if (enforceHardware) {
                val boundHwHash = json.optString("hw_hash", "").trim().lowercase(Locale.US)
                val boundMac = json.optString("mac", "").trim().replace("-", ":").uppercase(Locale.US)
                if (boundHwHash.isNotEmpty() || boundMac.isNotEmpty()) {
                    val devIds = getDeviceHardwareIds()
                    val devHashes = devIds.map { hashHardwareId(it) }.toSet()
                    val hwOk = if (boundHwHash.isNotEmpty()) (boundHwHash in devHashes) else (boundMac in devIds)
                    if (!hwOk) {
                        return Triple(false, "Free / Trial", "Hardware Node Mismatch: This license is bound to another device.")
                    }
                }
            }

            val isLifetime = json.optBoolean("lifetime", false)
            val expiresRaw = json.optString("expires_at", "").ifBlank { json.optString("expires", "") }.trim()
            if (!isLifetime && expiresRaw.isNotEmpty() && !expiresRaw.equals("lifetime", ignoreCase = true) && !expiresRaw.equals("never", ignoreCase = true)) {
                val nowMs = System.currentTimeMillis()
                val maxSeenMs = prefs.getLong("license_clock_hwm_ms", 0L)
                if (maxSeenMs > 0L && nowMs + 3_600_000L < maxSeenMs) {
                    return Triple(false, "Free / Trial", "System clock rollback detected. Restore accurate date/time to validate your license.")
                }
                if (nowMs > maxSeenMs) {
                    prefs.edit().putLong("license_clock_hwm_ms", nowMs).apply()
                }
                val datePart = expiresRaw.substringBefore("T")
                val expDate = SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(datePart)
                if (expDate != null && Date().after(Date(expDate.time + 86_400_000L))) {
                    return Triple(false, "Free / Trial", "License expired on $datePart.")
                }
            }
            val rawTier = json.optString("tier", "personal").lowercase(Locale.US)
            val tierLabel = when (rawTier) {
                "corporate" -> "Corporate"
                "professional" -> "Professional"
                "business" -> "Business"
                else -> "Starter / Team"
            }
            Triple(true, tierLabel, "Activated: $tierLabel")
        } catch (e: Exception) {
            Triple(false, "Free / Trial", "License verification failed: ${e.message ?: "invalid key"}")
        }
    }

    fun validateAndActivateLicense(rawKey: String): Pair<Boolean, String> {
        val cleanKey = rawKey.trim()
        val (ok, tier, msg) = verifyEd25519License(cleanKey)
        if (!ok) return false to msg
        updateSettings(_settings.value.copy(licenseKey = cleanKey, licenseTier = tier, isDelegatedLicense = false))
        return true to msg
    }

    fun deactivateLicense() {
        updateSettings(_settings.value.copy(licenseKey = "", licenseTier = "Free / Trial", isDelegatedLicense = false))
    }

    private fun onFloatingLicenseReceived(token: String, masterIp: String, masterUser: String) {
        val cleanTok = token.trim()
        if (cleanTok.isEmpty()) return
        val currentKey = _settings.value.licenseKey.trim()
        if (currentKey.isNotEmpty() && !_settings.value.isDelegatedLicense) {
            if (verifyEd25519License(currentKey, enforceHardware = true).first) return
        }
        val (ok, tier, _) = verifyEd25519License(cleanTok, enforceHardware = false)
        if (!ok) return
        prefs.edit().putLong("delegated_last_seen_ms", System.currentTimeMillis()).apply()
        if (currentKey == cleanTok && _settings.value.isDelegatedLicense) return
        updateSettings(_settings.value.copy(
            licenseKey = cleanTok,
            licenseTier = "$tier (Delegated)",
            isDelegatedLicense = true
        ))
    }

    // ==================== AUTO-UPDATES ====================

    fun checkForUpdates() {
        val urlStr = _settings.value.updateUrl.trim()
        if (urlStr.isEmpty()) {
            _updateState.value = UpdateState(statusText = "Update URL is empty.")
            return
        }
        _updateState.value = UpdateState(checking = true, statusText = "Checking for updates...")
        scope.launch {
            try {
                val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 5000
                    readTimeout = 5000
                }
                val body = conn.inputStream.bufferedReader().readText()
                conn.disconnect()
                val json = JSONObject(body)
                val remoteVer = json.optString("version", APP_VERSION)
                val notes = json.optString("release_notes", "New update available.")
                val dlUrl = json.optString("download_url", "")
                if (isNewerVersion(remoteVer, APP_VERSION) && dlUrl.isNotBlank()) {
                    _updateState.value = UpdateState(
                        checking = false,
                        availableVersion = remoteVer,
                        releaseNotes = notes,
                        downloadUrl = dlUrl,
                        statusText = "Update v$remoteVer available!"
                    )
                } else {
                    _updateState.value = UpdateState(
                        checking = false,
                        statusText = "You are up to date (v$APP_VERSION)."
                    )
                }
            } catch (e: Exception) {
                _updateState.value = UpdateState(
                    checking = false,
                    statusText = "Update check failed: ${e.message ?: "Network error"}"
                )
            }
        }
    }

    fun downloadAndInstallUpdate() {
        val dlUrl = _updateState.value.downloadUrl
        if (dlUrl.isBlank()) return
        _updateState.update { it.copy(downloading = true, progress = 0, statusText = "Downloading APK...") }
        scope.launch {
            try {
                val conn = (URL(dlUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 8000
                    readTimeout = 20000
                }
                val total = conn.contentLength.coerceAtLeast(1)
                val apkFile = File(context.cacheDir, "aero_update.apk")
                conn.inputStream.use { input ->
                    FileOutputStream(apkFile).use { output ->
                        val buf = ByteArray(8192)
                        var downloaded = 0L
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            output.write(buf, 0, n)
                            downloaded += n
                            val pct = ((downloaded * 100) / total).toInt().coerceIn(0, 100)
                            _updateState.update { it.copy(progress = pct) }
                        }
                    }
                }
                conn.disconnect()
                _updateState.update { it.copy(downloading = false, progress = 100, statusText = "Launching installer...") }
                val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(intent)
            } catch (e: Exception) {
                _updateState.update {
                    it.copy(downloading = false, statusText = "Download failed: ${e.message ?: "Error"}")
                }
            }
        }
    }

    private fun isNewerVersion(remote: String, local: String): Boolean {
        val r = remote.split(".").mapNotNull { it.toIntOrNull() }
        val l = local.split(".").mapNotNull { it.toIntOrNull() }
        val maxLen = maxOf(r.size, l.size)
        for (i in 0 until maxLen) {
            val rv = r.getOrElse(i) { 0 }
            val lv = l.getOrElse(i) { 0 }
            if (rv > lv) return true
            if (rv < lv) return false
        }
        return false
    }

    // ==================== QR QUICK-SETUP ====================

    fun applyQrConfig(raw: String): String {
        return try {
            val json = JSONObject(raw.trim())
            val pass = json.optString("passphrase", passphrase)
            val ip = json.optString("ip", "")
            val upd = json.optString("update_url", _settings.value.updateUrl)
            updateSettings(_settings.value.copy(passphrase = pass, updateUrl = upd))
            if (ip.isNotBlank()) {
                addManualStationIps(ip) {}
            }
            "Applied QR setup (Passphrase updated${if (ip.isNotBlank()) ", added $ip" else ""})."
        } catch (_: Exception) {
            "Invalid QR code format."
        }
    }

    // ==================== LIFECYCLE & NETWORK ====================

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

    fun exportTranscript(channelId: String): File? {
        return try {
            val list = _messages.value[channelId].orEmpty()
            val out = File(context.cacheDir, "aero_chat_${channelId.replace(".", "_")}.txt")
            val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
            val sb = StringBuilder()
            sb.append("Aero LAN Messenger Transcript ($channelId)\n")
            sb.append("========================================\n\n")
            for (m in list) {
                sb.append("[${fmt.format(Date(m.timestampMs))}] ${if (m.isMe) "Me" else m.sender}: ${m.content}\n")
            }
            out.writeText(sb.toString())
            out
        } catch (_: Exception) {
            null
        }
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

    // ==================== GROUPS & MESSAGING ====================

    fun acceptGroupInvite() {
        val inv = _incomingGroupInvite.value
        _incomingGroupInvite.value = GroupInviteState()
        if (!inv.active || inv.groupId.isBlank()) return
        groupMap[inv.groupId] = GroupChannel(inv.groupId, inv.groupName, inv.members)
        saveGroups()
        emitGroups()
        appendMessage(
            inv.groupId,
            ChatMessage(
                channelId = inv.groupId,
                sender = "System",
                content = "You joined group ${inv.groupName} (invited by ${inv.creator}).",
                isMe = false,
                msgType = "text"
            )
        )
    }

    fun declineGroupInvite() {
        val inv = _incomingGroupInvite.value
        _incomingGroupInvite.value = GroupInviteState()
        if (!inv.active || inv.groupId.isBlank()) return
        sendGroupLeave(inv.groupId, inv.members)
    }

    fun exitGroup(groupId: String) {
        val grp = groupMap.remove(groupId) ?: return
        saveGroups()
        emitGroups()
        sendGroupLeave(groupId, grp.members)
    }

    private fun sendGroupLeave(groupId: String, memberIps: List<String>) {
        scope.launch {
            val enc = crypto.encryptJson(JSONObject().apply {
                put("type", "GROUP_LEAVE")
                put("group_id", groupId)
                put("sender", username)
                put("timestamp", System.currentTimeMillis() / 1000.0)
            })
            for (ip in memberIps) {
                if (ip != _localIp.value) sendTcpFrameWithRetry(ip, enc)
            }
        }
    }

    fun deleteMessageForMe(channelId: String, msgId: String) {
        _messages.update { current ->
            val list = current[channelId] ?: return@update current
            val filtered = list.filterNot { it.id == msgId }
            current.toMutableMap().apply { put(channelId, filtered) }
        }
        saveChatHistory()
    }

    fun deleteMessageForEveryone(channelId: String, msgId: String): Boolean {
        val target = _messages.value[channelId]?.firstOrNull { it.id == msgId } ?: return false
        if (!target.isMe || target.isRead) return false
        deleteMessageForMe(channelId, msgId)
        scope.launch {
            val enc = crypto.encryptJson(JSONObject().apply {
                put("type", "DELETE_MSG")
                put("channel_id", channelId)
                put("msg_id", msgId)
                put("sender", username)
                put("timestamp", System.currentTimeMillis() / 1000.0)
            })
            val targets = when {
                channelId == "all" -> peerMap.keys.toList()
                channelId.startsWith("group_") -> groupMap[channelId]?.members ?: emptyList()
                else -> listOf(channelId)
            }
            for (ip in targets) {
                if (ip != _localIp.value) sendTcpFrameWithRetry(ip, enc)
            }
        }
        return true
    }

    fun isGroupCreator(groupId: String): Boolean {
        val g = groupMap[groupId] ?: return false
        return if (g.creatorIp.isNotBlank()) g.creatorIp == _localIp.value
        else g.creatorName.isNotBlank() && g.creatorName == username
    }

    fun sendEditMessage(channelId: String, msgId: String, newContent: String): Boolean {
        val clean = newContent.trim()
        if (clean.isEmpty()) return false
        val target = _messages.value[channelId]?.firstOrNull { it.id == msgId } ?: return false
        if (!target.isMe || target.msgType != "text") return false
        if (System.currentTimeMillis() - target.timestampMs > 120_000L) return false
        applyEditMessage(channelId, msgId, clean)
        scope.launch {
            val enc = crypto.encryptJson(JSONObject().apply {
                put("type", "EDIT_MSG")
                put("channel_id", channelId)
                put("msg_id", msgId)
                put("content", clean)
                put("sender", username)
                put("timestamp", System.currentTimeMillis() / 1000.0)
            })
            val targets = when {
                channelId == "all" -> peerMap.keys.toList()
                channelId.startsWith("group_") -> groupMap[channelId]?.members ?: emptyList()
                else -> listOf(channelId)
            }
            for (ip in targets) {
                if (ip != _localIp.value) sendTcpFrameWithRetry(ip, enc)
            }
        }
        return true
    }

    private fun applyEditMessage(channelId: String, msgId: String, newContent: String) {
        _messages.update { current ->
            val list = current[channelId] ?: return@update current
            var changed = false
            val updated = list.map { m ->
                if (m.id == msgId) {
                    changed = true
                    m.copy(content = newContent, isEdited = true)
                } else m
            }
            if (!changed) current else current.toMutableMap().apply { put(channelId, updated) }
        }
        saveChatHistory()
    }

    fun sendPinMessage(groupId: String, msgId: String, text: String): Boolean {
        val grp = groupMap[groupId] ?: return false
        if (!isGroupCreator(groupId)) return false
        val pinSender = if (msgId.isNotBlank() && text.isNotBlank()) username else ""
        applyPinMessage(groupId, msgId, text, pinSender)
        scope.launch {
            val enc = crypto.encryptJson(JSONObject().apply {
                put("type", "PIN_MSG")
                put("group_id", groupId)
                put("msg_id", msgId)
                put("text", text)
                put("sender", pinSender)
                put("timestamp", System.currentTimeMillis() / 1000.0)
            })
            for (ip in grp.members) {
                if (ip != _localIp.value) sendTcpFrameWithRetry(ip, enc)
            }
        }
        return true
    }

    private fun applyPinMessage(groupId: String, msgId: String, text: String, sender: String) {
        val grp = groupMap[groupId] ?: return
        groupMap[groupId] = if (msgId.isNotBlank() && text.isNotBlank()) {
            grp.copy(pinnedMsgId = msgId, pinnedText = text.take(180), pinnedSender = sender.ifBlank { "Admin" })
        } else {
            grp.copy(pinnedMsgId = null, pinnedText = null, pinnedSender = null)
        }
        saveGroups()
        emitGroups()
    }

    fun sendBroadcastAck(alertKey: String) {
        if (alertKey.isBlank()) return
        _messages.update { current ->
            val list = current["all"] ?: return@update current
            val updated = list.map { m ->
                if (m.isPriority && (m.id == alertKey || m.content.take(40) == alertKey.take(40))) {
                    m.copy(selfConfirmed = true)
                } else m
            }
            current.toMutableMap().apply { put("all", updated) }
        }
        saveChatHistory()
        scope.launch {
            val enc = crypto.encryptJson(JSONObject().apply {
                put("type", "BROADCAST_ACK")
                put("alert_key", alertKey)
                put("sender", username)
                put("desk", desk)
                put("timestamp", System.currentTimeMillis() / 1000.0)
            })
            for (ip in peerMap.keys.toList()) {
                if (ip != _localIp.value) sendTcpFrameWithRetry(ip, enc)
            }
        }
    }

    private fun applyBroadcastAck(alertKey: String, ackUser: String, ackDesk: String) {
        val label = if (ackDesk.isNotBlank()) "$ackUser ($ackDesk)" else ackUser
        _messages.update { current ->
            val list = current["all"] ?: return@update current
            var changed = false
            val updated = list.map { m ->
                if (m.isPriority && (m.id == alertKey || m.content.take(40) == alertKey.take(40))) {
                    if (!m.confirmedBy.contains(label)) {
                        changed = true
                        m.copy(confirmedBy = m.confirmedBy + label)
                    } else m
                } else m
            }
            if (!changed) current else current.toMutableMap().apply { put("all", updated) }
        }
        saveChatHistory()
    }

    fun testLanHealth(): String {
        val count = peerMap.size
        val ip = _localIp.value
        val extra = _settings.value.extraSubnets.trim()
        return if (count > 0) {
            "Healthy — connected to $count peer(s) from $ip."
        } else {
            "No peers detected yet from $ip. Check: (1) Same Wi-Fi/subnet, (2) Guest/AP isolation is OFF, (3) Windows Firewall allows UDP 37020 / TCP 37021, (4) Matching passphrase" +
                if (extra.isNotBlank()) " (Extra subnets: $extra)." else "."
        }
    }

    fun createGroup(name: String, memberIps: List<String>) {
        val cleanName = name.trim().ifEmpty { "Team Group" }
        val gid = "group_${UUID.randomUUID().toString().take(8)}"
        val allMembers = (memberIps + _localIp.value).distinct()
        val grp = GroupChannel(
            id = gid,
            name = cleanName,
            members = allMembers,
            creatorIp = _localIp.value,
            creatorName = username
        )
        groupMap[gid] = grp
        saveGroups()
        emitGroups()

        scope.launch {
            val enc = crypto.encryptJson(JSONObject().apply {
                put("type", "GROUP_CREATE")
                put("group_id", gid)
                put("group_name", cleanName)
                put("members", JSONArray(allMembers))
                put("sender", username)
            })
            for (ip in memberIps) {
                if (ip != _localIp.value) sendTcpFrameWithRetry(ip, enc)
            }
        }
    }

    fun sendReaction(channelId: String, msgId: String, emoji: String) {
        if (msgId.isBlank() || emoji.isBlank()) return
        applyReaction(channelId, msgId, emoji, username)
        scope.launch {
            val enc = crypto.encryptJson(JSONObject().apply {
                put("type", "REACT_MSG")
                put("channel_id", channelId)
                put("msg_id", msgId)
                put("emoji", emoji)
                put("sender", username)
                put("timestamp", System.currentTimeMillis() / 1000.0)
            })
            val targets = when {
                channelId == "all" -> peerMap.keys.toList()
                channelId.startsWith("group_") -> groupMap[channelId]?.members ?: emptyList()
                else -> listOf(channelId)
            }
            for (ip in targets) {
                if (ip != _localIp.value) sendTcpFrameWithRetry(ip, enc)
            }
        }
    }

    private fun applyReaction(channelId: String, msgId: String, emoji: String, user: String) {
        val cleanUser = user.ifBlank { "Colleague" }
        _messages.update { current ->
            val list = current[channelId] ?: return@update current
            var changed = false
            val updated = list.map { m ->
                if (m.id == msgId) {
                    changed = true
                    val reacts = m.reactions.toMutableMap()
                    val users = (reacts[emoji] ?: emptyList()).toMutableList()
                    if (users.contains(cleanUser)) users.remove(cleanUser) else users.add(cleanUser)
                    if (users.isEmpty()) reacts.remove(emoji) else reacts[emoji] = users
                    m.copy(reactions = reacts)
                } else m
            }
            if (!changed) current else current.toMutableMap().apply { put(channelId, updated) }
        }
        saveChatHistory()
    }

    fun sendChatMessage(channelId: String, text: String, replyTo: ChatMessage? = null) {
        val clean = text.trim()
        if (clean.isEmpty()) return

        val isBroadcast = (channelId == "all")
        val group = groupMap[channelId]
        val tsSec = System.currentTimeMillis() / 1000.0
        val msgId = UUID.randomUUID().toString()
        val replySender = replyTo?.let { if (it.isMe) username else it.sender }
        val replyText = replyTo?.content?.take(120)
        val msg = ChatMessage(
            id = msgId,
            channelId = channelId,
            sender = username,
            content = clean,
            timestampMs = System.currentTimeMillis(),
            isMe = true,
            isBroadcast = isBroadcast,
            replyToSender = replySender,
            replyToText = replyText
        )
        appendMessage(channelId, msg)

        val replyJson = if (replyTo != null && replySender != null && replyText != null) {
            JSONObject().apply {
                put("id", replyTo.id)
                put("sender", replySender)
                put("text", replyText)
            }
        } else null

        scope.launch {
            if (group != null) {
                val enc = crypto.encryptJson(JSONObject().apply {
                    put("type", "GROUP_MSG")
                    put("group_id", group.id)
                    put("group_name", group.name)
                    put("sender", username)
                    put("desk", desk)
                    put("content", clean)
                    put("msg_id", msgId)
                    put("timestamp", tsSec)
                    if (replyJson != null) put("reply_to", replyJson)
                })
                for (ip in group.members) {
                    if (ip != _localIp.value) sendTcpFrameWithRetry(ip, enc)
                }
                return@launch
            }

            val payloadJson = JSONObject().apply {
                put("type", if (isBroadcast) "BROADCAST" else "CHAT")
                put("sender", username)
                put("desk", desk)
                put("content", clean)
                put("msg_id", msgId)
                put("timestamp", tsSec)
                if (isBroadcast) put("channel", "all")
                if (replyJson != null) put("reply_to", replyJson)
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
                    try {
                        udpSocket?.send(DatagramPacket(encrypted, encrypted.size, InetAddress.getByName(channelId), UDP_PORT))
                    } catch (_: Exception) {}
                }
            }
        }
    }

    // ==================== FILE & PHOTO SHARING ====================

    fun sendFile(channelId: String, uri: Uri) {
        if (channelId == "all" || groupMap.containsKey(channelId)) return
        fileTransferCancelled.set(false)
        scope.launch {
            var wakeLock: android.os.PowerManager.WakeLock? = null
            var wifiLock: WifiManager.WifiLock? = null
            var fileName = "file_${System.currentTimeMillis()}"
            var fileSize = 0L
            try {
                val pm = context.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
                wakeLock = pm?.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "AeroLAN::FileSend")?.apply { acquire(30 * 60 * 1000L) }
                val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                @Suppress("DEPRECATION")
                wifiLock = wm?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "AeroLAN::WifiSend")?.apply { acquire() }

                val cr = context.contentResolver
                cr.query(uri, null, null, null, null)?.use { cursor ->
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val szIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (cursor.moveToFirst()) {
                        if (idx >= 0) fileName = cursor.getString(idx) ?: fileName
                        if (szIdx >= 0) fileSize = cursor.getLong(szIdx)
                    }
                }
                if (channelId == "all" || channelId.startsWith("group_")) return@launch

                _fileTransfer.value = FileTransferState(
                    active = true,
                    channelId = channelId,
                    filename = fileName,
                    isSending = true,
                    bytesDone = 0L,
                    totalBytes = fileSize
                )

                val sock = Socket()
                try {
                    sock.connect(InetSocketAddress(channelId, TCP_PORT), 6000)
                    sock.soTimeout = 95_000
                    runCatching {
                        sock.sendBufferSize = 8 * 1024 * 1024
                        sock.receiveBufferSize = 8 * 1024 * 1024
                        sock.tcpNoDelay = true
                    }
                    val dout = DataOutputStream(BufferedOutputStream(sock.getOutputStream(), 1_048_576))
                    val din = DataInputStream(java.io.BufferedInputStream(sock.getInputStream(), 1_048_576))

                    val offerPayload = crypto.encryptJson(JSONObject().apply {
                        put("type", "FILE_OFFER")
                        put("offer_id", UUID.randomUUID().toString())
                        put("filename", fileName)
                        put("filesize", fileSize)
                        put("sender", username)
                        put("desk", desk)
                        put("view_once", false)
                    })
                    writeFrame(dout, offerPayload)

                    val respBytes = readFrame(din)
                    val resp = crypto.decryptJson(respBytes)
                    if (resp.optString("status") != "ACCEPTED") {
                        val reason = resp.optString("reason", "Declined by recipient.")
                        _fileTransfer.value = FileTransferState()
                        appendMessage(channelId, ChatMessage(channelId = channelId, sender = "System", content = "❌ File rejected: $reason", isMe = false, msgType = "system"))
                        return@launch
                    }

                    sock.soTimeout = 0
                    val resumeOffset = resp.optLong("offset", 0L).let { if (it in 1 until fileSize) it else 0L }
                    var sentBytes = resumeOffset
                    val buf = ByteArray(2 * 1024 * 1024)
                    val startMs = System.currentTimeMillis()
                    var lastUiMs = 0L
                    cr.openInputStream(uri)?.use { input ->
                        if (resumeOffset > 0L) {
                            var skipped = 0L
                            while (skipped < resumeOffset) {
                                val s = input.skip(resumeOffset - skipped)
                                if (s <= 0L) break
                                skipped += s
                            }
                        }
                        while (true) {
                            if (fileTransferCancelled.get()) {
                                _fileTransfer.value = FileTransferState()
                                appendMessage(channelId, ChatMessage(channelId = channelId, sender = "System", content = "⚠️ File transfer cancelled: $fileName", isMe = false, msgType = "system"))
                                return@launch
                            }
                            val read = input.read(buf)
                            if (read < 0) break
                            if (read == 0) continue
                            val chunk = if (read == buf.size) buf else buf.copyOf(read)
                            writeFrame(dout, crypto.encryptBytes(chunk))
                            sentBytes += read
                            val nowMs = System.currentTimeMillis()
                            if (nowMs - lastUiMs >= 250L || (fileSize > 0 && sentBytes >= fileSize)) {
                                lastUiMs = nowMs
                                val elapsedSec = maxOf(0.1, (nowMs - startMs) / 1000.0)
                                val mbps = ((sentBytes - resumeOffset) / (1024.0 * 1024.0)) / elapsedSec
                                val eta = if (fileSize > sentBytes && mbps > 0.01) ((fileSize - sentBytes) / (1024.0 * 1024.0) / mbps).toLong() else 0L
                                _fileTransfer.value = FileTransferState(
                                    active = true,
                                    channelId = channelId,
                                    filename = fileName,
                                    isSending = true,
                                    bytesDone = sentBytes,
                                    totalBytes = fileSize,
                                    speedMbps = mbps,
                                    etaSeconds = eta
                                )
                            }
                        }
                    } ?: throw IllegalStateException("Cannot open selected file")

                    if (fileSize > 0L && sentBytes < fileSize) {
                        throw IllegalStateException("Incomplete read ($sentBytes / $fileSize bytes)")
                    }
                    writeFrame(dout, ByteArray(0))
                    _fileTransfer.value = FileTransferState()
                    val sizeStr = if (sentBytes >= 1024L * 1024L) String.format(Locale.US, "%.1f MB", sentBytes / (1024.0 * 1024.0)) else "${maxOf(1L, sentBytes / 1024L)} KB"
                    appendMessage(
                        channelId,
                        ChatMessage(
                            channelId = channelId,
                            sender = username,
                            content = "📎 Sent file: $fileName ($sizeStr)",
                            isMe = true,
                            msgType = "file",
                            fileSizeBytes = sentBytes
                        )
                    )
                } finally {
                    try { sock.close() } catch (_: Exception) {}
                }
            } catch (e: Exception) {
                val msg = e.message ?: "Network error"
                _fileTransfer.value = FileTransferState(
                    active = true,
                    channelId = channelId,
                    filename = fileName,
                    isSending = true,
                    totalBytes = fileSize,
                    error = msg,
                    retryUriString = uri.toString()
                )
                appendMessage(channelId, ChatMessage(channelId = channelId, sender = "System", content = "❌ File send interrupted ($fileName): $msg", isMe = false, msgType = "system"))
            } finally {
                runCatching { if (wakeLock?.isHeld == true) wakeLock.release() }
                runCatching { if (wifiLock?.isHeld == true) wifiLock.release() }
            }
        }
    }

    fun openReceivedFile(path: String) {
        try {
            val uri: Uri
            val mime: String
            if (path.startsWith("content://")) {
                uri = Uri.parse(path)
                mime = context.contentResolver.getType(uri) ?: "*/*"
            } else {
                val file = File(path)
                if (!file.exists()) return
                uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                val ext = file.extension.lowercase(Locale.US)
                mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*"
            }
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mime)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(intent)
        } catch (_: Exception) {}
    }

    // ==================== VOICE NOTES ====================

    @SuppressLint("MissingPermission")
    fun startVoiceNoteRecording() {
        if (voiceNoteRecording.get()) return
        voiceNoteRecording.set(true)
        voiceNoteBuffer = ByteArrayOutputStream()
        scope.launch {
            val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT).coerceAtLeast(1280)
            val rec = try {
                AudioRecord(MediaRecorder.AudioSource.MIC, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuf)
            } catch (_: Exception) { null }
            try {
                rec?.startRecording()
                val buf = ByteArray(1280)
                while (voiceNoteRecording.get()) {
                    val n = rec?.read(buf, 0, buf.size) ?: -1
                    if (n > 0) voiceNoteBuffer?.write(buf, 0, n)
                }
            } catch (_: Exception) {
            } finally {
                try { rec?.stop(); rec?.release() } catch (_: Exception) {}
            }
        }
    }

    fun stopAndSendVoiceNote(channelId: String) {
        if (!voiceNoteRecording.compareAndSet(true, false)) return
        val pcm = voiceNoteBuffer?.toByteArray() ?: return
        voiceNoteBuffer = null
        if (pcm.size < 1600) return

        val wav = pcmToWav(pcm, SAMPLE_RATE)
        val durationSec = pcm.size.toDouble() / (SAMPLE_RATE * 2)
        scope.launch {
            val dir = File(context.filesDir, "received_files").apply { mkdirs() }
            val localFile = File(dir, "vn_${System.currentTimeMillis()}.wav").apply { writeBytes(wav) }
            val memoId = UUID.randomUUID().toString()
            val b64 = Base64.encodeToString(wav, Base64.NO_WRAP)
            val enc = crypto.encryptJson(JSONObject().apply {
                put("type", "VOICE_MEMO")
                put("memo_id", memoId)
                put("sender", username)
                put("desk", desk)
                put("duration", durationSec)
                put("audio_b64", b64)
                put("audio", b64)
                put("is_broadcast", channelId == "all")
                put("timestamp", System.currentTimeMillis() / 1000.0)
            })
            if (channelId == "all") {
                peerMap.keys.forEach { ip -> if (ip != _localIp.value) sendTcpFrameWithRetry(ip, enc) }
            } else {
                sendTcpFrameWithRetry(channelId, enc)
            }
            appendMessage(
                channelId,
                ChatMessage(
                    channelId = channelId,
                    sender = username,
                    content = "🎙️ Voice Note (${String.format(Locale.US, "%.1fs", durationSec)})",
                    isMe = true,
                    msgType = "voice",
                    filePath = localFile.absolutePath
                )
            )
        }
    }

    fun playVoiceNote(path: String) {
        scope.launch {
            try {
                val mp = MediaPlayer().apply {
                    setDataSource(path)
                    prepare()
                    start()
                }
                mp.setOnCompletionListener { it.release() }
            } catch (_: Exception) {}
        }
    }

    private fun pcmToWav(pcm: ByteArray, sampleRate: Int): ByteArray {
        val out = ByteArrayOutputStream(44 + pcm.size)
        val totalDataLen = pcm.size + 36
        val byteRate = sampleRate * 2
        fun writeIntLE(v: Int) {
            out.write(v and 0xff); out.write((v shr 8) and 0xff); out.write((v shr 16) and 0xff); out.write((v shr 24) and 0xff)
        }
        fun writeShortLE(v: Int) {
            out.write(v and 0xff); out.write((v shr 8) and 0xff)
        }
        out.write("RIFF".toByteArray()); writeIntLE(totalDataLen); out.write("WAVE".toByteArray())
        out.write("fmt ".toByteArray()); writeIntLE(16); writeShortLE(1); writeShortLE(1)
        writeIntLE(sampleRate); writeIntLE(byteRate); writeShortLE(2); writeShortLE(16)
        out.write("data".toByteArray()); writeIntLE(pcm.size); out.write(pcm)
        return out.toByteArray()
    }

    // ==================== VOICE & VIDEO CALLS ====================

    fun isMasterAccount(): Boolean {
        val s = _settings.value
        if (s.licenseKey.isBlank() || s.isDelegatedLicense) return false
        val (ok, verifiedTier, _) = verifyEd25519License(s.licenseKey, enforceHardware = true)
        if (!ok) return false
        val t = verifiedTier.lowercase(Locale.US)
        return t == "corporate" || t == "professional" || t == "business"
    }

    fun blockPeer(ip: String, hours: Int) {
        if (!isMasterAccount()) return
        val untilMs = if (hours <= 0) Long.MAX_VALUE else System.currentTimeMillis() + hours * 3600_000L
        blockedPeers[ip] = untilMs
        saveBlockedPeers()
        _blockedVersion.update { it + 1 }
    }

    fun unblockPeer(ip: String) {
        blockedPeers.remove(ip)
        saveBlockedPeers()
        _blockedVersion.update { it + 1 }
    }

    fun isPeerBlocked(ip: String): Boolean {
        val until = blockedPeers[ip] ?: return false
        if (until != Long.MAX_VALUE && System.currentTimeMillis() >= until) {
            blockedPeers.remove(ip)
            saveBlockedPeers()
            _blockedVersion.update { it + 1 }
            return false
        }
        return true
    }

    fun getBlockRemainingMinutes(ip: String): Int {
        val until = blockedPeers[ip] ?: return 0
        if (until == Long.MAX_VALUE) return -1
        val remMs = until - System.currentTimeMillis()
        if (remMs <= 0) return 0
        return ((remMs + 59_999L) / 60_000L).toInt()
    }

    private fun saveBlockedPeers() {
        val obj = JSONObject()
        val now = System.currentTimeMillis()
        blockedPeers.forEach { (ip, until) ->
            if (until == Long.MAX_VALUE || until > now) obj.put(ip, until)
        }
        prefs.edit().putString("blocked_peers_json", obj.toString()).apply()
    }

    fun startVoiceCall(peerIp: String, peerName: String) {
        startCallInternal(peerIp, peerName, isVideo = false)
    }

    fun startVideoCall(peerIp: String, peerName: String) {
        startCallInternal(peerIp, peerName, isVideo = true)
    }

    private fun startCallInternal(peerIp: String, peerName: String, isVideo: Boolean) {
        if (callRunning.get()) return
        _voiceCall.value = VoiceCallState(
            active = true,
            incoming = false,
            isVideo = isVideo,
            peerIp = peerIp,
            peerName = peerName,
            statusText = if (isVideo) "Video calling $peerName..." else "Calling $peerName...",
            muted = false,
            speakerOn = _settings.value.speakerphoneByDefault
        )
        callMuted.set(false)
        useFrontCam.set(true)
        videoPaused.set(false)
        cameraRestartSignal.set(false)

        scope.launch {
            try {
                val sock = Socket()
                sock.connect(InetSocketAddress(peerIp, TCP_PORT), 6000)
                sock.soTimeout = 30_000
                val din = DataInputStream(sock.getInputStream())
                val dout = DataOutputStream(sock.getOutputStream())
                writeFrame(dout, crypto.encryptJson(JSONObject().apply {
                    put("type", if (isVideo) "VIDEO_CALL_OFFER" else "VOICE_CALL_OFFER")
                    put("sender", username)
                    put("desk", desk)
                }))
                val resp = crypto.decryptJson(readFrame(din))
                if (resp.optString("status") == "ACCEPTED") {
                    activeCallSocket = sock
                    runVoiceCallSession(sock, peerIp, peerName, isVideo)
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

    fun switchCamera() {
        if (!callRunning.get() || !_voiceCall.value.isVideo) return
        val nextFront = !useFrontCam.get()
        useFrontCam.set(nextFront)
        cameraRestartSignal.set(true)
        _voiceCall.update { it.copy(useFrontCamera = nextFront) }
    }

    fun toggleVideoPause() {
        if (!callRunning.get() || !_voiceCall.value.isVideo) return
        val nextPaused = !videoPaused.get()
        videoPaused.set(nextPaused)
        _voiceCall.update {
            it.copy(
                videoPaused = nextPaused,
                localVideoFrame = if (nextPaused) null else it.localVideoFrame
            )
        }
    }

    fun cycleVideoQuality() {
        val next = when (videoQualityMode) {
            "HD" -> "STD"
            "STD" -> "LOW"
            else -> "HD"
        }
        videoQualityMode = next
        _voiceCall.update { it.copy(videoQuality = next) }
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
        onCallStateChanged?.invoke(false, "", false)
    }

    @SuppressLint("MissingPermission")
    private fun runVoiceCallSession(sock: Socket, peerIp: String, peerName: String, isVideo: Boolean = false) {
        callRunning.set(true)
        try { sock.tcpNoDelay = true } catch (_: Exception) {}
        onCallStateChanged?.invoke(true, peerName, isVideo)
        _voiceCall.update {
            it.copy(
                active = true,
                incoming = false,
                isVideo = isVideo,
                peerIp = peerIp,
                peerName = peerName,
                statusText = if (isVideo) "Video Connected" else "Connected",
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

        val sendLock = Any()
        val sendJob = scope.launch {
            try {
                recorder?.startRecording()
                val buf = ByteArray(1280)
                while (callRunning.get() && !sock.isClosed) {
                    val n = recorder?.read(buf, 0, buf.size) ?: -1
                    if (n > 0 && !callMuted.get()) {
                        val rawPcm = buf.copyOfRange(0, n)
                        val enc = if (isVideo) {
                            crypto.encryptJson(JSONObject().put("t", "A").put("d", Base64.encodeToString(rawPcm, Base64.NO_WRAP)))
                        } else {
                            crypto.encryptBytes(rawPcm)
                        }
                        synchronized(sendLock) { writeFrame(dout, enc) }
                    } else if (callMuted.get()) {
                        delay(40)
                    }
                }
            } catch (_: Exception) {
                callRunning.set(false)
            }
        }

        val videoJob = if (isVideo) {
            scope.launch {
                try {
                    val cm = context.getSystemService(Context.CAMERA_SERVICE) as? android.hardware.camera2.CameraManager
                    while (cm != null && callRunning.get() && !sock.isClosed) {
                        cameraRestartSignal.set(false)
                        val desiredFacing = if (useFrontCam.get()) {
                            android.hardware.camera2.CameraCharacteristics.LENS_FACING_FRONT
                        } else {
                            android.hardware.camera2.CameraCharacteristics.LENS_FACING_BACK
                        }
                        val camId = cm.cameraIdList.firstOrNull { id ->
                            cm.getCameraCharacteristics(id).get(android.hardware.camera2.CameraCharacteristics.LENS_FACING) == desiredFacing
                        } ?: cm.cameraIdList.firstOrNull()
                        if (camId != null) {
                    val chars = cm.getCameraCharacteristics(camId)
                    val sensorOrientation = chars.get(android.hardware.camera2.CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
                    val isFrontCam = chars.get(android.hardware.camera2.CameraCharacteristics.LENS_FACING) ==
                        android.hardware.camera2.CameraCharacteristics.LENS_FACING_FRONT
                    val camThread = android.os.HandlerThread("AeroCamThread").apply { start() }
                    val camHandler = android.os.Handler(camThread.looper)
                    val jpegSizes = chars.get(android.hardware.camera2.CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                        ?.getOutputSizes(android.graphics.ImageFormat.JPEG)
                    val chosenSize = jpegSizes
                        ?.filter { it.width <= 1280 && it.height <= 720 }
                        ?.maxByOrNull { it.width * it.height }
                    val capW = chosenSize?.width ?: 640
                    val capH = chosenSize?.height ?: 480
                    val reader = android.media.ImageReader.newInstance(capW, capH, android.graphics.ImageFormat.JPEG, 2)
                    val videoSending = AtomicBoolean(false)
                    var lastSent = 0L
                    reader.setOnImageAvailableListener({ r ->
                        val img = r.acquireLatestImage() ?: return@setOnImageAvailableListener
                        try {
                            val qMode = videoQualityMode
                            val (targetMaxSide, targetJpegQ, minIntervalMs) = when (qMode) {
                                "LOW" -> Triple(360f, 60, 83L)
                                "STD" -> Triple(480f, 72, 66L)
                                else -> Triple(720f, 78, 50L)
                            }
                            val now = System.currentTimeMillis()
                            if (!videoPaused.get() && now - lastSent >= minIntervalMs && callRunning.get() && !sock.isClosed && videoSending.compareAndSet(false, true)) {
                                lastSent = now
                                val buffer = img.planes[0].buffer
                                val rawBytes = ByteArray(buffer.remaining())
                                buffer.get(rawBytes)
                                scope.launch {
                                    try {
                                        val srcBmp = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size)
                                        val finalBytes = if (srcBmp != null) {
                                            val wm = context.getSystemService(Context.WINDOW_SERVICE) as? android.view.WindowManager
                                            @Suppress("DEPRECATION")
                                            val dispRot = wm?.defaultDisplay?.rotation ?: android.view.Surface.ROTATION_0
                                            val deviceDeg = when (dispRot) {
                                                android.view.Surface.ROTATION_90 -> 90
                                                android.view.Surface.ROTATION_180 -> 180
                                                android.view.Surface.ROTATION_270 -> 270
                                                else -> 0
                                            }
                                            val rotDeg = if (isFrontCam) {
                                                (sensorOrientation + deviceDeg) % 360
                                            } else {
                                                (sensorOrientation - deviceDeg + 360) % 360
                                            }
                                            val oriented = if (rotDeg != 0) {
                                                val m = android.graphics.Matrix().apply { postRotate(rotDeg.toFloat()) }
                                                Bitmap.createBitmap(srcBmp, 0, 0, srcBmp.width, srcBmp.height, m, true)
                                            } else {
                                                srcBmp
                                            }
                                            val maxSide = targetMaxSide
                                            val scale = minOf(1f, maxSide / maxOf(oriented.width, oriented.height).toFloat())
                                            val tw = (oriented.width * scale).toInt().coerceAtLeast(1)
                                            val th = (oriented.height * scale).toInt().coerceAtLeast(1)
                                            val scaled = Bitmap.createScaledBitmap(oriented, tw, th, true)
                                            val previewBmp = if (isFrontCam) {
                                                val mirrorM = android.graphics.Matrix().apply { postScale(-1f, 1f, scaled.width / 2f, scaled.height / 2f) }
                                                Bitmap.createBitmap(scaled, 0, 0, scaled.width, scaled.height, mirrorM, true)
                                            } else {
                                                scaled.copy(Bitmap.Config.ARGB_8888, false)
                                            }
                                            if (!videoPaused.get()) {
                                                _voiceCall.update { it.copy(localVideoFrame = previewBmp) }
                                            } else {
                                                previewBmp.recycle()
                                            }
                                            val baos = ByteArrayOutputStream()
                                            scaled.compress(Bitmap.CompressFormat.JPEG, targetJpegQ, baos)
                                            if (scaled !== oriented) scaled.recycle()
                                            if (oriented !== srcBmp) oriented.recycle()
                                            srcBmp.recycle()
                                            baos.toByteArray()
                                        } else rawBytes
                                        val enc = crypto.encryptJson(JSONObject().put("t", "V").put("d", Base64.encodeToString(finalBytes, Base64.NO_WRAP)))
                                        synchronized(sendLock) { writeFrame(dout, enc) }
                                    } catch (_: Exception) {
                                    } finally {
                                        videoSending.set(false)
                                    }
                                }
                            }
                        } finally {
                            img.close()
                        }
                    }, camHandler)
                        var camDev: android.hardware.camera2.CameraDevice? = null
                        cm.openCamera(camId, object : android.hardware.camera2.CameraDevice.StateCallback() {
                            override fun onOpened(camera: android.hardware.camera2.CameraDevice) {
                                camDev = camera
                                try {
                                    val req = camera.createCaptureRequest(android.hardware.camera2.CameraDevice.TEMPLATE_PREVIEW).apply {
                                        addTarget(reader.surface)
                                    }
                                    @Suppress("DEPRECATION")
                                    camera.createCaptureSession(listOf(reader.surface), object : android.hardware.camera2.CameraCaptureSession.StateCallback() {
                                        override fun onConfigured(session: android.hardware.camera2.CameraCaptureSession) {
                                            try { session.setRepeatingRequest(req.build(), null, camHandler) } catch (_: Exception) {}
                                        }
                                        override fun onConfigureFailed(session: android.hardware.camera2.CameraCaptureSession) {}
                                    }, camHandler)
                                } catch (_: Exception) {}
                            }
                            override fun onDisconnected(camera: android.hardware.camera2.CameraDevice) { camera.close() }
                            override fun onError(camera: android.hardware.camera2.CameraDevice, error: Int) { camera.close() }
                        }, camHandler)
                        while (callRunning.get() && !sock.isClosed && !cameraRestartSignal.get()) { delay(120) }
                        try { camDev?.close(); reader.close(); camThread.quitSafely() } catch (_: Exception) {}
                        } else {
                            break
                        }
                    }
                } catch (_: Exception) {}
            }
        } else null

        try {
            sock.tcpNoDelay = true
            sock.soTimeout = 10_000
            player?.play()
            while (callRunning.get() && !sock.isClosed) {
                val frame = readFrame(din)
                val plain = crypto.decryptBytes(frame)
                if (isVideo && plain.isNotEmpty() && plain[0] == '{'.code.toByte()) {
                    try {
                        val j = JSONObject(String(plain, Charsets.UTF_8))
                        if (j.optString("t") == "END") {
                            break
                        }
                        val dBytes = Base64.decode(j.optString("d"), Base64.DEFAULT)
                        if (j.optString("t") == "A") {
                            player?.write(dBytes, 0, dBytes.size)
                        } else if (j.optString("t") == "V") {
                            val bmp = BitmapFactory.decodeByteArray(dBytes, 0, dBytes.size)
                            if (bmp != null) _voiceCall.update { it.copy(remoteVideoFrame = bmp) }
                        }
                    } catch (_: Exception) {}
                } else {
                    player?.write(plain, 0, plain.size)
                }
            }
        } catch (_: Exception) {
        } finally {
            callRunning.set(false)
            sendJob.cancel()
            videoJob?.cancel()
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
                    activeScreenSocket = sock
                    runScreenViewerLoop(sock, peerIp, peerName, false)
                } else {
                    sock.close()
                    _screenShare.value = ScreenShareState()
                }
            } catch (_: Exception) {
                _screenShare.value = ScreenShareState()
            }
        }
    }

    fun startMobileScreenShare(peerIp: String, peerName: String) {
        if (screenRunning.get()) return
        _screenShare.value = ScreenShareState(
            active = true,
            isHosting = true,
            peerIp = peerIp,
            peerName = peerName,
            statusText = "Requesting screen capture permission..."
        )
        scope.launch {
            val perm = requestMediaProjectionSync()
            if (perm == null) {
                _screenShare.value = ScreenShareState()
                return@launch
            }
            val (resultCode, data) = perm
            _screenShare.update { it.copy(statusText = "Offering screen to $peerName...") }
            try {
                val sock = Socket()
                sock.connect(InetSocketAddress(peerIp, TCP_PORT), 6000)
                sock.soTimeout = 50_000
                val din = DataInputStream(sock.getInputStream())
                val dout = DataOutputStream(sock.getOutputStream())
                writeFrame(dout, crypto.encryptJson(JSONObject().apply {
                    put("type", "SCREEN_OFFER")
                    put("mode", "share")
                    put("sender", username)
                    put("desk", desk)
                }))
                val resp = crypto.decryptJson(readFrame(din))
                if (resp.optString("status") == "ACCEPTED") {
                    activeScreenSocket = sock
                    runMobileScreenHostLoop(sock, peerIp, peerName, resultCode, data)
                } else {
                    sock.close()
                    _screenShare.value = ScreenShareState()
                }
            } catch (_: Exception) {
                _screenShare.value = ScreenShareState()
            }
        }
    }

    private fun requestMediaProjectionSync(): Pair<Int, Intent>? {
        val requester = onRequestMediaProjection ?: return null
        val latch = java.util.concurrent.CountDownLatch(1)
        var resCode = Activity.RESULT_CANCELED
        var resData: Intent? = null
        requester { code, data ->
            resCode = code
            resData = data
            latch.countDown()
        }
        latch.await(60, java.util.concurrent.TimeUnit.SECONDS)
        val intentData = resData
        return if (resCode == Activity.RESULT_OK && intentData != null) {
            resCode to intentData
        } else {
            null
        }
    }

    private fun runMobileScreenHostLoop(sock: Socket, peerIp: String, peerName: String, resultCode: Int, data: Intent) {
        screenRunning.set(true)
        onMediaProjectionForeground?.invoke(true, peerName)
        _screenShare.value = ScreenShareState(
            active = true,
            isHosting = true,
            peerIp = peerIp,
            peerName = peerName,
            statusText = "Sharing your mobile screen with $peerName"
        )
        try {
            // Brief pause so foreground service with mediaProjection type is active before getMediaProjection
            Thread.sleep(150)
            val mpm = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val mp = mpm.getMediaProjection(resultCode, data) ?: run {
                endScreenShare()
                return
            }
            mediaProjection = mp
            val dm = context.resources.displayMetrics
            val maxDim = 720
            val scale = minOf(1.0f, maxDim.toFloat() / maxOf(dm.widthPixels, dm.heightPixels).toFloat())
            val width = ((dm.widthPixels * scale).toInt()).coerceAtLeast(320) and 1.inv()
            val height = ((dm.heightPixels * scale).toInt()).coerceAtLeast(320) and 1.inv()
            val density = dm.densityDpi

            val ht = HandlerThread("AeroScreenCap").apply { start() }
            screenHandlerThread = ht
            val handler = Handler(ht.looper)

            mp.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    endScreenShare()
                }
            }, handler)

            val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
            screenImageReader = reader
            virtualDisplay = mp.createVirtualDisplay(
                "AeroMobileScreen",
                width,
                height,
                density,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface,
                null,
                handler
            )

            sock.tcpNoDelay = true
            sock.soTimeout = 5_000
            val din = DataInputStream(java.io.BufferedInputStream(sock.getInputStream(), 524_288))
            val dout = DataOutputStream(BufferedOutputStream(sock.getOutputStream(), 524_288))

            val recvThread = Thread {
                try {
                    while (screenRunning.get() && !sock.isClosed) {
                        val raw = try {
                            readFrame(din)
                        } catch (_: java.net.SocketTimeoutException) {
                            continue
                        }
                        val plain = crypto.decryptBytes(raw)
                        if (plain.isNotEmpty() && plain[0] == '{'.code.toByte()) {
                            val j = JSONObject(String(plain, Charsets.UTF_8))
                            when (j.optString("type")) {
                                "SCREEN_STOP" -> {
                                    screenRunning.set(false)
                                    break
                                }
                                "INPUT" -> {
                                    val acc = AeroAccessibilityService.instance
                                    if (acc != null) {
                                        when (j.optString("event")) {
                                            "tap", "mouse_down" -> {
                                                val nx = j.optDouble("x", 0.5).toFloat()
                                                val ny = j.optDouble("y", 0.5).toFloat()
                                                acc.performTap(nx, ny)
                                            }
                                            "swipe" -> {
                                                val x1 = j.optDouble("x1", 0.5).toFloat()
                                                val y1 = j.optDouble("y1", 0.5).toFloat()
                                                val x2 = j.optDouble("x2", 0.5).toFloat()
                                                val y2 = j.optDouble("y2", 0.5).toFloat()
                                                acc.performSwipe(x1, y1, x2, y2)
                                            }
                                            "nav" -> {
                                                acc.performGlobalNav(j.optString("action", ""))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                } catch (_: Exception) {
                    screenRunning.set(false)
                }
            }.apply { isDaemon = true; start() }

            var lastSentMs = 0L
            while (screenRunning.get() && !sock.isClosed) {
                val now = System.currentTimeMillis()
                if (now - lastSentMs < 55L) {
                    Thread.sleep(10)
                    continue
                }
                val img = reader.acquireLatestImage()
                if (img == null) {
                    Thread.sleep(10)
                    continue
                }
                var bmp: Bitmap? = null
                var cropped: Bitmap? = null
                try {
                    val plane = img.planes[0]
                    val buffer = plane.buffer
                    val pixelStride = plane.pixelStride
                    val rowStride = plane.rowStride
                    val rowPadding = rowStride - pixelStride * width
                    val bmpWidth = width + rowPadding / pixelStride
                    bmp = Bitmap.createBitmap(bmpWidth, height, Bitmap.Config.ARGB_8888)
                    bmp.copyPixelsFromBuffer(buffer)
                    val outBmp = if (rowPadding > 0) {
                        cropped = Bitmap.createBitmap(bmp, 0, 0, width, height)
                        cropped
                    } else {
                        bmp
                    }
                    val baos = ByteArrayOutputStream()
                    outBmp.compress(Bitmap.CompressFormat.JPEG, 60, baos)
                    val enc = crypto.encryptBytes(baos.toByteArray())
                    synchronized(screenSendLock) {
                        writeFrame(dout, enc)
                    }
                    lastSentMs = now
                } finally {
                    img.close()
                    cropped?.recycle()
                    bmp?.recycle()
                }
            }
            recvThread.interrupt()
        } catch (_: Exception) {
        } finally {
            endScreenShare()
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
        // Remote control removed on Android (view-only)
    }

    fun sendRemoteKey(vkCode: Int) {
        // Remote control removed on Android (view-only)
    }

    fun sendRemoteSwipe(x1: Float, y1: Float, x2: Float, y2: Float) {
        // Remote control removed on Android (view-only)
    }

    fun sendRemoteNav(action: String) {
        // Remote control removed on Android (view-only)
    }

    fun runConnectionDiagnostics(): String {
        val sb = StringBuilder()
        val myIp = _localIp.value
        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val wifiEnabled = wm?.isWifiEnabled == true
        val proxyHost = System.getProperty("http.proxyHost") ?: System.getProperty("https.proxyHost")
        sb.appendLine("Local IP: $myIp")
        sb.appendLine("Wi-Fi Enabled: ${if (wifiEnabled) "Yes" else "No"}")
        sb.appendLine("Proxy Detected: ${proxyHost ?: "None"}")
        val targets = (peerMap.keys + manualIps).filter { it != myIp && !it.startsWith("127.") }.distinct()
        if (targets.isEmpty()) {
            sb.appendLine("Known Peers: None discovered yet.")
            sb.appendLine("\nLikely causes:")
            sb.appendLine("• Different Wi-Fi/subnet or Guest Wi-Fi with AP Isolation enabled")
            sb.appendLine("• Windows Firewall blocking UDP 37020 / TCP 37021")
            sb.appendLine("• Mismatched Workspace Passphrase")
        } else {
            sb.appendLine("Reachability (TCP $TCP_PORT):")
            targets.take(5).forEach { ip ->
                val ok = runCatching {
                    Socket().use { s -> s.connect(InetSocketAddress(ip, TCP_PORT), 1200) }
                    true
                }.getOrDefault(false)
                val name = peerMap[ip]?.user ?: ip
                sb.appendLine("• $name: ${if (ok) "Connected ✅" else "Unreachable ❌ (Check firewall/AP isolation)"}")
            }
        }
        return sb.toString().trim()
    }

    fun endScreenShare() {
        screenRunning.set(false)
        pendingScreenDecision?.invoke(false)
        pendingScreenDecision = null
        try { virtualDisplay?.release() } catch (_: Exception) {}
        virtualDisplay = null
        try { screenImageReader?.close() } catch (_: Exception) {}
        screenImageReader = null
        try { mediaProjection?.stop() } catch (_: Exception) {}
        mediaProjection = null
        try { screenHandlerThread?.quitSafely() } catch (_: Exception) {}
        screenHandlerThread = null
        onMediaProjectionForeground?.invoke(false, "")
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
            sock.tcpNoDelay = true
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

    // ==================== PERSISTENCE ====================

    private fun appendMessage(channelId: String, msg: ChatMessage) {
        _messages.update { current ->
            val list = (current[channelId].orEmpty() + msg).takeLast(200)
            current + (channelId to list)
        }
        saveChatHistory()
        if (!msg.isMe && activeChannelId != channelId && !_settings.value.dndEnabled) {
            _unreadCounts.update { current ->
                current + (channelId to ((current[channelId] ?: 0) + 1))
            }
            onNotifyMessage?.invoke(channelId, msg.sender, msg.content)
        } else if (!msg.isMe && activeChannelId != channelId) {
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
                        put("msgType", m.msgType)
                        if (m.filePath != null) put("filePath", m.filePath)
                        put("fileSizeBytes", m.fileSizeBytes)
                        if (!m.replyToSender.isNullOrBlank()) put("replyToSender", m.replyToSender)
                        if (!m.replyToText.isNullOrBlank()) put("replyToText", m.replyToText)
                        put("isEdited", m.isEdited)
                        put("isPriority", m.isPriority)
                        put("selfConfirmed", m.selfConfirmed)
                        if (m.confirmedBy.isNotEmpty()) put("confirmedBy", JSONArray(m.confirmedBy))
                        if (m.reactions.isNotEmpty()) {
                            val rObj = JSONObject()
                            for ((emo, users) in m.reactions) {
                                rObj.put(emo, JSONArray(users))
                            }
                            put("reactions", rObj)
                        }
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
                    val reactsMap = mutableMapOf<String, List<String>>()
                    o.optJSONObject("reactions")?.let { rObj ->
                        val rKeys = rObj.keys()
                        while (rKeys.hasNext()) {
                            val emo = rKeys.next()
                            val uArr = rObj.optJSONArray(emo) ?: JSONArray()
                            val uList = (0 until uArr.length()).map { uArr.optString(it) }.filter { it.isNotBlank() }
                            if (uList.isNotEmpty()) reactsMap[emo] = uList
                        }
                    }
                    list.add(
                        ChatMessage(
                            id = o.optString("id"),
                            channelId = ch,
                            sender = o.optString("sender"),
                            content = o.optString("content"),
                            timestampMs = o.optLong("ts"),
                            isMe = o.optBoolean("isMe"),
                            isBroadcast = o.optBoolean("isBroadcast"),
                            msgType = o.optString("msgType", "text"),
                            filePath = o.optString("filePath", "").ifBlank { null },
                            fileSizeBytes = o.optLong("fileSizeBytes", 0L),
                            replyToSender = o.optString("replyToSender", "").ifBlank { null },
                            replyToText = o.optString("replyToText", "").ifBlank { null },
                            reactions = reactsMap,
                            isEdited = o.optBoolean("isEdited", false),
                            isPriority = o.optBoolean("isPriority", false),
                            selfConfirmed = o.optBoolean("selfConfirmed", false),
                            confirmedBy = (o.optJSONArray("confirmedBy") ?: JSONArray()).let { a ->
                                (0 until a.length()).mapNotNull { idx -> a.optString(idx).takeIf { s -> s.isNotBlank() } }
                            }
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

    private fun saveGroups() {
        try {
            val arr = JSONArray()
            for (g in groupMap.values) {
                arr.put(JSONObject().apply {
                    put("id", g.id)
                    put("name", g.name)
                    put("members", JSONArray(g.members))
                    put("creatorIp", g.creatorIp)
                    put("creatorName", g.creatorName)
                    if (!g.pinnedMsgId.isNullOrBlank()) put("pinnedMsgId", g.pinnedMsgId)
                    if (!g.pinnedText.isNullOrBlank()) put("pinnedText", g.pinnedText)
                    if (!g.pinnedSender.isNullOrBlank()) put("pinnedSender", g.pinnedSender)
                })
            }
            prefs.edit().putString(GROUPS_KEY, arr.toString()).apply()
        } catch (_: Exception) {}
    }

    private fun loadGroups() {
        val raw = prefs.getString(GROUPS_KEY, null) ?: return
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val id = o.optString("id")
                val name = o.optString("name")
                val mArr = o.optJSONArray("members") ?: JSONArray()
                val members = (0 until mArr.length()).map { mArr.getString(it) }
                if (id.isNotBlank()) groupMap[id] = GroupChannel(
                    id = id,
                    name = name,
                    members = members,
                    creatorIp = o.optString("creatorIp", ""),
                    creatorName = o.optString("creatorName", ""),
                    pinnedMsgId = o.optString("pinnedMsgId", "").ifBlank { null },
                    pinnedText = o.optString("pinnedText", "").ifBlank { null },
                    pinnedSender = o.optString("pinnedSender", "").ifBlank { null }
                )
            }
            emitGroups()
        } catch (_: Exception) {}
    }

    private fun emitGroups() {
        _groups.value = groupMap.values.sortedBy { it.name }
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
                    val licTok = resp.optString("license_token", "").trim()
                    if (licTok.isNotEmpty()) {
                        onFloatingLicenseReceived(licTok, ip, resp.optString("user", "Master"))
                    }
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
                val sock = udpSocket
                if (sock == null) {
                    delay(1000)
                    continue
                }
                val pkt = DatagramPacket(buf, buf.size)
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
                            val mid = dec.optString("msg_id", "").ifBlank { UUID.randomUUID().toString() }
                            val rObj = dec.optJSONObject("reply_to")
                            if (sName != username) {
                                val ch = if (mType == "BROADCAST") "all" else senderIp
                                appendMessage(
                                    ch,
                                    ChatMessage(
                                        id = mid,
                                        channelId = ch,
                                        sender = sName,
                                        content = content,
                                        isMe = false,
                                        isBroadcast = (mType == "BROADCAST"),
                                        isPriority = dec.optBoolean("is_priority", false),
                                        replyToSender = rObj?.optString("sender")?.ifBlank { null },
                                        replyToText = rObj?.optString("text")?.ifBlank { null }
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
            val din = DataInputStream(java.io.BufferedInputStream(sock.getInputStream(), 524_288))
            val dout = DataOutputStream(BufferedOutputStream(sock.getOutputStream(), 524_288))
            val payload = readFrame(din)
            val msg = crypto.decryptJson(payload)
            val mType = msg.optString("type")

            if (senderIp != _localIp.value && !senderIp.startsWith("127.")) {
                val sName = msg.optString("sender", msg.optString("user", peerMap[senderIp]?.user ?: "Colleague"))
                val sDesk = msg.optString("desk", peerMap[senderIp]?.desk ?: "Station")
                val sStat = msg.optString("status", peerMap[senderIp]?.status ?: "Available")
                upsertPeer(senderIp, sName, sDesk, sStat, msg.optString("version", APP_VERSION))
            }

            if (mType != "HEARTBEAT" && isPeerBlocked(senderIp)) {
                writeFrame(dout, crypto.encryptJson(JSONObject().put("status", "DECLINED").put("reason", "Blocked by recipient")))
                return
            }

            when (mType) {
                "HEARTBEAT" -> {
                    val licTok = msg.optString("license_token", "").trim()
                    if (licTok.isNotEmpty()) {
                        onFloatingLicenseReceived(licTok, senderIp, msg.optString("user", "Master"))
                    }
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
                    val mid = msg.optString("msg_id", "").ifBlank { UUID.randomUUID().toString() }
                    val rObj = msg.optJSONObject("reply_to")
                    if (!(isBcast && sName == username)) {
                        appendMessage(
                            ch,
                            ChatMessage(
                                id = mid,
                                channelId = ch,
                                sender = sName,
                                content = content,
                                isMe = false,
                                isBroadcast = isBcast,
                                isPriority = msg.optBoolean("is_priority", false),
                                replyToSender = rObj?.optString("sender")?.ifBlank { null },
                                replyToText = rObj?.optString("text")?.ifBlank { null }
                            )
                        )
                    }
                    writeFrame(dout, crypto.encryptJson(JSONObject().put("status", "ACK")))
                }
                "GROUP_CREATE" -> {
                    val gid = msg.optString("group_id")
                    val gname = msg.optString("group_name", "Team Group")
                    val creator = msg.optString("sender", "Colleague")
                    val mArr = msg.optJSONArray("members") ?: JSONArray()
                    val members = (0 until mArr.length()).map { mArr.getString(it) }
                    if (gid.isNotBlank() && !groupMap.containsKey(gid)) {
                        _incomingGroupInvite.value = GroupInviteState(
                            active = true,
                            groupId = gid,
                            groupName = gname,
                            creator = creator,
                            members = members
                        )
                    }
                    writeFrame(dout, crypto.encryptJson(JSONObject().put("status", "ACK")))
                }
                "GROUP_LEAVE" -> {
                    val gid = msg.optString("group_id")
                    val leaver = msg.optString("sender", "Colleague")
                    val grp = groupMap[gid]
                    if (gid.isNotBlank() && grp != null) {
                        groupMap[gid] = grp.copy(members = grp.members.filterNot { it == senderIp })
                        saveGroups()
                        emitGroups()
                        appendMessage(gid, ChatMessage(channelId = gid, sender = "System", content = "🚪 $leaver left or declined the group.", isMe = false))
                    }
                    writeFrame(dout, crypto.encryptJson(JSONObject().put("status", "ACK")))
                }
                "DELETE_MSG" -> {
                    val rawCh = msg.optString("channel_id")
                    val ch = if (rawCh.startsWith("group_") || rawCh == "all") rawCh else senderIp
                    val mid = msg.optString("msg_id")
                    if (mid.isNotBlank()) {
                        deleteMessageForMe(ch, mid)
                    }
                    writeFrame(dout, crypto.encryptJson(JSONObject().put("status", "ACK")))
                }
                "REACT_MSG" -> {
                    val rawCh = msg.optString("channel_id")
                    val ch = if (rawCh.startsWith("group_") || rawCh == "all") rawCh else senderIp
                    val mid = msg.optString("msg_id")
                    val emo = msg.optString("emoji")
                    val sName = msg.optString("sender", "Colleague")
                    if (mid.isNotBlank() && emo.isNotBlank()) {
                        applyReaction(ch, mid, emo, sName)
                    }
                    writeFrame(dout, crypto.encryptJson(JSONObject().put("status", "ACK")))
                }
                "EDIT_MSG" -> {
                    val rawCh = msg.optString("channel_id")
                    val ch = if (rawCh.startsWith("group_") || rawCh == "all") rawCh else senderIp
                    val mid = msg.optString("msg_id")
                    val newContent = msg.optString("content", "")
                    if (mid.isNotBlank() && newContent.isNotBlank()) {
                        applyEditMessage(ch, mid, newContent)
                    }
                    writeFrame(dout, crypto.encryptJson(JSONObject().put("status", "ACK")))
                }
                "PIN_MSG" -> {
                    val gid = msg.optString("group_id")
                    val mid = msg.optString("msg_id")
                    val txt = msg.optString("text", "")
                    val snd = msg.optString("sender", "Admin")
                    if (gid.isNotBlank()) {
                        applyPinMessage(gid, mid, txt, snd)
                    }
                    writeFrame(dout, crypto.encryptJson(JSONObject().put("status", "ACK")))
                }
                "BROADCAST_ACK" -> {
                    val aKey = msg.optString("alert_key")
                    val ackUser = msg.optString("sender", "Colleague")
                    val ackDesk = msg.optString("desk", "")
                    if (aKey.isNotBlank()) {
                        applyBroadcastAck(aKey, ackUser, ackDesk)
                    }
                    writeFrame(dout, crypto.encryptJson(JSONObject().put("status", "ACK")))
                }
                "GROUP_MSG" -> {
                    val gid = msg.optString("group_id")
                    val gname = msg.optString("group_name", "Team Group")
                    val sName = msg.optString("sender", "Colleague")
                    val content = msg.optString("content", "")
                    val mid = msg.optString("msg_id", "").ifBlank { UUID.randomUUID().toString() }
                    val rObj = msg.optJSONObject("reply_to")
                    if (gid.isNotBlank()) {
                        if (!groupMap.containsKey(gid)) {
                            groupMap[gid] = GroupChannel(gid, gname, listOf(senderIp, _localIp.value))
                            saveGroups()
                            emitGroups()
                        }
                        if (sName != username) {
                            appendMessage(
                                gid,
                                ChatMessage(
                                    id = mid,
                                    channelId = gid,
                                    sender = sName,
                                    content = content,
                                    isMe = false,
                                    replyToSender = rObj?.optString("sender")?.ifBlank { null },
                                    replyToText = rObj?.optString("text")?.ifBlank { null }
                                )
                            )
                        }
                    }
                    writeFrame(dout, crypto.encryptJson(JSONObject().put("status", "ACK")))
                }
                "FILE_OFFER" -> {
                    val sName = msg.optString("sender", "Colleague")
                    val rawName = msg.optString("filename", "file.bin").replace("\\", "/")
                    val fname = File(rawName).name.ifBlank { "file.bin" }
                    val fsize = msg.optLong("filesize", 0L)
                    val b64 = msg.optString("data", "")

                    if (b64.isNotBlank()) {
                        val dir = File(context.filesDir, "received_files").apply { mkdirs() }
                        val out = File(dir, fname)
                        val bytes = Base64.decode(b64, Base64.DEFAULT)
                        out.writeBytes(bytes)
                        appendMessage(
                            senderIp,
                            ChatMessage(
                                channelId = senderIp,
                                sender = sName,
                                content = "📎 Received file: $fname (${maxOf(1, bytes.size / 1024)} KB)",
                                isMe = false,
                                msgType = "file",
                                filePath = out.absolutePath,
                                fileSizeBytes = bytes.size.toLong()
                            )
                        )
                        writeFrame(dout, crypto.encryptJson(JSONObject().put("status", "ACK")))
                    } else {
                        var accepted = _settings.value.autoAcceptFiles
                        var chosenTreeUri: Uri? = null
                        if (!accepted) {
                            val latch = java.util.concurrent.CountDownLatch(1)
                            pendingFileDecision = { ok, tree ->
                                accepted = ok
                                chosenTreeUri = tree
                                latch.countDown()
                            }
                            _incomingFileOffer.value = IncomingFileOfferState(
                                active = true,
                                senderIp = senderIp,
                                senderName = sName,
                                filename = fname,
                                filesize = fsize
                            )
                            latch.await(85, java.util.concurrent.TimeUnit.SECONDS)
                            if (_incomingFileOffer.value.active) {
                                _incomingFileOffer.value = IncomingFileOfferState()
                                pendingFileDecision = null
                            }
                        }

                        if (!accepted) {
                            writeFrame(dout, crypto.encryptJson(JSONObject().put("status", "DECLINED").put("reason", "Declined by recipient.")))
                            return
                        }

                        val ext = fname.substringAfterLast('.', "")
                        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext.lowercase(Locale.US)) ?: "application/octet-stream"
                        var savedPathOrUri = ""
                        var outStream: java.io.OutputStream? = null

                        if (chosenTreeUri != null) {
                            val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(
                                chosenTreeUri,
                                DocumentsContract.getTreeDocumentId(chosenTreeUri)
                            )
                            val docUri = DocumentsContract.createDocument(context.contentResolver, parentDocUri, mime, fname)
                            if (docUri != null) {
                                outStream = context.contentResolver.openOutputStream(docUri)
                                savedPathOrUri = docUri.toString()
                            }
                        }
                        if (outStream == null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            val cv = ContentValues().apply {
                                put(MediaStore.Downloads.DISPLAY_NAME, fname)
                                put(MediaStore.Downloads.MIME_TYPE, mime)
                                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/AeroLAN")
                            }
                            val dlUri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv)
                            if (dlUri != null) {
                                outStream = context.contentResolver.openOutputStream(dlUri)
                                savedPathOrUri = dlUri.toString()
                            }
                        }
                        var resumeOffset = 0L
                        var partFile: File? = null
                        var finalFile: File? = null
                        if (outStream == null) {
                            val dir = File(context.filesDir, "received_files").apply { mkdirs() }
                            finalFile = File(dir, fname)
                            partFile = File(dir, "$fname.part")
                            if (partFile.exists() && partFile.length() in 1 until fsize) {
                                resumeOffset = partFile.length()
                            }
                            outStream = java.io.FileOutputStream(partFile, resumeOffset > 0L)
                            savedPathOrUri = finalFile.absolutePath
                        }

                        sock.soTimeout = 0
                        runCatching {
                            sock.receiveBufferSize = 4 * 1024 * 1024
                            sock.sendBufferSize = 4 * 1024 * 1024
                            sock.tcpNoDelay = true
                        }
                        val acceptResp = JSONObject().put("status", "ACCEPTED").put("offset", resumeOffset)
                        writeFrame(dout, crypto.encryptJson(acceptResp))
                        val pm = context.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
                        val recvWake = pm?.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "AeroLAN::FileRecv")?.apply { acquire(30 * 60 * 1000L) }
                        var totalBytes = resumeOffset
                        val rxStartMs = System.currentTimeMillis()
                        var rxLastUiMs = 0L
                        _fileTransfer.value = FileTransferState(
                            active = true,
                            channelId = senderIp,
                            filename = fname,
                            isSending = false,
                            bytesDone = resumeOffset,
                            totalBytes = fsize
                        )
                        try {
                            BufferedOutputStream(outStream, 524_288).use { bos ->
                                while (true) {
                                    if (fileTransferCancelled.get()) throw IllegalStateException("Cancelled by user")
                                    val encChunk = readFrame(din)
                                    if (encChunk.isEmpty()) break
                                    val plainChunk = crypto.decryptBytes(encChunk)
                                    bos.write(plainChunk)
                                    totalBytes += plainChunk.size
                                    val nowMs = System.currentTimeMillis()
                                    if (nowMs - rxLastUiMs >= 250L || (fsize > 0 && totalBytes >= fsize)) {
                                        rxLastUiMs = nowMs
                                        val elapsedSec = maxOf(0.1, (nowMs - rxStartMs) / 1000.0)
                                        val mbps = (totalBytes / (1024.0 * 1024.0)) / elapsedSec
                                        val eta = if (fsize > totalBytes && mbps > 0.01) ((fsize - totalBytes) / (1024.0 * 1024.0) / mbps).toLong() else 0L
                                        _fileTransfer.value = FileTransferState(
                                            active = true,
                                            channelId = senderIp,
                                            filename = fname,
                                            isSending = false,
                                            bytesDone = totalBytes,
                                            totalBytes = fsize,
                                            speedMbps = mbps,
                                            etaSeconds = eta
                                        )
                                    }
                                }
                                bos.flush()
                            }
                        } finally {
                            runCatching { if (recvWake?.isHeld == true) recvWake.release() }
                            _fileTransfer.value = FileTransferState()
                        }
                        if (fsize > 0L && totalBytes < fsize) {
                            val note = if (partFile != null) " (saved .part for resume)" else ""
                            appendMessage(senderIp, ChatMessage(channelId = senderIp, sender = "System", content = "❌ Incomplete file received ($fname): $totalBytes / $fsize bytes$note", isMe = false, msgType = "system"))
                        } else {
                            if (partFile != null && finalFile != null && partFile.exists()) {
                                if (finalFile.exists()) finalFile.delete()
                                partFile.renameTo(finalFile)
                            }
                            val sizeStr = if (totalBytes >= 1024L * 1024L) String.format(Locale.US, "%.1f MB", totalBytes / (1024.0 * 1024.0)) else "${maxOf(1L, totalBytes / 1024L)} KB"
                            appendMessage(
                                senderIp,
                                ChatMessage(
                                    channelId = senderIp,
                                    sender = sName,
                                    content = "📎 Received file: $fname ($sizeStr)",
                                    isMe = false,
                                    msgType = "file",
                                    filePath = savedPathOrUri,
                                    fileSizeBytes = totalBytes
                                )
                            )
                        }
                    }
                }
                "VOICE_MEMO" -> {
                    val sName = msg.optString("sender", "Colleague")
                    val dur = msg.optDouble("duration", 0.0)
                    val b64 = msg.optString("audio_b64", "").ifBlank { msg.optString("audio", "") }
                    if (b64.isNotBlank()) {
                        val bytes = Base64.decode(b64, Base64.DEFAULT)
                        val dir = File(context.filesDir, "received_files").apply { mkdirs() }
                        val out = File(dir, "vn_${System.currentTimeMillis()}.wav").apply { writeBytes(bytes) }
                        appendMessage(
                            senderIp,
                            ChatMessage(
                                channelId = senderIp,
                                sender = sName,
                                content = "🎙️ Voice Note (${String.format(Locale.US, "%.1fs", dur)})",
                                isMe = false,
                                msgType = "voice",
                                filePath = out.absolutePath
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
                    appendMessage(ch, ChatMessage(channelId = ch, sender = sName, content = "🎞️ [GIF: $gifName]", isMe = false, isBroadcast = isBcast))
                    writeFrame(dout, crypto.encryptJson(JSONObject().put("status", "ACK")))
                }
                "VOICE_CALL_OFFER", "VIDEO_CALL_OFFER" -> {
                    val isVid = (mType == "VIDEO_CALL_OFFER")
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
                            isVideo = isVid,
                            peerIp = senderIp,
                            peerName = sName,
                            statusText = if (isVid) "Incoming Video Call from $sName" else "Incoming Voice Call from $sName"
                        )
                        latch.await(35, java.util.concurrent.TimeUnit.SECONDS)
                        pendingCallDecision = null
                        if (accepted) {
                            writeFrame(dout, crypto.encryptJson(JSONObject().put("status", "ACCEPTED")))
                            keepOpen = true
                            activeCallSocket = sock
                            runVoiceCallSession(sock, senderIp, sName, isVid)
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
                    } else if (mode == "request" && !screenRunning.get()) {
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
                                isHosting = true,
                                peerIp = senderIp,
                                peerName = sName,
                                statusText = "$sName wants to view your mobile screen"
                            )
                            latch.await(45, java.util.concurrent.TimeUnit.SECONDS)
                            pendingScreenDecision = null
                        }
                        if (accepted) {
                            val perm = requestMediaProjectionSync()
                            if (perm != null) {
                                val canCtrl = (AeroAccessibilityService.instance != null)
                                writeFrame(dout, crypto.encryptJson(JSONObject().put("status", "ACCEPTED").put("allow_control", canCtrl)))
                                keepOpen = true
                                activeScreenSocket = sock
                                runMobileScreenHostLoop(sock, senderIp, sName, perm.first, perm.second)
                            } else {
                                writeFrame(dout, crypto.encryptJson(JSONObject().put("status", "DECLINED").put("reason", "Screen capture permission denied")))
                                _screenShare.value = ScreenShareState()
                            }
                        } else {
                            writeFrame(dout, crypto.encryptJson(JSONObject().put("status", "DECLINED")))
                            _screenShare.value = ScreenShareState()
                        }
                    } else {
                        writeFrame(dout, crypto.encryptJson(JSONObject().put("status", "DECLINED").put("reason", "Screen session busy")))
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
        if (len == 0) return ByteArray(0)
        if (len < 0 || len > MAX_FRAME_SIZE) throw IllegalStateException("Invalid frame size: $len")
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
        val extra = _settings.value.extraSubnets
        if (extra.isNotBlank()) {
            extra.split(",").map { it.trim() }.filter { it.isNotBlank() }.forEach { targets.add(it) }
        }
        return targets.toList()
    }
}
