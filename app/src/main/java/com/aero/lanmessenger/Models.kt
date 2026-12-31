package com.aero.lanmessenger

import android.graphics.Bitmap
import java.util.UUID

data class PeerStation(
    val ip: String,
    val user: String,
    val desk: String,
    val status: String = "Available",
    val version: String = "1.7.0",
    val lastSeenMs: Long = System.currentTimeMillis(),
    val isOnline: Boolean = true
)

data class GroupChannel(
    val id: String,
    val name: String,
    val members: List<String>,
    val creatorIp: String = "",
    val creatorName: String = "",
    val pinnedMsgId: String? = null,
    val pinnedText: String? = null,
    val pinnedSender: String? = null
)

data class ChatMessage(
    val id: String = UUID.randomUUID().toString(),
    val channelId: String,
    val sender: String,
    val content: String,
    val timestampMs: Long = System.currentTimeMillis(),
    val isMe: Boolean,
    val isBroadcast: Boolean = false,
    val msgType: String = "text", // "text", "file", "voice"
    val filePath: String? = null,
    val fileSizeBytes: Long = 0L,
    val isRead: Boolean = false,
    val replyToSender: String? = null,
    val replyToText: String? = null,
    val reactions: Map<String, List<String>> = emptyMap(),
    val isEdited: Boolean = false,
    val isPriority: Boolean = false,
    val confirmedBy: List<String> = emptyList(),
    val selfConfirmed: Boolean = false
)

data class AppSettings(
    val username: String = android.os.Build.MODEL ?: "Android User",
    val desk: String = "Mobile Station",
    val passphrase: String = "AeroNetworkSecret",
    val status: String = "Available",
    val darkTheme: Boolean = true,
    val soundAlerts: Boolean = true,
    val speakerphoneByDefault: Boolean = true,
    val autoAcceptScreenShare: Boolean = false,
    val autoAcceptFiles: Boolean = false,
    val autoReconnect: Boolean = true,
    val showBackgroundNotification: Boolean = false,
    val dndEnabled: Boolean = false,
    val extraSubnets: String = "",
    val licenseKey: String = "",
    val licenseTier: String = "Free / Trial",
    val isDelegatedLicense: Boolean = false,
    val updateUrl: String = "http://172.16.12.6:37022/android_version.json",
    val avatarColorHex: Long = 0xFF16A34A
)

data class UpdateState(
    val checking: Boolean = false,
    val availableVersion: String? = null,
    val releaseNotes: String = "",
    val downloadUrl: String = "",
    val downloading: Boolean = false,
    val progress: Int = 0,
    val statusText: String = ""
)

data class VoiceCallState(
    val active: Boolean = false,
    val incoming: Boolean = false,
    val isVideo: Boolean = false,
    val peerIp: String = "",
    val peerName: String = "",
    val statusText: String = "",
    val muted: Boolean = false,
    val speakerOn: Boolean = true,
    val useFrontCamera: Boolean = true,
    val videoPaused: Boolean = false,
    val videoQuality: String = "HD", // "LOW" (360p), "STD" (480p), "HD" (720p)
    val remoteVideoFrame: Bitmap? = null,
    val localVideoFrame: Bitmap? = null
)

data class ScreenShareState(
    val active: Boolean = false,
    val incomingOffer: Boolean = false,
    val isHosting: Boolean = false,
    val peerIp: String = "",
    val peerName: String = "",
    val allowControl: Boolean = false,
    val frame: Bitmap? = null,
    val statusText: String = ""
)

data class IncomingFileOfferState(
    val active: Boolean = false,
    val senderIp: String = "",
    val senderName: String = "",
    val filename: String = "",
    val filesize: Long = 0L
)

data class GroupInviteState(
    val active: Boolean = false,
    val groupId: String = "",
    val groupName: String = "",
    val creator: String = "",
    val members: List<String> = emptyList()
)

data class FileTransferState(
    val active: Boolean = false,
    val channelId: String = "",
    val filename: String = "",
    val isSending: Boolean = true,
    val bytesDone: Long = 0L,
    val totalBytes: Long = 0L,
    val speedMbps: Double = 0.0,
    val etaSeconds: Long = 0L,
    val error: String? = null,
    val retryUriString: String? = null
)
