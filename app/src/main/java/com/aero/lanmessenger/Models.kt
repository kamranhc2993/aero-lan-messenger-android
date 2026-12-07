package com.aero.lanmessenger

import java.util.UUID

data class PeerStation(
    val ip: String,
    val user: String,
    val desk: String,
    val status: String = "Available",
    val version: String = "1.5.6",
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
