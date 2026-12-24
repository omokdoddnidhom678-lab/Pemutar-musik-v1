package id.pemutar.musik

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import coil.compose.AsyncImage
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private var future: ListenableFuture<MediaController>? = null
    private var player by mutableStateOf<MediaController?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(darkColorScheme(background = Color.Black, surface = Color.Black, primary = Color(0xFFE53935))) {
                Surface(Modifier.fillMaxSize(), color = Color.Black) {
                    Box(Modifier.safeDrawingPadding()) { player?.let { App(it) } }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        val f = MediaController.Builder(this, token).buildAsync()
        future = f
        f.addListener({ if (!f.isCancelled) player = f.get() }, mainExecutor)
    }

    override fun onStop() {
        player = null
        future?.let { MediaController.releaseFuture(it) }
        super.onStop()
    }
}

private fun isOnline(context: Context): Boolean {
    val cm = context.getSystemService(ConnectivityManager::class.java)
    return cm.getNetworkCapabilities(cm.activeNetwork)
        ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
}

private fun Song.toItem() = MediaItem.Builder()
    .setMediaId(id)
    .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).build())
    .setMediaMetadata(
        MediaMetadata.Builder().setTitle(title).setArtist(artist).setAlbumTitle(album).setArtworkUri(art).build()
    )
    .build()

private fun clock(ms: Long): String {
    val s = ms.coerceAtLeast(0) / 1000
    return "%d:%02d".format(s / 60, s % 60)
}

@Composable
fun App(player: MediaController) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { context.getSharedPreferences("musik", Context.MODE_PRIVATE) }

    var locals by remember { mutableStateOf(listOf<Song>()) }
    var online by remember { mutableStateOf(listOf<Song>()) }
    var known by remember { mutableStateOf(mapOf<String, Song>()) }
    var source by remember { mutableIntStateOf(0) }
    var tab by remember { mutableIntStateOf(2) }
    var query by remember { mutableStateOf("") }
    var clientId by remember { mutableStateOf(prefs.getString("client", "") ?: "") }
    var message by remember { mutableStateOf("") }
    var position by remember { mutableLongStateOf(0) }
    var duration by remember { mutableLongStateOf(0) }
    var playing by remember { mutableStateOf(player.isPlaying) }
    var currentId by remember { mutableStateOf(player.currentMediaItem?.mediaId) }
    var meta by remember { mutableStateOf(player.mediaMetadata) }
    var shuffle by remember { mutableStateOf(player.shuffleModeEnabled) }
    var repeat by remember { mutableIntStateOf(player.repeatMode) }
    var lines by remember { mutableStateOf(listOf<Line>()) }
    var folder by remember { mutableStateOf(prefs.getString("folder", null)) }
    var menu by remember { mutableStateOf(false) }

    val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
    else Manifest.permission.READ_EXTERNAL_STORAGE
    fun loadLocal() = scope.launch {
        locals = withContext(Dispatchers.IO) { runCatching { localSongs(context) }.getOrDefault(emptyList()) }
        known = known + locals.associateBy { it.id }
    }
    val askPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) { loadLocal() } else { message = "Izin membaca musik ditolak." }
    }
    LaunchedEffect(Unit) { askPermission.launch(permission) }

    val pickLrc = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        val id = currentId
        if (uri != null && id != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            prefs.edit().putString("lrc_$id", uri.toString()).apply()
            lines = readText(context, uri)?.let(::parseLrc).orEmpty()
        }
    }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri != null) {
            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            prefs.edit().putString("folder", uri.toString()).apply()
            folder = uri.toString()
        }
    }

    fun search() = scope.launch {
        when {
            !isOnline(context) -> { message = "Sedang offline. Putar lagu dari tab Di HP." }
            clientId.isBlank() -> { message = "Isi Client ID Jamendo dulu." }
            else -> {
                message = "Memuat..."
                runCatching { withContext(Dispatchers.IO) { onlineSongs(clientId.trim(), query) } }
                    .onSuccess {
                        online = it
                        known = known + it.associateBy { s -> s.id }
                        message = if (it.isEmpty()) "Tidak ada hasil." else ""
                    }
                    .onFailure { message = "Gagal memuat. Cek internet dan Client ID." }
            }
        }
    }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onEvents(p: Player, events: Player.Events) {
                playing = p.isPlaying
                currentId = p.currentMediaItem?.mediaId
                meta = p.mediaMetadata
                shuffle = p.shuffleModeEnabled
                repeat = p.repeatMode
            }
            override fun onPlayerError(error: PlaybackException) {
                message = "Lagu tidak bisa diputar. Cek koneksi atau file."
            }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }
    LaunchedEffect(player) {
        while (true) {
            position = player.currentPosition
            duration = player.duration.coerceAtLeast(0)
            delay(100)
        }
    }
    LaunchedEffect(currentId, folder, locals) {
        lines = emptyList()
        val id = currentId ?: return@LaunchedEffect
        lines = withContext(Dispatchers.IO) {
            val saved = prefs.getString("lrc_$id", null)?.let(Uri::parse)
            val name = known[id]?.fileName
            val tree = folder?.let(Uri::parse)
            val uri = saved ?: if (name != null && tree != null) findLrc(context, tree, name) else null
            uri?.let { readText(context, it) }?.let(::parseLrc).orEmpty()
        }
    }

    fun play(list: List<Song>, index: Int) {
        player.setMediaItems(list.map { it.toItem() }, index, 0)
        player.prepare()
        player.play()
    }

    val appear = remember { MutableTransitionState(false).apply { targetState = true } }
    AnimatedVisibility(appear, enter = fadeIn()) {
        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
            Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(meta.title?.toString() ?: "Pemutar Musik", fontSize = 22.sp, fontWeight = FontWeight.Bold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(meta.artist?.toString() ?: "Pilih lagu", maxLines = 1)
                    Text(if (currentId?.startsWith("jamendo") == true) "Streaming dari Jamendo" else "Dari HP kamu",
                        fontSize = 12.sp, color = Color.Gray)
                }
                Box {
                    TextButton({ menu = true }) { Text("⋮", fontSize = 24.sp, color = Color.White) }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem({ Text("Pilih file lirik (.lrc)") },
                            { menu = false; pickLrc.launch(arrayOf("*/*")) }, enabled = currentId != null)
                        DropdownMenuItem({ Text("Pilih folder lirik") }, { menu = false; pickFolder.launch(null) })
                        DropdownMenuItem({ Text("Muat ulang lagu di HP") }, { menu = false; loadLocal() })
                    }
                }
                Text("🎧", fontSize = 40.sp)
            }
            TabRow(tab, containerColor = Color.Black) {
                listOf("Ringkasan", "Lirik", "Dengarkan").forEachIndexed { i, name ->
                    Tab(tab == i, { tab = i }, text = { Text(name) })
                }
            }

            Box(Modifier.weight(1f).fillMaxWidth()) {
                when (tab) {
                    0 -> Column(Modifier.padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        AsyncImage(meta.artworkUri, "Sampul", Modifier.size(220.dp).clip(RoundedCornerShape(16.dp)))
                        Text("Album: ${meta.albumTitle ?: "-"}")
                        Text("Durasi: ${clock(duration)}")
                    }
                    1 -> Lyrics(lines, position, { player.seekTo(it) }, { pickLrc.launch(arrayOf("*/*")) }, currentId != null)
                    else -> Column {
                        Row {
                            FilterChip(source == 0, { source = 0; message = "" }, { Text("Di HP") })
                            Spacer(Modifier.width(8.dp))
                            FilterChip(source == 1, { source = 1; if (online.isEmpty()) search() }, { Text("Online") })
                        }
                        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true,
                            label = { Text("Cari lagu atau penyanyi") })
                        if (source == 1) {
                            OutlinedTextField(clientId, { clientId = it; prefs.edit().putString("client", it).apply() },
                                Modifier.fillMaxWidth(), singleLine = true, label = { Text("Client ID Jamendo") })
                            Button({ search() }) { Text("Cari online") }
                        }
                        if (message.isNotEmpty()) Text(message, color = Color.Gray)
                        val shown = if (source == 0) locals.filter {
                            it.title.contains(query, true) || it.artist.contains(query, true)
                        } else online
                        LazyColumn(Modifier.fillMaxSize()) {
                            itemsIndexed(shown) { i, song ->
                                Row(Modifier.fillMaxWidth().clickable { play(shown, i) }.padding(vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically) {
                                    AsyncImage(song.art, null, Modifier.size(48.dp).clip(RoundedCornerShape(8.dp))
                                        .background(Color.DarkGray))
                                    Column(Modifier.padding(start = 12.dp).weight(1f)) {
                                        Text(song.title, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                            color = if (song.id == currentId) Color(0xFFE53935) else Color.White)
                                        Text(song.artist, fontSize = 12.sp, color = Color.Gray, maxLines = 1)
                                    }
                                    Text(clock(song.durationMs), fontSize = 12.sp)
                                }
                            }
                        }
                    }
                }
            }

            Slider(
                value = position.coerceIn(0, duration).toFloat(),
                onValueChange = { player.seekTo(it.toLong()) },
                valueRange = 0f..duration.coerceAtLeast(1).toFloat()
            )
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                Text(clock(position), fontSize = 12.sp)
                Text(clock(duration), fontSize = 12.sp)
            }
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceEvenly, Alignment.CenterVertically) {
                TextButton({ player.shuffleModeEnabled = !shuffle }) { Text(if (shuffle) "Acak ✓" else "Acak") }
                TextButton({ player.seekToPrevious() }) { Text("⏮", fontSize = 26.sp) }
                Button({ if (playing) player.pause() else player.play() }) { Text(if (playing) "Jeda" else "Putar") }
                TextButton({ player.seekToNext() }) { Text("⏭", fontSize = 26.sp) }
                TextButton({ player.repeatMode = (repeat + 1) % 3 }) {
                    Text(when (repeat) { Player.REPEAT_MODE_ONE -> "Ulang 1"; Player.REPEAT_MODE_ALL -> "Ulang ✓"; else -> "Ulang" })
                }
            }
        }
    }
}

@Composable
fun Lyrics(lines: List<Line>, position: Long, seek: (Long) -> Unit, pick: () -> Unit, canPick: Boolean) {
    if (lines.isEmpty()) {
        Column(Modifier.padding(top = 16.dp)) {
            Text("Belum ada lirik untuk lagu ini.")
            Button(pick, enabled = canPick) { Text("Pilih file .lrc") }
        }
        return
    }
    val active = lines.indexOfLast { it.timeMs <= position }
    val state = rememberLazyListState()
    LaunchedEffect(active) { if (active >= 0) state.animateScrollToItem((active - 4).coerceAtLeast(0)) }
    LazyColumn(Modifier.fillMaxSize().padding(top = 12.dp), state) {
        itemsIndexed(lines) { i, line ->
            if (line.text.isEmpty()) Spacer(Modifier.height(24.dp))
            else Text(
                line.text, fontSize = 18.sp,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(if (i == active) Color(0xFF5C1111) else Color.Transparent)
                    .clickable { seek(line.timeMs) }
                    .padding(horizontal = 12.dp, vertical = 4.dp)
            )
        }
    }
}
