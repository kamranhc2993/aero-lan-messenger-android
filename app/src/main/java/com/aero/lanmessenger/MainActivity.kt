package com.aero.lanmessenger

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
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
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.Chat
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.EmojiEmotions
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.GroupAdd
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.VideocamOff
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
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
import androidx.core.content.FileProvider
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {

    private lateinit var engine: LanEngine
    private val initialChannelState = mutableStateOf<Pair<String, String>?>(null)
    private var mediaProjectionCallback: ((Int, Intent?) -> Unit)? = null
    private lateinit var mediaProjectionLauncher: ActivityResultLauncher<Intent>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        mediaProjectionLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
            val cb = mediaProjectionCallback
            mediaProjectionCallback = null
            cb?.invoke(res.resultCode, res.data)
        }
        engine = AeroLanService.getEngine(applicationContext)
        if (engine.settings.value.showBackgroundNotification) {
            AeroLanService.ensureStarted(applicationContext)
        } else {
            engine.start()
        }
        engine.onRequestMediaProjection = { cb ->
            runOnUiThread {
                mediaProjectionCallback = cb
                val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                mediaProjectionLauncher.launch(mpm.createScreenCaptureIntent())
            }
        }
        handleIntentChannel(intent)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 101)
            }
        }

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
                    AeroMessengerApp(engine, initialChannelState)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntentChannel(intent)
    }

    private fun handleIntentChannel(intent: Intent?) {
        val ch = intent?.getStringExtra(AeroLanService.EXTRA_CHANNEL_ID) ?: return
        val title = intent.getStringExtra(AeroLanService.EXTRA_CHANNEL_TITLE) ?: ch
        initialChannelState.value = ch to title
    }
}

@Composable
fun AeroMessengerApp(engine: LanEngine, externalChannel: MutableState<Pair<String, String>?>) {
    var selectedChannel by remember { mutableStateOf<Pair<String, String>?>(null) }
    val voiceCall by engine.voiceCall.collectAsState()
    val screenShare by engine.screenShare.collectAsState()
    val incomingFile by engine.incomingFileOffer.collectAsState()
    val incomingGroupInvite by engine.incomingGroupInvite.collectAsState()
    val folderPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri != null) {
            engine.acceptIncomingFileOffer(treeUri)
        } else if (engine.incomingFileOffer.value.active) {
            engine.declineIncomingFileOffer()
        }
    }

    LaunchedEffect(externalChannel.value) {
        externalChannel.value?.let {
            selectedChannel = it
            externalChannel.value = null
        }
    }

    LaunchedEffect(selectedChannel) {
        engine.activeChannelId = selectedChannel?.first
        selectedChannel?.first?.let { engine.clearUnread(it) }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        if (selectedChannel == null) {
            HomeTabsScreen(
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

        if (incomingGroupInvite.active) {
            AlertDialog(
                onDismissRequest = { engine.declineGroupInvite() },
                title = { Text("👥 Group Invitation") },
                text = {
                    Text(
                        "${incomingGroupInvite.creator} invited you to join group \"${incomingGroupInvite.groupName}\".\n\nAccept invitation?",
                        fontSize = 14.sp
                    )
                },
                confirmButton = {
                    Button(onClick = { engine.acceptGroupInvite() }) { Text("Accept") }
                },
                dismissButton = {
                    TextButton(onClick = { engine.declineGroupInvite() }) { Text("Decline") }
                }
            )
        }

        if (incomingFile.active) {
            val fsize = incomingFile.filesize
            val sizeStr = when {
                fsize >= 1024L * 1024L * 1024L -> String.format(Locale.US, "%.2f GB", fsize / (1024.0 * 1024.0 * 1024.0))
                fsize >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", fsize / (1024.0 * 1024.0))
                fsize > 0L -> "${maxOf(1L, fsize / 1024L)} KB"
                else -> "Unknown size"
            }
            AlertDialog(
                onDismissRequest = { engine.declineIncomingFileOffer() },
                title = { Text("📥 Incoming File") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("${incomingFile.senderName} wants to send you:")
                        Text("${incomingFile.filename} ($sizeStr)", fontWeight = FontWeight.Bold)
                        Text("Choose where to save this file, or tap Save to Downloads.", fontSize = 12.sp, color = Color(0xFF94A3B8))
                        OutlinedButton(
                            onClick = { folderPickerLauncher.launch(null) },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("📁 Choose Folder...") }
                    }
                },
                confirmButton = {
                    Button(onClick = { engine.acceptIncomingFileOffer(null) }) { Text("Save to Downloads") }
                },
                dismissButton = {
                    TextButton(onClick = { engine.declineIncomingFileOffer() }) { Text("Decline") }
                }
            )
        }
    }
}

@Composable
fun HomeTabsScreen(engine: LanEngine, onOpenChat: (String, String) -> Unit) {
    var selectedTab by remember { mutableIntStateOf(0) } // 0=Chats, 1=Users, 2=Settings, 3=You
    val settings by engine.settings.collectAsState()
    val initials = settings.username.trim().split(" ").filter { it.isNotEmpty() }.take(2)
        .joinToString("") { it.first().uppercaseChar().toString() }.ifEmpty { "AU" }

    Scaffold(
        bottomBar = {
            NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = { Icon(Icons.Default.Chat, contentDescription = "Chats") },
                    label = { Text("Chats", fontSize = 11.sp) }
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = { Icon(Icons.Default.People, contentDescription = "Users") },
                    label = { Text("Users", fontSize = 11.sp) }
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    icon = { Icon(Icons.Default.Settings, contentDescription = "Settings") },
                    label = { Text("Settings", fontSize = 11.sp) }
                )
                NavigationBarItem(
                    selected = selectedTab == 3,
                    onClick = { selectedTab = 3 },
                    icon = {
                        Box(
                            modifier = Modifier
                                .size(24.dp)
                                .clip(CircleShape)
                                .background(Color(settings.avatarColorHex)),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(initials, color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        }
                    },
                    label = { Text("You", fontSize = 11.sp) }
                )
            }
        }
    ) { innerPadding ->
        Box(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
            when (selectedTab) {
                0 -> RosterScreen(engine = engine, onOpenChat = onOpenChat, showOnlyOnline = false)
                1 -> RosterScreen(engine = engine, onOpenChat = onOpenChat, showOnlyOnline = true)
                2 -> SettingsTabScreen(engine = engine, current = settings)
                3 -> YouProfileTabScreen(engine = engine, current = settings)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RosterScreen(engine: LanEngine, onOpenChat: (String, String) -> Unit, showOnlyOnline: Boolean = false) {
    val peers by engine.peers.collectAsState()
    val groups by engine.groups.collectAsState()
    val localIp by engine.localIp.collectAsState()
    val unread by engine.unreadCounts.collectAsState()
    val settings by engine.settings.collectAsState()
    var search by remember { mutableStateOf("") }
    var showSettings by remember { mutableStateOf(false) }
    var showAddIpDialog by remember { mutableStateOf(false) }
    var showCreateGroup by remember { mutableStateOf(false) }
    var showMyQrDialog by remember { mutableStateOf(false) }
    var qrResultMsg by remember { mutableStateOf<String?>(null) }

    val qrLauncher = rememberLauncherForActivityResult(ScanContract()) { res ->
        res.contents?.let { raw ->
            qrResultMsg = engine.applyQrConfig(raw)
        }
    }

    val filtered = remember(peers, search, showOnlyOnline) {
        val base = if (showOnlyOnline) peers.filter { it.isOnline } else peers
        if (search.isBlank()) base
        else base.filter {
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
                        Text(
                            "${truncateLabel(settings.username, 10)} (${truncateLabel(settings.desk, 8)})",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1
                        )
                        Text("v${LanEngine.APP_VERSION} • ${settings.licenseTier}", fontSize = 10.sp, color = Color(0xFF94A3B8))
                    }
                },
                actions = {
                    IconButton(onClick = { showAddIpDialog = true }) {
                        Icon(Icons.Default.Add, contentDescription = "Add PC IP")
                    }
                    var showQrMenu by remember { mutableStateOf(false) }
                    Box {
                        IconButton(onClick = { showQrMenu = true }) {
                            Icon(Icons.Default.QrCodeScanner, contentDescription = "QR Setup")
                        }
                        DropdownMenu(expanded = showQrMenu, onDismissRequest = { showQrMenu = false }) {
                            DropdownMenuItem(
                                text = { Text("📷 Scan QR Code") },
                                onClick = {
                                    showQrMenu = false
                                    val opts = ScanOptions().apply {
                                        setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                                        setPrompt("Scan Aero QR Code")
                                        setBeepEnabled(false)
                                    }
                                    qrLauncher.launch(opts)
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("📱 Show My QR Code") },
                                onClick = {
                                    showQrMenu = false
                                    showMyQrDialog = true
                                }
                            )
                        }
                    }
                    var showGlobalSearch by remember { mutableStateOf(false) }
                    var globalQuery by remember { mutableStateOf("") }
                    IconButton(onClick = { showGlobalSearch = true }) {
                        Icon(Icons.Default.Search, contentDescription = "Global Search")
                    }
                    if (showGlobalSearch) {
                        val allMsgsMap by engine.messages.collectAsState()
                        val matches = remember(globalQuery, allMsgsMap) {
                            val q = globalQuery.trim().lowercase()
                            if (q.isEmpty()) emptyList()
                            else allMsgsMap.entries.flatMap { (ch, list) ->
                                list.filter { it.content.lowercase().contains(q) || it.sender.lowercase().contains(q) }
                                    .map { ch to it }
                            }.take(60)
                        }
                        AlertDialog(
                            onDismissRequest = { showGlobalSearch = false },
                            title = { Text("Global Search") },
                            text = {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedTextField(
                                        value = globalQuery,
                                        onValueChange = { globalQuery = it },
                                        placeholder = { Text("Search all chats & files...") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    LazyColumn(modifier = Modifier.heightIn(max = 260.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        items(matches) { (ch, msg) ->
                                            val chLabel = if (ch == "all") "All Stations" else groups.firstOrNull { it.id == ch }?.name ?: peers.firstOrNull { it.ip == ch }?.user ?: ch
                                            Column(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clip(RoundedCornerShape(8.dp))
                                                    .background(Color(0xFF0F172A))
                                                    .clickable {
                                                        showGlobalSearch = false
                                                        onOpenChat(ch, chLabel)
                                                    }
                                                    .padding(8.dp)
                                            ) {
                                                Text("[$chLabel] ${msg.sender}", fontSize = 11.sp, color = Color(0xFF38BDF8), fontWeight = FontWeight.Bold)
                                                Text(msg.content.take(90), fontSize = 12.sp, color = Color.White, maxLines = 2)
                                            }
                                        }
                                    }
                                }
                            },
                            confirmButton = { TextButton(onClick = { showGlobalSearch = false }) { Text("Close") } }
                        )
                    }
                    IconButton(onClick = { showCreateGroup = true }) {
                        Icon(Icons.Default.GroupAdd, contentDescription = "Create Group")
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

            if (groups.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Text("GROUPS (${groups.size})", fontSize = 11.sp, color = Color(0xFF94A3B8), fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(4.dp))
                groups.forEach { g ->
                    val gUnread = unread[g.id] ?: 0
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 3.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.surface)
                            .clickable { onOpenChat(g.id, "👥 ${g.name}") }
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("👥 ${g.name}", fontWeight = FontWeight.SemiBold, fontSize = 14.sp, modifier = Modifier.weight(1f))
                        if (gUnread > 0) Badge { Text("$gUnread") }
                    }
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
                    var peerDetailsOpen by remember(peer.ip) { mutableStateOf(false) }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.surface)
                            .clickable {
                                onOpenChat(
                                    peer.ip,
                                    "${truncateLabel(peer.user, 10)} • ${truncateLabel(peer.desk, 8)}"
                                )
                            }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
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
                                text = "${truncateLabel(peer.user, 10)} • ${truncateLabel(peer.desk, 8)}",
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 14.sp,
                                maxLines = 1
                            )
                            Text(
                                text = "${if (peer.isOnline) peer.status else "Offline"} • v${peer.version}",
                                fontSize = 11.sp,
                                color = Color(0xFF94A3B8),
                                maxLines = 1
                            )
                        }
                        if (count > 0) {
                            Badge { Text("$count") }
                            Spacer(Modifier.width(4.dp))
                        }
                        IconButton(
                            onClick = { peerDetailsOpen = true },
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(
                                Icons.Default.MoreVert,
                                contentDescription = "Peer Details",
                                tint = Color(0xFF94A3B8),
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                    if (peerDetailsOpen) {
                        AlertDialog(
                            onDismissRequest = { peerDetailsOpen = false },
                            title = { Text("Station Details") },
                            text = {
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text("Name: ${peer.user}", fontSize = 13.sp)
                                    Text("Desk / Station: ${peer.desk}", fontSize = 13.sp)
                                    Text("IP Address: ${peer.ip}", fontSize = 13.sp)
                                    Text("Status: ${if (peer.isOnline) peer.status else "Offline"}", fontSize = 13.sp)
                                    Text("App Version: v${peer.version}", fontSize = 13.sp)
                                }
                            },
                            confirmButton = {
                                TextButton(onClick = { peerDetailsOpen = false }) { Text("Close") }
                            }
                        )
                    }
                }
            }
        }
    }

    if (showSettings) {
        SettingsDialog(engine = engine, current = settings, onDismiss = { showSettings = false })
    }

    if (showAddIpDialog) {
        AddManualIpDialog(engine = engine, onDismiss = { showAddIpDialog = false })
    }

    if (showCreateGroup) {
        CreateGroupDialog(engine = engine, peers = peers, onDismiss = { showCreateGroup = false })
    }

    if (showMyQrDialog) {
        QrGeneratorDialog(
            passphrase = settings.passphrase,
            localIp = localIp,
            updateUrl = settings.updateUrl,
            onDismiss = { showMyQrDialog = false }
        )
    }

    qrResultMsg?.let { msg ->
        AlertDialog(
            onDismissRequest = { qrResultMsg = null },
            title = { Text("QR Quick-Setup") },
            text = { Text(msg) },
            confirmButton = { Button(onClick = { qrResultMsg = null }) { Text("OK") } }
        )
    }
}

@Composable
fun QrGeneratorDialog(passphrase: String, localIp: String, updateUrl: String, onDismiss: () -> Unit) {
    val payload = remember(passphrase, localIp, updateUrl) {
        JSONObject().apply {
            put("passphrase", passphrase)
            put("ip", localIp)
            if (updateUrl.isNotBlank()) put("update_url", updateUrl)
        }.toString()
    }
    val qrBitmap = remember(payload) {
        try {
            val size = 512
            val matrix = QRCodeWriter().encode(payload, BarcodeFormat.QR_CODE, size, size)
            val pixels = IntArray(size * size)
            for (y in 0 until size) {
                val offset = y * size
                for (x in 0 until size) {
                    pixels[offset + x] = if (matrix[x, y]) android.graphics.Color.BLACK else android.graphics.Color.WHITE
                }
            }
            android.graphics.Bitmap.createBitmap(pixels, size, size, android.graphics.Bitmap.Config.ARGB_8888)
        } catch (_: Exception) {
            null
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("📱 My QR Quick-Setup") },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                Text(
                    "Have a colleague scan this QR code from their Aero Android app to auto-configure Passphrase & IP:",
                    fontSize = 12.sp,
                    color = Color(0xFF94A3B8)
                )
                Spacer(Modifier.height(12.dp))
                if (qrBitmap != null) {
                    Box(
                        modifier = Modifier
                            .size(220.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color.White)
                            .padding(8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Image(
                            bitmap = qrBitmap.asImageBitmap(),
                            contentDescription = "Aero QR Code",
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                } else {
                    Text("Unable to generate QR code.", color = Color(0xFFEF4444), fontSize = 12.sp)
                }
                Spacer(Modifier.height(10.dp))
                Text("IP: $localIp", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
        },
        confirmButton = {
            Button(onClick = onDismiss) { Text("Close") }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(engine: LanEngine, channelId: String, title: String, onBack: () -> Unit) {
    val context = LocalContext.current
    val allMessages by engine.messages.collectAsState()
    val rawMessages = allMessages[channelId].orEmpty()
    var searchQuery by remember { mutableStateOf("") }
    var showSearch by remember { mutableStateOf(false) }
    var showPeerDetails by remember { mutableStateOf(false) }
    var diagDialogText by remember { mutableStateOf<String?>(null) }
    val peers by engine.peers.collectAsState()
    val directPeer = remember(peers, channelId) { peers.firstOrNull { it.ip == channelId } }
    val transferState by engine.fileTransfer.collectAsState()
    val messages = remember(rawMessages, searchQuery) {
        if (searchQuery.isBlank()) rawMessages
        else rawMessages.filter { it.content.contains(searchQuery, ignoreCase = true) }
    }

    var draft by remember { mutableStateOf("") }
    var showEmojis by remember { mutableStateOf(false) }
    var recordingVoiceNote by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val isDirectPeer = channelId != "all" && !channelId.startsWith("group_")

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri?.let { engine.sendFile(channelId, it) }
    }

    val micCallLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted && isDirectPeer) engine.startVoiceCall(channelId, title)
    }

    val videoCallLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { perms ->
        val micOk = perms[Manifest.permission.RECORD_AUDIO] == true
        val camOk = perms[Manifest.permission.CAMERA] == true
        if (micOk && camOk && isDirectPeer) engine.startVideoCall(channelId, title)
    }

    val micNoteLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            recordingVoiceNote = true
            engine.startVoiceNoteRecording()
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
                    IconButton(onClick = { showSearch = !showSearch; if (!showSearch) searchQuery = "" }) {
                        Icon(Icons.Default.Search, contentDescription = "Search")
                    }
                    if (isDirectPeer) {
                        IconButton(onClick = {
                            val hasMic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                            if (hasMic) engine.startVoiceCall(channelId, title)
                            else micCallLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }) {
                            Icon(Icons.Default.Call, contentDescription = "Voice Call", tint = Color(0xFF22C55E))
                        }
                        IconButton(onClick = {
                            val hasMic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                            val hasCam = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
                            if (hasMic && hasCam) engine.startVideoCall(channelId, title)
                            else videoCallLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA))
                        }) {
                            Icon(Icons.Default.Videocam, contentDescription = "Video Call", tint = Color(0xFFA855F7))
                        }
                        var showScreenMenu by remember { mutableStateOf(false) }
                        Box {
                            IconButton(onClick = { showScreenMenu = true }) {
                                Icon(Icons.Default.Tv, contentDescription = "Screen Share", tint = Color(0xFF38BDF8))
                            }
                            DropdownMenu(expanded = showScreenMenu, onDismissRequest = { showScreenMenu = false }) {
                                DropdownMenuItem(
                                    text = { Text("📺 Share My Mobile Screen") },
                                    onClick = {
                                        showScreenMenu = false
                                        engine.startMobileScreenShare(channelId, title)
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("🖥️ View Desktop Screen (View Only)") },
                                    onClick = {
                                        showScreenMenu = false
                                        engine.requestScreenShare(channelId, title)
                                    }
                                )
                            }
                        }
                        if (engine.isMasterAccount()) {
                            val blockedVer by engine.blockedVersion.collectAsState()
                            val isBlocked = remember(blockedVer, channelId) { engine.isPeerBlocked(channelId) }
                            var showBlockMenu by remember { mutableStateOf(false) }
                            Box {
                                IconButton(onClick = { showBlockMenu = true }) {
                                    Icon(
                                        Icons.Default.Block,
                                        contentDescription = "Block Peer",
                                        tint = if (isBlocked) Color(0xFFEF4444) else Color(0xFF94A3B8)
                                    )
                                }
                                DropdownMenu(expanded = showBlockMenu, onDismissRequest = { showBlockMenu = false }) {
                                    if (isBlocked) {
                                        val remMin = engine.getBlockRemainingMinutes(channelId)
                                        val remLabel = if (remMin < 0) "Unlimited" else "${remMin}m left"
                                        DropdownMenuItem(
                                            text = { Text("🔓 Unblock ($remLabel)") },
                                            onClick = {
                                                showBlockMenu = false
                                                engine.unblockPeer(channelId)
                                            }
                                        )
                                    }
                                    DropdownMenuItem(
                                        text = { Text("🚫 Block for 1 Hour") },
                                        onClick = {
                                            showBlockMenu = false
                                            engine.blockPeer(channelId, 1)
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("🚫 Block for 2 Hours") },
                                        onClick = {
                                            showBlockMenu = false
                                            engine.blockPeer(channelId, 2)
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("🚫 Block for 1 Day (24h)") },
                                        onClick = {
                                            showBlockMenu = false
                                            engine.blockPeer(channelId, 24)
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("🚫 Block Until Unblocked (Unlimited)") },
                                        onClick = {
                                            showBlockMenu = false
                                            engine.blockPeer(channelId, 0)
                                        }
                                    )
                                }
                            }
                        }
                    }
                    IconButton(onClick = {
                        val f = engine.exportTranscript(channelId) ?: return@IconButton
                        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", f)
                        val shareIntent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_STREAM, uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        context.startActivity(Intent.createChooser(shareIntent, "Export Chat Transcript"))
                    }) {
                        Icon(Icons.Default.Share, contentDescription = "Export")
                    }
                    IconButton(onClick = { engine.clearChannelHistory(channelId) }) {
                        Icon(Icons.Default.Delete, contentDescription = "Clear History")
                    }
                    var showChatMore by remember { mutableStateOf(false) }
                    Box {
                        IconButton(onClick = { showChatMore = true }) {
                            Icon(Icons.Default.MoreVert, contentDescription = "Chat Options")
                        }
                        DropdownMenu(expanded = showChatMore, onDismissRequest = { showChatMore = false }) {
                            DropdownMenuItem(
                                text = { Text("ℹ️ Peer / Station Details") },
                                onClick = {
                                    showChatMore = false
                                    showPeerDetails = true
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("🔍 Test Connection") },
                                onClick = {
                                    showChatMore = false
                                    diagDialogText = engine.runConnectionDiagnostics()
                                }
                            )
                            if (channelId.startsWith("group_")) {
                                DropdownMenuItem(
                                    text = { Text("🚪 Exit Group", color = Color(0xFFEF4444)) },
                                    onClick = {
                                        showChatMore = false
                                        engine.exitGroup(channelId)
                                        onBack()
                                    }
                                )
                            }
                        }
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
            if (showSearch) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("Search in chat...", fontSize = 13.sp) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                )
            }
            if ((transferState.active || transferState.error != null) && transferState.channelId == channelId) {
                val pct = if (transferState.totalBytes > 0L) {
                    ((transferState.bytesDone.toDouble() / transferState.totalBytes.toDouble()) * 100.0).toInt().coerceIn(0, 100)
                } else 0
                val etaStr = if (transferState.etaSeconds > 0) "${transferState.etaSeconds}s left" else "calculating..."
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surface)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = if (transferState.error != null) "Transfer failed: ${transferState.filename}"
                            else if (transferState.isSending) "Sending ${transferState.filename} ($pct%)"
                            else "Receiving ${transferState.filename} ($pct%)",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f),
                            maxLines = 1
                        )
                        if (transferState.active) {
                            TextButton(
                                onClick = { engine.cancelFileTransfer() },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                            ) { Text("Cancel", color = Color(0xFFEF4444), fontSize = 12.sp) }
                        } else {
                            if (transferState.isSending && transferState.retryUriString != null) {
                                TextButton(
                                    onClick = { engine.retryLastFileTransfer() },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                                ) { Text("Retry", color = Color(0xFF38BDF8), fontSize = 12.sp) }
                            }
                            TextButton(
                                onClick = { engine.dismissFileTransfer() },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                            ) { Text("Dismiss", fontSize = 12.sp) }
                        }
                    }
                    if (transferState.active) {
                        LinearProgressIndicator(
                            progress = { if (transferState.totalBytes > 0L) (transferState.bytesDone.toFloat() / transferState.totalBytes.toFloat()).coerceIn(0f, 1f) else 0f },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text(
                            text = "${formatTransferBytes(transferState.bytesDone)} / ${formatTransferBytes(transferState.totalBytes)} • ${"%.1f".format(transferState.speedMbps)} MB/s • $etaStr",
                            fontSize = 11.sp,
                            color = Color(0xFF94A3B8)
                        )
                    } else if (transferState.error != null) {
                        Text(transferState.error ?: "", fontSize = 11.sp, color = Color(0xFFEF4444))
                    }
                }
            }

            var selectedMsgForMenu by remember { mutableStateOf<ChatMessage?>(null) }
            var editingMsg by remember { mutableStateOf<ChatMessage?>(null) }
            var editDraft by remember { mutableStateOf("") }
            var replyingTo by remember { mutableStateOf<ChatMessage?>(null) }
            val chatGroups by engine.groups.collectAsState()
            val activeGrp = if (channelId.startsWith("group_")) chatGroups.firstOrNull { it.id == channelId } else null
            if (activeGrp != null && !activeGrp.pinnedText.isNullOrBlank()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF172033))
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "📌 Pinned by ${activeGrp.pinnedSender ?: "Admin"}: ${activeGrp.pinnedText}",
                        fontSize = 12.sp,
                        color = Color(0xFFFDE68A),
                        modifier = Modifier.weight(1f),
                        maxLines = 2
                    )
                    if (engine.isGroupCreator(channelId)) {
                        TextButton(
                            onClick = { engine.sendPinMessage(channelId, "", "") },
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                        ) { Text("✕", color = Color(0xFF94A3B8), fontSize = 12.sp) }
                    }
                }
            }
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
                                .clickable {
                                    if (m.filePath != null) {
                                        if (m.msgType == "voice") engine.playVoiceNote(m.filePath)
                                        else engine.openReceivedFile(m.filePath)
                                    } else {
                                        selectedMsgForMenu = m
                                    }
                                }
                                .padding(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                if (!m.replyToText.isNullOrBlank()) {
                                    Text(
                                        text = "↩ ${m.replyToSender ?: "Message"}: ${m.replyToText.take(80)}",
                                        fontSize = 11.sp,
                                        color = if (m.isMe) Color(0xFFBAE6FD) else Color(0xFF94A3B8)
                                    )
                                }
                                Text(
                                    text = (if (m.filePath != null && m.msgType == "file") "${m.content} (Tap to open)"
                                    else if (m.filePath != null && m.msgType == "voice") "${m.content} (Tap to play)"
                                    else m.content) + (if (m.isEdited) " (edited)" else ""),
                                    fontSize = 14.sp,
                                    color = if (m.isMe) Color.White else MaterialTheme.colorScheme.onSurface
                                )
                                if (m.isPriority) {
                                    if (!m.isMe && !m.selfConfirmed) {
                                        TextButton(
                                            onClick = { engine.sendBroadcastAck(m.id) },
                                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)
                                        ) { Text("✅ Confirm Read", color = Color(0xFF34D399), fontSize = 12.sp, fontWeight = FontWeight.Bold) }
                                    } else if (m.selfConfirmed) {
                                        Text("✅ You confirmed reading this alert", color = Color(0xFF34D399), fontSize = 11.sp)
                                    }
                                    if (m.confirmedBy.isNotEmpty()) {
                                        Text("Confirmed by (${m.confirmedBy.size}): ${m.confirmedBy.take(8).joinToString(", ")}", color = Color(0xFF94A3B8), fontSize = 11.sp)
                                    }
                                }
                            }
                        }
                        if (m.reactions.isNotEmpty()) {
                            Row(
                                modifier = Modifier.padding(top = 2.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                m.reactions.forEach { (emo, users) ->
                                    if (users.isNotEmpty()) {
                                        Text(
                                            text = "$emo ${users.size}",
                                            fontSize = 11.sp,
                                            color = Color(0xFF38BDF8),
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(MaterialTheme.colorScheme.surface)
                                                .clickable { engine.sendReaction(channelId, m.id, emo) }
                                                .padding(horizontal = 6.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            selectedMsgForMenu?.let { m ->
                val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                AlertDialog(
                    onDismissRequest = { selectedMsgForMenu = null },
                    title = { Text("Message Options") },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(m.content.take(120), fontSize = 12.sp, color = Color(0xFF94A3B8))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceEvenly
                            ) {
                                listOf("👍", "✅", "❤️", "😂").forEach { emo ->
                                    Text(
                                        text = emo,
                                        fontSize = 24.sp,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .clickable {
                                                engine.sendReaction(channelId, m.id, emo)
                                                selectedMsgForMenu = null
                                            }
                                            .padding(horizontal = 10.dp, vertical = 4.dp)
                                    )
                                }
                            }
                            Button(
                                onClick = {
                                    replyingTo = m
                                    selectedMsgForMenu = null
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("↩ Reply to Message") }
                            if (m.isMe && m.msgType == "text" && (System.currentTimeMillis() - m.timestampMs <= 120_000L)) {
                                OutlinedButton(
                                    onClick = {
                                        editingMsg = m
                                        editDraft = m.content
                                        selectedMsgForMenu = null
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                ) { Text("✏️ Edit Message (2-min window)") }
                            }
                            if (channelId.startsWith("group_") && m.msgType == "text" && engine.isGroupCreator(channelId)) {
                                OutlinedButton(
                                    onClick = {
                                        engine.sendPinMessage(channelId, m.id, m.content)
                                        selectedMsgForMenu = null
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                ) { Text("📌 Pin Message (Creator Only)") }
                            }
                            Button(
                                onClick = {
                                    clipboard.setPrimaryClip(android.content.ClipData.newPlainText("message", m.content))
                                    selectedMsgForMenu = null
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("📋 Copy Message") }
                            OutlinedButton(
                                onClick = {
                                    engine.deleteMessageForMe(channelId, m.id)
                                    selectedMsgForMenu = null
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("🗑️ Delete for Me") }
                            if (m.isMe && !m.isRead && m.msgType == "text") {
                                Button(
                                    onClick = {
                                        engine.deleteMessageForEveryone(channelId, m.id)
                                        selectedMsgForMenu = null
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFDC2626)),
                                    modifier = Modifier.fillMaxWidth()
                                ) { Text("🚫 Delete for Everyone (Unread)") }
                            }
                        }
                    },
                    confirmButton = {
                        TextButton(onClick = { selectedMsgForMenu = null }) { Text("Close") }
                    }
                )
            }

            editingMsg?.let { em ->
                AlertDialog(
                    onDismissRequest = { editingMsg = null },
                    title = { Text("Edit Message") },
                    text = {
                        OutlinedTextField(
                            value = editDraft,
                            onValueChange = { editDraft = it },
                            modifier = Modifier.fillMaxWidth(),
                            maxLines = 4
                        )
                    },
                    confirmButton = {
                        Button(onClick = {
                            engine.sendEditMessage(channelId, em.id, editDraft)
                            editingMsg = null
                        }) { Text("Save") }
                    },
                    dismissButton = {
                        TextButton(onClick = { editingMsg = null }) { Text("Cancel") }
                    }
                )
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

            replyingTo?.let { rep ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surface)
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "↩ Replying to ${if (rep.isMe) "Me" else rep.sender}: ${rep.content.take(60)}",
                        fontSize = 12.sp,
                        color = Color(0xFF38BDF8),
                        modifier = Modifier.weight(1f),
                        maxLines = 1
                    )
                    TextButton(
                        onClick = { replyingTo = null },
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                    ) { Text("✕", fontSize = 13.sp, color = Color(0xFF94A3B8)) }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (isDirectPeer) {
                    IconButton(onClick = { filePicker.launch("*/*") }) {
                        Icon(Icons.Default.AttachFile, contentDescription = "Attach File", tint = Color(0xFF94A3B8))
                    }
                }
                IconButton(onClick = {
                    if (recordingVoiceNote) {
                        recordingVoiceNote = false
                        engine.stopAndSendVoiceNote(channelId)
                    } else {
                        val hasMic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                        if (hasMic) {
                            recordingVoiceNote = true
                            engine.startVoiceNoteRecording()
                        } else {
                            micNoteLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    }
                }) {
                    Icon(
                        if (recordingVoiceNote) Icons.Default.Stop else Icons.Default.Mic,
                        contentDescription = "Voice Note",
                        tint = if (recordingVoiceNote) Color(0xFFEF4444) else Color(0xFF38BDF8)
                    )
                }
                IconButton(onClick = { showEmojis = !showEmojis }) {
                    Icon(Icons.Default.EmojiEmotions, contentDescription = "Emojis", tint = Color(0xFFFBBF24))
                }
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    placeholder = { Text(if (recordingVoiceNote) "Recording..." else "Type message...", fontSize = 14.sp) },
                    modifier = Modifier.weight(1f),
                    maxLines = 4,
                    shape = RoundedCornerShape(10.dp)
                )
                Spacer(Modifier.width(4.dp))
                IconButton(
                    onClick = {
                        engine.sendChatMessage(channelId, draft, replyTo = replyingTo)
                        draft = ""
                        replyingTo = null
                    }
                ) {
                    Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send", tint = Color(0xFF38BDF8))
                }
            }
        }
    }

    if (showPeerDetails) {
        AlertDialog(
            onDismissRequest = { showPeerDetails = false },
            title = { Text("Station Details") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (directPeer != null) {
                        Text("Name: ${directPeer.user}", fontSize = 13.sp)
                        Text("Desk / Station: ${directPeer.desk}", fontSize = 13.sp)
                        Text("IP Address: ${directPeer.ip}", fontSize = 13.sp)
                        Text("Status: ${if (directPeer.isOnline) directPeer.status else "Offline"}", fontSize = 13.sp)
                        Text("App Version: v${directPeer.version}", fontSize = 13.sp)
                    } else {
                        Text("Channel: $title", fontSize = 13.sp)
                        Text("ID: $channelId", fontSize = 13.sp)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showPeerDetails = false }) { Text("Close") }
            }
        )
    }

    diagDialogText?.let { msg ->
        AlertDialog(
            onDismissRequest = { diagDialogText = null },
            title = { Text("Connection Diagnostics") },
            text = { Text(msg, fontSize = 12.sp) },
            confirmButton = {
                TextButton(onClick = { diagDialogText = null }) { Text("OK") }
            }
        )
    }
}

@Composable
fun VoiceCallOverlay(engine: LanEngine, state: VoiceCallState) {
    val context = LocalContext.current
    val callPermsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { perms ->
        val micOk = perms[Manifest.permission.RECORD_AUDIO] == true
        val camOk = !state.isVideo || perms[Manifest.permission.CAMERA] == true
        if (micOk && camOk) engine.acceptIncomingCall() else engine.declineIncomingCall()
    }

    var showControls by remember { mutableStateOf(true) }
    var fitScreen by remember { mutableStateOf(false) }
    var pipOffsetX by remember { mutableFloatStateOf(0f) }
    var pipOffsetY by remember { mutableFloatStateOf(0f) }
    var elapsedSec by remember { mutableIntStateOf(0) }
    val isConnected = state.statusText.contains("Connected", ignoreCase = true)

    LaunchedEffect(isConnected, state.active) {
        if (isConnected && state.active) {
            elapsedSec = 0
            while (true) {
                kotlinx.coroutines.delay(1000)
                elapsedSec += 1
            }
        }
    }

    val timerText = if (isConnected) {
        String.format(Locale.US, "%02d:%02d", elapsedSec / 60, elapsedSec % 60)
    } else {
        state.statusText
    }

    Dialog(
        onDismissRequest = {},
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xFF060B19))
                .pointerInput(state.isVideo, state.incoming) {
                    detectTapGestures {
                        if (state.isVideo && !state.incoming) showControls = !showControls
                    }
                }
        ) {
            // 1. Full-Screen Remote Video (or Voice Call Avatar Centerpiece)
            if (state.isVideo && state.remoteVideoFrame != null && !state.incoming) {
                Image(
                    bitmap = state.remoteVideoFrame.asImageBitmap(),
                    contentDescription = "Remote Video",
                    modifier = Modifier.fillMaxSize(),
                    contentScale = if (fitScreen) ContentScale.Fit else ContentScale.Crop
                )
            } else {
                Column(
                    modifier = Modifier.align(Alignment.Center),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Box(
                        modifier = Modifier
                            .size(116.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF0F172A))
                            .padding(4.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        val initials = state.peerName.trim().split(" ").filter { it.isNotEmpty() }.take(2)
                            .joinToString("") { it.first().uppercaseChar().toString() }.ifEmpty { "AU" }
                        Text(initials, fontSize = 38.sp, fontWeight = FontWeight.Bold, color = Color(0xFF38BDF8))
                    }
                    Spacer(Modifier.height(18.dp))
                    Text(state.peerName, fontSize = 26.sp, fontWeight = FontWeight.Bold, color = Color.White)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        if (state.incoming) {
                            if (state.isVideo) "Incoming encrypted video call..." else "Incoming encrypted voice call..."
                        } else timerText,
                        fontSize = 15.sp,
                        color = Color(0xFF94A3B8)
                    )
                }
            }

            // 2. Top Translucent Header Bar (WhatsApp-style)
            if (showControls || state.incoming || !state.isVideo) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopCenter)
                        .background(
                            Brush.verticalGradient(
                                listOf(Color(0xCC020617), Color(0x00020617))
                            )
                        )
                        .padding(horizontal = 16.dp, vertical = 18.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Default.Lock,
                                contentDescription = null,
                                tint = Color(0xFF22C55E),
                                modifier = Modifier.size(13.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                "End-to-End Encrypted",
                                fontSize = 11.sp,
                                color = Color(0xFF22C55E),
                                fontWeight = FontWeight.Medium
                            )
                        }
                        if (state.isVideo && state.remoteVideoFrame != null && !state.incoming) {
                            Spacer(Modifier.height(2.dp))
                            Text(state.peerName, fontSize = 19.sp, fontWeight = FontWeight.Bold, color = Color.White)
                            Text(timerText, fontSize = 13.sp, color = Color(0xFFCBD5E1))
                        }
                    }
                    if (state.isVideo && !state.incoming) {
                        IconButton(onClick = { fitScreen = !fitScreen }) {
                            Icon(
                                if (fitScreen) Icons.Default.Fullscreen else Icons.Default.FullscreenExit,
                                contentDescription = "Toggle Fit/Fill",
                                tint = Color.White
                            )
                        }
                    }
                }
            }

            // 3. Draggable Picture-in-Picture (PiP) Local Self-View
            if (state.isVideo && !state.incoming) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = Color(0xFF0F172A),
                    border = BorderStroke(1.5.dp, Color(0x88FFFFFF)),
                    shadowElevation = 10.dp,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 74.dp, end = 14.dp)
                        .offset { IntOffset(pipOffsetX.roundToInt(), pipOffsetY.roundToInt()) }
                        .size(width = 112.dp, height = 158.dp)
                        .pointerInput(Unit) {
                            detectDragGestures { change, dragAmount ->
                                change.consume()
                                pipOffsetX += dragAmount.x
                                pipOffsetY += dragAmount.y
                            }
                        }
                        .clickable { engine.switchCamera() }
                ) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        if (!state.videoPaused && state.localVideoFrame != null) {
                            Image(
                                bitmap = state.localVideoFrame.asImageBitmap(),
                                contentDescription = "My Camera",
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.Crop
                            )
                        } else {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Icon(
                                    if (state.videoPaused) Icons.Default.VideocamOff else Icons.Default.Videocam,
                                    contentDescription = null,
                                    tint = Color(0xFF94A3B8),
                                    modifier = Modifier.size(28.dp)
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    if (state.videoPaused) "Camera Off" else "Starting...",
                                    fontSize = 10.sp,
                                    color = Color(0xFF94A3B8)
                                )
                            }
                        }
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .background(Color(0x66000000))
                                .padding(vertical = 3.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                if (state.useFrontCamera) "Front • Tap to flip" else "Back • Tap to flip",
                                fontSize = 9.sp,
                                color = Color.White
                            )
                        }
                    }
                }
            }

            // 4. Bottom Controls (Incoming vs Active Call)
            if (state.incoming) {
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 52.dp),
                    horizontalArrangement = Arrangement.spacedBy(48.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        FloatingActionButton(
                            onClick = { engine.declineIncomingCall() },
                            containerColor = Color(0xFFEF4444),
                            contentColor = Color.White,
                            shape = CircleShape,
                            modifier = Modifier.size(66.dp)
                        ) {
                            Icon(Icons.Default.CallEnd, contentDescription = "Decline", modifier = Modifier.size(30.dp))
                        }
                        Spacer(Modifier.height(8.dp))
                        Text("Decline", color = Color.White, fontSize = 13.sp)
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        FloatingActionButton(
                            onClick = {
                                val hasMic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                                val hasCam = !state.isVideo || ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
                                if (hasMic && hasCam) engine.acceptIncomingCall()
                                else callPermsLauncher.launch(
                                    if (state.isVideo) arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA)
                                    else arrayOf(Manifest.permission.RECORD_AUDIO)
                                )
                            },
                            containerColor = Color(0xFF22C55E),
                            contentColor = Color.White,
                            shape = CircleShape,
                            modifier = Modifier.size(66.dp)
                        ) {
                            Icon(
                                if (state.isVideo) Icons.Default.Videocam else Icons.Default.Call,
                                contentDescription = "Accept",
                                modifier = Modifier.size(30.dp)
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        Text("Accept", color = Color.White, fontSize = 13.sp)
                    }
                }
            } else if (showControls || !state.isVideo) {
                Surface(
                    shape = RoundedCornerShape(38.dp),
                    color = Color(0xD90F172A),
                    border = BorderStroke(1.dp, Color(0x33FFFFFF)),
                    shadowElevation = 12.dp,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(horizontal = 16.dp, vertical = 28.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (state.isVideo) {
                            TextButton(
                                onClick = { engine.cycleVideoQuality() },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                modifier = Modifier
                                    .height(36.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(
                                        when (state.videoQuality) {
                                            "HD" -> Color(0xFF0284C7)
                                            "STD" -> Color(0xFF475569)
                                            else -> Color(0xFF334155)
                                        }
                                    )
                            ) {
                                Text(
                                    text = when (state.videoQuality) {
                                        "HD" -> "HD"
                                        "STD" -> "480p"
                                        else -> "360p"
                                    },
                                    color = Color.White,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            IconButton(
                                onClick = { engine.switchCamera() },
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .background(Color(0xFF1E293B))
                            ) {
                                Icon(Icons.Default.Cameraswitch, contentDescription = "Flip Camera", tint = Color.White)
                            }
                            IconButton(
                                onClick = { engine.toggleVideoPause() },
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .background(if (state.videoPaused) Color.White else Color(0xFF1E293B))
                            ) {
                                Icon(
                                    if (state.videoPaused) Icons.Default.VideocamOff else Icons.Default.Videocam,
                                    contentDescription = "Toggle Camera",
                                    tint = if (state.videoPaused) Color(0xFF0F172A) else Color.White
                                )
                            }
                        }
                        IconButton(
                            onClick = { engine.toggleSpeaker() },
                            modifier = Modifier
                                .size(48.dp)
                                .clip(CircleShape)
                                .background(if (state.speakerOn) Color(0xFF0284C7) else Color(0xFF1E293B))
                        ) {
                            Icon(
                                if (state.speakerOn) Icons.Default.VolumeUp else Icons.Default.VolumeOff,
                                contentDescription = "Speaker",
                                tint = Color.White
                            )
                        }
                        IconButton(
                            onClick = { engine.toggleMute() },
                            modifier = Modifier
                                .size(48.dp)
                                .clip(CircleShape)
                                .background(if (state.muted) Color.White else Color(0xFF1E293B))
                        ) {
                            Icon(
                                if (state.muted) Icons.Default.MicOff else Icons.Default.Mic,
                                contentDescription = "Mute",
                                tint = if (state.muted) Color(0xFFDC2626) else Color.White
                            )
                        }
                        IconButton(
                            onClick = { engine.endVoiceCall() },
                            modifier = Modifier
                                .size(54.dp)
                                .clip(CircleShape)
                                .background(Color(0xFFEF4444))
                        ) {
                            Icon(Icons.Default.CallEnd, contentDescription = "End Call", tint = Color.White)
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
            title = { Text(if (state.isHosting) "📺 Screen Share Request" else "📺 Incoming Screen Share") },
            text = {
                Text(
                    if (state.isHosting) "${state.peerName} (${state.peerIp}) is requesting to view your mobile screen."
                    else "${state.peerName} (${state.peerIp}) wants to share their screen with you."
                )
            },
            confirmButton = {
                Button(onClick = { engine.acceptIncomingScreenShare() }) { Text("Accept") }
            },
            dismissButton = {
                TextButton(onClick = { engine.declineIncomingScreenShare() }) { Text("Decline") }
            }
        )
        return
    }

    if (state.isHosting) {
        AlertDialog(
            onDismissRequest = {},
            title = { Text("📺 Sharing Mobile Screen") },
            text = {
                Text("${state.statusText}\n\nYou can switch to other apps — use the notification bar or tap Stop Sharing to end.")
            },
            confirmButton = {
                Button(
                    onClick = { engine.endScreenShare() },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFDC2626))
                ) { Text("Stop Sharing") }
            }
        )
        return
    }

    var scale by remember { mutableFloatStateOf(1f) }
    var offsetX by remember { mutableFloatStateOf(0f) }
    var offsetY by remember { mutableFloatStateOf(0f) }
    var showKeyInput by remember { mutableStateOf(false) }
    var keyDraft by remember { mutableStateOf("") }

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
                    Text(state.statusText, color = Color(0xFF94A3B8), fontSize = 11.sp)
                }
                IconButton(onClick = { engine.endScreenShare() }) {
                    Icon(Icons.Default.Close, contentDescription = "Close", tint = Color(0xFFEF4444))
                }
            }

            val bmp = state.frame

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .onSizeChanged { boxSize = it }
                    .pointerInput(boxSize, bmp, scale, offsetX, offsetY) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            scale = (scale * zoom).coerceIn(1f, 4f)
                            if (scale > 1f) {
                                offsetX += pan.x
                                offsetY += pan.y
                            } else {
                                offsetX = 0f
                                offsetY = 0f
                            }
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                if (bmp != null) {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = "Shared Screen",
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer(
                                scaleX = scale,
                                scaleY = scale,
                                translationX = offsetX,
                                translationY = offsetY
                            ),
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
    var updateUrl by remember { mutableStateOf(current.updateUrl) }
    var licenseInput by remember { mutableStateOf(current.licenseKey) }
    var licenseMsg by remember { mutableStateOf<String?>(null) }
    var darkTheme by remember { mutableStateOf(current.darkTheme) }
    var soundAlerts by remember { mutableStateOf(current.soundAlerts) }
    var speakerDefault by remember { mutableStateOf(current.speakerphoneByDefault) }
    var autoScreen by remember { mutableStateOf(current.autoAcceptScreenShare) }
    var autoReconnect by remember { mutableStateOf(current.autoReconnect) }
    var showBgNotif by remember { mutableStateOf(current.showBackgroundNotification) }
    val ctx = LocalContext.current

    val updState by engine.updateState.collectAsState()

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
                Text("Licensing (${current.licenseTier})", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                OutlinedTextField(
                    value = licenseInput,
                    onValueChange = { licenseInput = it },
                    label = { Text("License Key (AERO-...)") },
                    singleLine = true
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        val (_, msg) = engine.validateAndActivateLicense(licenseInput)
                        licenseMsg = msg
                    }) { Text("Activate") }
                    if (current.licenseKey.isNotBlank()) {
                        OutlinedButton(onClick = {
                            engine.deactivateLicense()
                            licenseInput = ""
                            licenseMsg = "License removed."
                        }) { Text("Deactivate") }
                    }
                }
                licenseMsg?.let { Text(it, fontSize = 11.sp, color = Color(0xFF38BDF8)) }

                HorizontalDivider()
                Text("Auto-Updates (v${LanEngine.APP_VERSION})", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                OutlinedTextField(value = updateUrl, onValueChange = { updateUrl = it }, label = { Text("Update JSON URL") }, singleLine = true)
                Button(
                    enabled = !updState.checking && !updState.downloading,
                    onClick = {
                        engine.updateSettings(current.copy(updateUrl = updateUrl))
                        engine.checkForUpdates()
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Check for Updates") }
                if (updState.downloading) {
                    LinearProgressIndicator(progress = { updState.progress / 100f }, modifier = Modifier.fillMaxWidth())
                }
                if (updState.statusText.isNotBlank()) {
                    Text(updState.statusText, fontSize = 11.sp, color = Color(0xFF38BDF8))
                }
                if (updState.availableVersion != null && !updState.downloading) {
                    Button(
                        onClick = { engine.downloadAndInstallUpdate() },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF16A34A)),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Download & Install v${updState.availableVersion}") }
                }

                HorizontalDivider()
                SettingToggle("Dark Theme", darkTheme) { darkTheme = it }
                SettingToggle("Sound Alerts", soundAlerts) { soundAlerts = it }
                SettingToggle("Speakerphone by Default", speakerDefault) { speakerDefault = it }
                SettingToggle("Auto-Accept Screen Share", autoScreen) { autoScreen = it }
                SettingToggle("Auto-Reconnect on Network Change", autoReconnect) { autoReconnect = it }
                SettingToggle("Show Background Listening Notification", showBgNotif) { showBgNotif = it }
                OutlinedButton(
                    onClick = { engine.restartNetwork() },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Reconnect Network Sockets")
                }
                var diagResult by remember { mutableStateOf<String?>(null) }
                OutlinedButton(
                    onClick = { diagResult = engine.runConnectionDiagnostics() },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("🔍 Test Connection & Checklist")
                }
                diagResult?.let { msg ->
                    Text(msg, fontSize = 11.sp, color = Color(0xFF94A3B8))
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                engine.updateSettings(
                    current.copy(
                        username = user,
                        desk = desk,
                        passphrase = pass,
                        status = status,
                        darkTheme = darkTheme,
                        soundAlerts = soundAlerts,
                        speakerphoneByDefault = speakerDefault,
                        autoAcceptScreenShare = autoScreen,
                        autoReconnect = autoReconnect,
                        showBackgroundNotification = showBgNotif,
                        updateUrl = updateUrl
                    )
                )
                if (showBgNotif) AeroLanService.ensureStarted(ctx) else AeroLanService.stopBackgroundService(ctx)
                onDismiss()
            }) { Text("Save") }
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
fun CreateGroupDialog(engine: LanEngine, peers: List<PeerStation>, onDismiss: () -> Unit) {
    var groupName by remember { mutableStateOf("") }
    val selected = remember { mutableStateMapOf<String, Boolean>() }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Create Group Chat") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = groupName,
                    onValueChange = { groupName = it },
                    label = { Text("Group Name") },
                    singleLine = true
                )
                peers.forEach { p ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { selected[p.ip] = !(selected[p.ip] ?: false) },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(checked = selected[p.ip] ?: false, onCheckedChange = { selected[p.ip] = it })
                        Text("${p.user} (${p.ip})", fontSize = 13.sp)
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                val members = selected.filterValues { it }.keys.toList()
                engine.createGroup(groupName, members)
                onDismiss()
            }) { Text("Create") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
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
            ) { Text("Connect") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
}

@Composable
fun SettingsTabScreen(engine: LanEngine, current: AppSettings) {
    var showFullSettings by remember { mutableStateOf(false) }
    val updState by engine.updateState.collectAsState()
    val tabContext = LocalContext.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Settings", fontSize = 26.sp, fontWeight = FontWeight.Bold)

        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            shape = RoundedCornerShape(14.dp)
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("General & Appearance", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = Color(0xFF38BDF8))
                SettingToggle("Dark Theme", current.darkTheme) { engine.updateSettings(current.copy(darkTheme = it)) }
                SettingToggle("Sound Alerts", current.soundAlerts) { engine.updateSettings(current.copy(soundAlerts = it)) }
                SettingToggle("Do Not Disturb (No Popups/Sounds)", current.dndEnabled) { engine.updateSettings(current.copy(dndEnabled = it)) }
                SettingToggle("Speakerphone by Default", current.speakerphoneByDefault) { engine.updateSettings(current.copy(speakerphoneByDefault = it)) }
                SettingToggle("Auto-Accept Screen Share", current.autoAcceptScreenShare) { engine.updateSettings(current.copy(autoAcceptScreenShare = it)) }
                SettingToggle("Auto-Accept Incoming Files", current.autoAcceptFiles) { engine.updateSettings(current.copy(autoAcceptFiles = it)) }
                SettingToggle("Show Background Listening Notification", current.showBackgroundNotification) { enabled ->
                    engine.updateSettings(current.copy(showBackgroundNotification = enabled))
                    if (enabled) AeroLanService.ensureStarted(tabContext) else AeroLanService.stopBackgroundService(tabContext)
                }
            }
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            shape = RoundedCornerShape(14.dp)
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Network & Security", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = Color(0xFF38BDF8))
                SettingToggle("Auto-Reconnect on Network Change", current.autoReconnect) { engine.updateSettings(current.copy(autoReconnect = it)) }
                var vlanDraft by remember { mutableStateOf(current.extraSubnets) }
                var lanDiagText by remember { mutableStateOf("") }
                OutlinedTextField(
                    value = vlanDraft,
                    onValueChange = { vlanDraft = it },
                    label = { Text("VLAN / Extra Subnets (comma-separated)", fontSize = 12.sp) },
                    placeholder = { Text("192.168.2.255, 10.0.1.255", fontSize = 12.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(onClick = {
                        engine.updateSettings(current.copy(extraSubnets = vlanDraft))
                        lanDiagText = "Saved subnets & sent discovery."
                    }, modifier = Modifier.weight(1f)) { Text("Save Subnets", fontSize = 12.sp) }
                    OutlinedButton(onClick = {
                        lanDiagText = engine.testLanHealth()
                    }, modifier = Modifier.weight(1f)) { Text("Test Connection", fontSize = 12.sp) }
                }
                if (lanDiagText.isNotBlank()) {
                    Text(lanDiagText, fontSize = 11.sp, color = Color(0xFF94A3B8))
                }
                OutlinedButton(onClick = { engine.restartNetwork() }, modifier = Modifier.fillMaxWidth()) {
                    Text("Reconnect Network Sockets")
                }
                Button(onClick = { showFullSettings = true }, modifier = Modifier.fillMaxWidth()) {
                    Text("Edit Passphrase, License & Update URL")
                }
            }
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            shape = RoundedCornerShape(14.dp)
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("About & Updates (v${LanEngine.APP_VERSION})", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = Color(0xFF38BDF8))
                Text("License: ${current.licenseTier}", fontSize = 13.sp)
                Button(
                    enabled = !updState.checking && !updState.downloading,
                    onClick = { engine.checkForUpdates() },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Check for Updates") }
                if (updState.statusText.isNotBlank()) {
                    Text(updState.statusText, fontSize = 12.sp, color = Color(0xFF38BDF8))
                }
                if (updState.availableVersion != null && !updState.downloading) {
                    Button(
                        onClick = { engine.downloadAndInstallUpdate() },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF16A34A)),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Download & Install v${updState.availableVersion}") }
                }
            }
        }
    }

    if (showFullSettings) {
        SettingsDialog(engine = engine, current = current, onDismiss = { showFullSettings = false })
    }
}

@Composable
fun YouProfileTabScreen(engine: LanEngine, current: AppSettings) {
    var name by remember { mutableStateOf(current.username) }
    var desk by remember { mutableStateOf(current.desk) }
    var pass by remember { mutableStateOf(current.passphrase) }
    var selectedColor by remember { mutableLongStateOf(current.avatarColorHex) }
    val palette = listOf(0xFF0284C7L, 0xFF0D9488L, 0xFF16A34AL, 0xFFEA580CL, 0xFFDC2626L, 0xFF9333EAL)
    val initials = name.trim().split(" ").filter { it.isNotEmpty() }.take(2)
        .joinToString("") { it.first().uppercaseChar().toString() }.ifEmpty { "AU" }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text("Choose how others will see you", fontSize = 18.sp, fontWeight = FontWeight.Bold)
        Box(
            modifier = Modifier
                .size(88.dp)
                .clip(CircleShape)
                .background(Color(selectedColor)),
            contentAlignment = Alignment.Center
        ) {
            Text(initials, color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.Bold)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            palette.forEach { hex ->
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(Color(hex))
                        .clickable { selectedColor = hex }
                )
            }
        }
        OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Display Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = desk, onValueChange = { desk = it }, label = { Text("Desk / Device") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = pass, onValueChange = { pass = it }, label = { Text("Network Password / Passphrase") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Button(
            onClick = {
                engine.updateSettings(current.copy(username = name, desk = desk, passphrase = pass, avatarColorHex = selectedColor))
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Save Profile")
        }
    }
}

private fun truncateLabel(s: String, maxLen: Int): String {
    val clean = s.trim()
    return if (clean.length <= maxLen) clean else clean.take(maxLen)
}

private fun formatTransferBytes(bytes: Long): String {
    val mb = bytes / (1024.0 * 1024.0)
    return if (mb >= 1024.0) "${"%.2f".format(mb / 1024.0)} GB" else "${"%.1f".format(mb)} MB"
}
