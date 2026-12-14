package com.aero.lanmessenger

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.EmojiEmotions
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {

    private lateinit var engine: LanEngine

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        engine = LanEngine(applicationContext)
        engine.start()

        setContent {
            val settings by engine.settings.collectAsState()
            val colors = if (settings.darkTheme) {
                darkColorScheme(
                    primary = Color(0xFF0284C7),
                    background = Color(0xFF0B1329),
                    surface = Color(0xFF111C38),
                    onBackground = Color(0xFFF8FAFC),
                    onSurface = Color(0xFFF8FAFC)
                )
            } else {
                lightColorScheme(
                    primary = Color(0xFF0284C7),
                    background = Color(0xFFF1F5F9),
                    surface = Color(0xFFFFFFFF),
                    onBackground = Color(0xFF0F172A),
                    onSurface = Color(0xFF0F172A)
                )
            }
            MaterialTheme(colorScheme = colors) {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    AeroMessengerApp(engine)
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        engine.stop()
    }
}

@Composable
fun AeroMessengerApp(engine: LanEngine) {
    var selectedChannel by remember { mutableStateOf<Pair<String, String>?>(null) }
    val voiceCall by engine.voiceCall.collectAsState()
    val screenShare by engine.screenShare.collectAsState()

    LaunchedEffect(selectedChannel) {
        engine.activeChannelId = selectedChannel?.first
        selectedChannel?.first?.let { engine.clearUnread(it) }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        if (selectedChannel == null) {
            RosterScreen(
                engine = engine,
                onOpenChat = { channelId, title ->
                    selectedChannel = channelId to title
                }
            )
        } else {
            BackHandler { selectedChannel = null }
            ChatScreen(
                engine = engine,
                channelId = selectedChannel!!.first,
                title = selectedChannel!!.second,
                onBack = { selectedChannel = null }
            )
        }

        if (voiceCall.active) {
            VoiceCallOverlay(engine = engine, state = voiceCall)
        }

        if (screenShare.active) {
            ScreenShareOverlay(engine = engine, state = screenShare)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RosterScreen(engine: LanEngine, onOpenChat: (String, String) -> Unit) {
    val peers by engine.peers.collectAsState()
    val localIp by engine.localIp.collectAsState()
    val unread by engine.unreadCounts.collectAsState()
    val settings by engine.settings.collectAsState()
    var search by remember { mutableStateOf("") }
    var showSettings by remember { mutableStateOf(false) }
    var showAddIpDialog by remember { mutableStateOf(false) }

    val filtered = remember(peers, search) {
        if (search.isBlank()) peers
        else peers.filter {
            it.user.contains(search, ignoreCase = true) ||
                it.desk.contains(search, ignoreCase = true) ||
                it.ip.contains(search, ignoreCase = true)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("${settings.username} (${settings.desk})", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                        Text("IP: $localIp • v${LanEngine.APP_VERSION}", fontSize = 11.sp, color = Color(0xFF94A3B8))
                    }
                },
                actions = {
                    IconButton(onClick = { showAddIpDialog = true }) {
                        Icon(Icons.Default.Add, contentDescription = "Add PC IP")
                    }
                    IconButton(onClick = { showSettings = true }) {
                        Icon(Icons.Default.Settings, contentDescription = "Settings")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface)
            )
        },
        containerColor = MaterialTheme.colorScheme.background
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(12.dp)
        ) {
            OutlinedTextField(
                value = search,
                onValueChange = { search = it },
                placeholder = { Text("Search colleagues or IPs...", fontSize = 13.sp) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp)
            )
            Spacer(Modifier.height(10.dp))

            val allUnread = unread["all"] ?: 0
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0xFF1E3A8A))
                    .clickable { onOpenChat("all", "All Stations (Broadcast)") }
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.Campaign, contentDescription = null, tint = Color(0xFF38BDF8))
                Spacer(Modifier.width(10.dp))
                Text("All Stations (Broadcast)", fontWeight = FontWeight.Bold, color = Color.White, modifier = Modifier.weight(1f))
                if (allUnread > 0) {
                    Badge { Text("$allUnread") }
                }
            }

            Spacer(Modifier.height(12.dp))
            Text("STATIONS (${filtered.count { it.isOnline }} online)", fontSize = 11.sp, color = Color(0xFF94A3B8), fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(6.dp))

            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(filtered, key = { it.ip }) { peer ->
                    val count = unread[peer.ip] ?: 0
                    val dotColor = when {
                        !peer.isOnline -> Color(0xFFEF4444)
                        peer.status == "Busy" -> Color(0xFFEF4444)
                        peer.status == "Away" -> Color(0xFFF59E0B)
                        else -> Color(0xFF22C55E)
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.surface)
                            .clickable { onOpenChat(peer.ip, "${peer.user} • ${peer.desk}") }
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(11.dp)
                                .clip(CircleShape)
                                .background(dotColor)
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "${peer.user} • ${peer.desk}",
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 14.sp
                            )
                            Text(
                                text = "${peer.ip} • ${if (peer.isOnline) peer.status else "Offline"} • v${peer.version}",
                                fontSize = 11.sp,
                                color = Color(0xFF94A3B8)
                            )
                        }
                        if (count > 0) {
                            Badge { Text("$count") }
                        }
                    }
                }
            }
        }
    }

    if (showSettings) {
        SettingsDialog(
            engine = engine,
            current = settings,
            onDismiss = { showSettings = false }
        )
    }

    if (showAddIpDialog) {
        AddManualIpDialog(
            engine = engine,
            onDismiss = { showAddIpDialog = false }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(engine: LanEngine, channelId: String, title: String, onBack: () -> Unit) {
    val context = LocalContext.current
    val allMessages by engine.messages.collectAsState()
    val messages = allMessages[channelId].orEmpty()
    var draft by remember { mutableStateOf("") }
    var showEmojis by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val isDirectPeer = channelId != "all"

    val micPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted && isDirectPeer) {
            engine.startVoiceCall(channelId, title)
        }
    }

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.size - 1)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                title = {
                    Text(title, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                },
                actions = {
                    if (isDirectPeer) {
                        IconButton(onClick = {
                            val hasMic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                            if (hasMic) {
                                engine.startVoiceCall(channelId, title)
                            } else {
                                micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            }
                        }) {
                            Icon(Icons.Default.Call, contentDescription = "Voice Call", tint = Color(0xFF22C55E))
                        }
                        IconButton(onClick = { engine.requestScreenShare(channelId, title) }) {
                            Icon(Icons.Default.Tv, contentDescription = "View Screen", tint = Color(0xFF38BDF8))
                        }
                    }
                    IconButton(onClick = { engine.clearChannelHistory(channelId) }) {
                        Icon(Icons.Default.Delete, contentDescription = "Clear History")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface)
            )
        },
        containerColor = MaterialTheme.colorScheme.background
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(messages, key = { it.id }) { m ->
                    val timeStr = SimpleDateFormat("hh:mm a", Locale.getDefault()).format(Date(m.timestampMs))
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = if (m.isMe) Alignment.End else Alignment.Start
                    ) {
                        Text(
                            text = "${if (m.isMe) "Me" else m.sender} • $timeStr",
                            fontSize = 11.sp,
                            color = if (m.isMe) Color(0xFF38BDF8) else Color(0xFFFBBF24)
                        )
                        Spacer(Modifier.height(2.dp))
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (m.isMe) Color(0xFF0369A1) else MaterialTheme.colorScheme.surface)
                                .padding(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            Text(m.content, fontSize = 14.sp, color = if (m.isMe) Color.White else MaterialTheme.colorScheme.onSurface)
                        }
                    }
                }
            }

            if (showEmojis) {
                val quickEmojis = listOf("👍", "👌", "🎉", "😂", "❤️", "🙏", "🔥", "✅", "👏", "😊", "🚀", "☕")
                LazyRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surface)
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(quickEmojis) { emo ->
                        Text(
                            text = emo,
                            fontSize = 22.sp,
                            modifier = Modifier
                                .clickable { draft += emo }
                                .padding(4.dp)
                        )
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = { showEmojis = !showEmojis }) {
                    Icon(Icons.Default.EmojiEmotions, contentDescription = "Emojis", tint = Color(0xFFFBBF24))
                }
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    placeholder = { Text("Type message...", fontSize = 14.sp) },
                    modifier = Modifier.weight(1f),
                    maxLines = 4,
                    shape = RoundedCornerShape(10.dp)
                )
                Spacer(Modifier.width(6.dp))
                IconButton(
                    onClick = {
                        engine.sendChatMessage(channelId, draft)
                        draft = ""
                    }
                ) {
                    Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send", tint = Color(0xFF38BDF8))
                }
            }
        }
    }
}

@Composable
fun VoiceCallOverlay(engine: LanEngine, state: VoiceCallState) {
    val context = LocalContext.current
    val micPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) engine.acceptIncomingCall() else engine.declineIncomingCall()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xDD020617)),
        contentAlignment = Alignment.Center
    ) {
        Card(
            colors = CardDefaults.cardColors(containerColor = Color(0xFF0F172A)),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp)
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text("🎙️ Voice Call", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Color(0xFF38BDF8))
                Spacer(Modifier.height(8.dp))
                Text(state.peerName, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color.White)
                Spacer(Modifier.height(4.dp))
                Text(state.statusText, fontSize = 13.sp, color = Color(0xFF94A3B8))
                Spacer(Modifier.height(24.dp))

                if (state.incoming) {
                    Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                        Button(
                            onClick = { engine.declineIncomingCall() },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFDC2626))
                        ) {
                            Icon(Icons.Default.CallEnd, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text("Decline")
                        }
                        Button(
                            onClick = {
                                val hasMic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                                if (hasMic) engine.acceptIncomingCall()
                                else micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF16A34A))
                        ) {
                            Icon(Icons.Default.Call, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text("Accept")
                        }
                    }
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        FilledTonalIconButton(onClick = { engine.toggleMute() }) {
                            Icon(
                                if (state.muted) Icons.Default.MicOff else Icons.Default.Mic,
                                contentDescription = "Mute",
                                tint = if (state.muted) Color(0xFFEF4444) else Color.White
                            )
                        }
                        FilledTonalIconButton(onClick = { engine.toggleSpeaker() }) {
                            Icon(
                                Icons.Default.VolumeUp,
                                contentDescription = "Speaker",
                                tint = if (state.speakerOn) Color(0xFF38BDF8) else Color(0xFF94A3B8)
                            )
                        }
                        Button(
                            onClick = { engine.endVoiceCall() },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFDC2626))
                        ) {
                            Icon(Icons.Default.CallEnd, contentDescription = "Hang up")
                            Spacer(Modifier.width(6.dp))
                            Text("End")
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ScreenShareOverlay(engine: LanEngine, state: ScreenShareState) {
    if (state.incomingOffer) {
        AlertDialog(
            onDismissRequest = { engine.declineIncomingScreenShare() },
            title = { Text("📺 Incoming Screen Share") },
            text = { Text("${state.peerName} (${state.peerIp}) wants to share their screen with you.") },
            confirmButton = {
                Button(onClick = { engine.acceptIncomingScreenShare() }) { Text("Accept") }
            },
            dismissButton = {
                TextButton(onClick = { engine.declineIncomingScreenShare() }) { Text("Decline") }
            }
        )
        return
    }

    Dialog(
        onDismissRequest = { engine.endScreenShare() },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        var boxSize by remember { mutableStateOf(IntSize(1, 1)) }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xFF020617))
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF0F172A))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("📺 ${state.peerName}", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    Text(state.statusText, color = if (state.allowControl) Color(0xFF4ADE80) else Color(0xFF94A3B8), fontSize = 11.sp)
                }
                IconButton(onClick = { engine.endScreenShare() }) {
                    Icon(Icons.Default.Close, contentDescription = "Close", tint = Color(0xFFEF4444))
                }
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .onSizeChanged { boxSize = it }
                    .pointerInput(state.allowControl, boxSize) {
                        if (state.allowControl) {
                            detectTapGestures { offset ->
                                val nx = (offset.x / boxSize.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                                val ny = (offset.y / boxSize.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                                engine.sendRemoteTouch("mouse_down", nx, ny, "left")
                                engine.sendRemoteTouch("mouse_up", nx, ny, "left")
                            }
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                val bmp = state.frame
                if (bmp != null) {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = "Shared Screen",
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Fit
                    )
                } else {
                    Text(state.statusText.ifBlank { "Waiting for screen frames..." }, color = Color(0xFF94A3B8))
                }
            }
        }
    }
}

@Composable
fun SettingsDialog(engine: LanEngine, current: AppSettings, onDismiss: () -> Unit) {
    var user by remember { mutableStateOf(current.username) }
    var desk by remember { mutableStateOf(current.desk) }
    var pass by remember { mutableStateOf(current.passphrase) }
    var status by remember { mutableStateOf(current.status) }
    var darkTheme by remember { mutableStateOf(current.darkTheme) }
    var soundAlerts by remember { mutableStateOf(current.soundAlerts) }
    var speakerDefault by remember { mutableStateOf(current.speakerphoneByDefault) }
    var autoScreen by remember { mutableStateOf(current.autoAcceptScreenShare) }
    var autoReconnect by remember { mutableStateOf(current.autoReconnect) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Settings") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(value = user, onValueChange = { user = it }, label = { Text("Display Name") }, singleLine = true)
                OutlinedTextField(value = desk, onValueChange = { desk = it }, label = { Text("Desk / Device") }, singleLine = true)
                OutlinedTextField(value = pass, onValueChange = { pass = it }, label = { Text("Workspace Passphrase") }, singleLine = true)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("Available", "Busy", "Away").forEach { st ->
                        FilterChip(
                            selected = status == st,
                            onClick = { status = st },
                            label = { Text(st, fontSize = 12.sp) }
                        )
                    }
                }
                HorizontalDivider()
                SettingToggle("Dark Theme", darkTheme) { darkTheme = it }
                SettingToggle("Sound Alerts", soundAlerts) { soundAlerts = it }
                SettingToggle("Speakerphone by Default", speakerDefault) { speakerDefault = it }
                SettingToggle("Auto-Accept Screen Share", autoScreen) { autoScreen = it }
                SettingToggle("Auto-Reconnect on Network Change", autoReconnect) { autoReconnect = it }
                OutlinedButton(
                    onClick = { engine.restartNetwork() },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Reconnect Network Sockets")
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                engine.updateSettings(
                    AppSettings(
                        username = user,
                        desk = desk,
                        passphrase = pass,
                        status = status,
                        darkTheme = darkTheme,
                        soundAlerts = soundAlerts,
                        speakerphoneByDefault = speakerDefault,
                        autoAcceptScreenShare = autoScreen,
                        autoReconnect = autoReconnect
                    )
                )
                onDismiss()
            }) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
private fun SettingToggle(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, modifier = Modifier.weight(1f), fontSize = 13.sp)
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
fun AddManualIpDialog(engine: LanEngine, onDismiss: () -> Unit) {
    var ipText by remember { mutableStateOf("") }
    var statusMsg by remember { mutableStateOf<String?>(null) }
    var checking by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add PC IP (Cross-Subnet)") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Enter one or more Windows PC IPs (comma-separated) when Wi-Fi is on a different subnet:",
                    fontSize = 12.sp,
                    color = Color(0xFF94A3B8)
                )
                OutlinedTextField(
                    value = ipText,
                    onValueChange = { ipText = it },
                    label = { Text("Station IP(s)") },
                    placeholder = { Text("e.g. 172.16.12.6") },
                    singleLine = true
                )
                if (checking) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                statusMsg?.let {
                    Text(it, fontSize = 12.sp, color = Color(0xFF38BDF8))
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !checking,
                onClick = {
                    checking = true
                    statusMsg = null
                    engine.addManualStationIps(ipText) { res ->
                        checking = false
                        statusMsg = res
                    }
                }
            ) {
                Text("Connect")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
}
