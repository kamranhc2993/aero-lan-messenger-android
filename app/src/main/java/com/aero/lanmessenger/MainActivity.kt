package com.aero.lanmessenger

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.EmojiEmotions
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Color(0xFF0284C7),
                    background = Color(0xFF0B1329),
                    surface = Color(0xFF111C38),
                    onBackground = Color(0xFFF8FAFC),
                    onSurface = Color(0xFFF8FAFC)
                )
            ) {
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

    LaunchedEffect(selectedChannel) {
        engine.activeChannelId = selectedChannel?.first
        selectedChannel?.first?.let { engine.clearUnread(it) }
    }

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
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RosterScreen(engine: LanEngine, onOpenChat: (String, String) -> Unit) {
    val localIp by engine.localIp.collectAsState()
    val peers by engine.peers.collectAsState()
    val unread by engine.unreadCounts.collectAsState()

    var showSettings by remember { mutableStateOf(false) }
    var showAddIp by remember { mutableStateOf(false) }
    var showStatusMenu by remember { mutableStateOf(false) }
    var currentStatus by remember { mutableStateOf(engine.status) }
    var searchQuery by remember { mutableStateOf("") }

    Scaffold(
        containerColor = Color(0xFF0B1329),
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            "${engine.username} (${engine.desk})",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFFF8FAFC),
                            maxLines = 2
                        )
                        Text(
                            "IP: $localIp • v${LanEngine.APP_VERSION}",
                            fontSize = 11.sp,
                            color = Color(0xFF94A3B8)
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color(0xFF111C38)),
                actions = {
                    Box {
                        val dotColor = when (currentStatus) {
                            "Busy" -> Color(0xFFEF4444)
                            "Away" -> Color(0xFFF59E0B)
                            else -> Color(0xFF22C55E)
                        }
                        Box(
                            modifier = Modifier
                                .padding(end = 6.dp)
                                .size(28.dp)
                                .clip(CircleShape)
                                .background(Color(0xFF1E293B))
                                .clickable { showStatusMenu = true },
                            contentAlignment = Alignment.Center
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(12.dp)
                                    .clip(CircleShape)
                                    .background(dotColor)
                            )
                        }
                        DropdownMenu(expanded = showStatusMenu, onDismissRequest = { showStatusMenu = false }) {
                            listOf("Available", "Busy", "Away").forEach { st ->
                                DropdownMenuItem(
                                    text = { Text(st) },
                                    onClick = {
                                        currentStatus = st
                                        engine.updateProfile(engine.username, engine.desk, engine.passphrase, st)
                                        showStatusMenu = false
                                    }
                                )
                            }
                        }
                    }
                    IconButton(onClick = { showAddIp = true }) {
                        Icon(Icons.Default.Add, contentDescription = "Add PC IP", tint = Color(0xFF38BDF8))
                    }
                    IconButton(onClick = { showSettings = true }) {
                        Icon(Icons.Default.MoreVert, contentDescription = "Settings", tint = Color(0xFFCBD5E1))
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(12.dp)
        ) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text("Search colleagues or IPs...", fontSize = 13.sp) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp)
            )
            Spacer(Modifier.height(10.dp))

            // All Stations Broadcast Card
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onOpenChat("all", "All Stations (Broadcast)") },
                colors = CardDefaults.cardColors(containerColor = Color(0xFF1E1B4B)),
                shape = RoundedCornerShape(10.dp)
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.Campaign, contentDescription = null, tint = Color(0xFFA78BFA))
                    Spacer(Modifier.width(10.dp))
                    Text("All Stations (Broadcast)", fontWeight = FontWeight.Bold, color = Color.White, modifier = Modifier.weight(1f))
                    val bUnread = unread["all"] ?: 0
                    if (bUnread > 0) {
                        Badge { Text("$bUnread") }
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            val filtered = peers.filter {
                searchQuery.isBlank() ||
                    it.user.contains(searchQuery, ignoreCase = true) ||
                    it.desk.contains(searchQuery, ignoreCase = true) ||
                    it.ip.contains(searchQuery, ignoreCase = true)
            }

            if (filtered.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        "Listening on LAN (UDP ${LanEngine.UDP_PORT} / TCP ${LanEngine.TCP_PORT})...\nEnsure Wi-Fi is on the same office subnet.",
                        color = Color(0xFF94A3B8),
                        fontSize = 13.sp
                    )
                }
            } else {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(filtered, key = { it.ip }) { peer ->
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onOpenChat(peer.ip, "${peer.user} (${peer.desk})") },
                            colors = CardDefaults.cardColors(containerColor = Color(0xFF111C38)),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                val dotCol = if (!peer.isOnline) Color(0xFFEF4444) else when (peer.status) {
                                    "Busy" -> Color(0xFFEF4444)
                                    "Away" -> Color(0xFFF59E0B)
                                    else -> Color(0xFF22C55E)
                                }
                                Box(
                                    modifier = Modifier
                                        .size(12.dp)
                                        .clip(CircleShape)
                                        .background(dotCol)
                                )
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        "${peer.user} · ${peer.desk}" + if (!peer.isOnline) " [Offline]" else "",
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (peer.isOnline) Color(0xFFF8FAFC) else Color(0xFF94A3B8),
                                        fontSize = 14.sp
                                    )
                                    Text("IP: ${peer.ip}", fontSize = 11.sp, color = Color(0xFF64748B))
                                }
                                val cnt = unread[peer.ip] ?: 0
                                if (cnt > 0) {
                                    Badge { Text("$cnt") }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showAddIp) {
        var ipText by remember { mutableStateOf("172.16.12.6") }
        var testStatus by remember { mutableStateOf("") }

        AlertDialog(
            onDismissRequest = { showAddIp = false },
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
                        placeholder = { Text("172.16.12.6, 172.16.12.7") },
                        singleLine = false
                    )
                    if (testStatus.isNotEmpty()) {
                        Text(testStatus, fontSize = 12.sp, color = Color(0xFF38BDF8))
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    testStatus = "Testing TCP 37021..."
                    engine.addManualStationIps(ipText) { res ->
                        testStatus = res
                    }
                }) { Text("Connect") }
            },
            dismissButton = {
                TextButton(onClick = { showAddIp = false }) { Text("Close") }
            }
        )
    }

    if (showSettings) {
        var uName by remember { mutableStateOf(engine.username) }
        var uDesk by remember { mutableStateOf(engine.desk) }
        var uPass by remember { mutableStateOf(engine.passphrase) }

        AlertDialog(
            onDismissRequest = { showSettings = false },
            title = { Text("Station & Security Settings") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = uName, onValueChange = { uName = it }, label = { Text("Your Name") }, singleLine = true)
                    OutlinedTextField(value = uDesk, onValueChange = { uDesk = it }, label = { Text("Department / Desk") }, singleLine = true)
                    OutlinedTextField(value = uPass, onValueChange = { uPass = it }, label = { Text("Branch Secret Passphrase") }, singleLine = true)
                }
            },
            confirmButton = {
                Button(onClick = {
                    engine.updateProfile(uName, uDesk, uPass, currentStatus)
                    showSettings = false
                }) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showSettings = false }) { Text("Cancel") }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(engine: LanEngine, channelId: String, title: String, onBack: () -> Unit) {
    val allMessages by engine.messages.collectAsState()
    val msgs = allMessages[channelId].orEmpty()
    var inputText by remember { mutableStateOf("") }
    var showEmojis by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val timeFmt = remember { SimpleDateFormat("hh:mm a", Locale.getDefault()) }

    LaunchedEffect(msgs.size) {
        if (msgs.isNotEmpty()) {
            listState.animateScrollToItem(msgs.size - 1)
        }
    }

    Scaffold(
        containerColor = Color(0xFF0B1329),
        topBar = {
            TopAppBar(
                title = { Text(title, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color(0xFF111C38))
            )
        }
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
                    .padding(horizontal = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(vertical = 10.dp)
            ) {
                items(msgs, key = { it.id }) { m ->
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = if (m.isMe) Alignment.End else Alignment.Start
                    ) {
                        Surface(
                            color = if (m.isMe) Color(0xFF0C4A6E) else Color(0xFF1E293B),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.widthIn(max = 300.dp)
                        ) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Text(
                                    "${if (m.isMe) "Me" else m.sender} • ${timeFmt.format(Date(m.timestampMs))}",
                                    fontSize = 11.sp,
                                    color = if (m.isMe) Color(0xFF38BDF8) else Color(0xFFFBBF24),
                                    fontWeight = FontWeight.Bold
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(m.content, fontSize = 15.sp, color = Color(0xFFF8FAFC), lineHeight = 22.sp)
                            }
                        }
                    }
                }
            }

            if (showEmojis) {
                val emojis = listOf("😀", "😂", "😊", "😍", "🤔", "🫡", "👍", "👏", "🙏", "❤️", "🔥", "🎉", "✅", "❌", "☕", "🚀")
                LazyRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF111C38))
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(emojis) { em ->
                        Text(
                            text = em,
                            fontSize = 24.sp,
                            modifier = Modifier
                                .clickable { inputText += em }
                                .padding(4.dp)
                        )
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF111C38))
                    .padding(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = { showEmojis = !showEmojis }) {
                    Icon(Icons.Default.EmojiEmotions, contentDescription = "Emojis", tint = Color(0xFFFBBF24))
                }
                OutlinedTextField(
                    value = inputText,
                    onValueChange = { inputText = it },
                    placeholder = { Text("Type encrypted message...", fontSize = 14.sp) },
                    modifier = Modifier.weight(1f),
                    maxLines = 4,
                    shape = RoundedCornerShape(20.dp)
                )
                Spacer(Modifier.width(6.dp))
                IconButton(
                    onClick = {
                        if (inputText.isNotBlank()) {
                            engine.sendChatMessage(channelId, inputText)
                            inputText = ""
                        }
                    },
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF0284C7))
                ) {
                    Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send", tint = Color.White)
                }
            }
        }
    }
}
