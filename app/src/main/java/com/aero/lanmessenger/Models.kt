package com.aero.lanmessenger

import android.graphics.Bitmap
import java.util.UUID

data class PeerStation(
    val ip: String,
    val user: String,
    val desk: String,
    val status: String = "Available",
    val version: String = "1.6.2",
    val lastSeenMs: Long = System.currentTimeMillis(),
    val isOnline: Boolean = true
)

data class ChatMessage(
    val id: String = UUID.randomUUID().toString(),
    val channelId: String,
    val sender: String,
    val content: String,
    val timestampMs: Long = System.currentTimeMillis(),
    val isMe: Boolean,
    val isBroadcast: Boolean = false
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
    val autoReconnect: Boolean = true
)

data class VoiceCallState(
    val active: Boolean = false,
    val incoming: Boolean = false,
    val peerIp: String = "",
    val peerName: String = "",
    val statusText: String = "",
    val muted: Boolean = false,
    val speakerOn: Boolean = true
)

data class ScreenShareState(
    val active: Boolean = false,
    val incomingOffer: Boolean = false,
    val peerIp: String = "",
    val peerName: String = "",
    val allowControl: Boolean = false,
    val frame: Bitmap? = null,
    val statusText: String = ""
)
