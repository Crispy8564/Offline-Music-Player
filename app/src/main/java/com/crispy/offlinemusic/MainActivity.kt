package com.crispy.offlinemusic

import android.content.Context
import android.media.MediaPlayer
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.compose.ui.viewinterop.AndroidView
import android.graphics.Matrix
import android.view.Surface
import android.view.TextureView
import android.widget.FrameLayout
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.*
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.QueueMusic
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.launch
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream
import kotlin.math.sin

private data class Track(val uri: String, val title: String, val artist: String = "Unknown artist", val batchId: Long = 0L)

private class VideoWallpaperView(context: Context) : FrameLayout(context), TextureView.SurfaceTextureListener {
    private val texture = TextureView(context)
    private var player: MediaPlayer? = null
    private var videoUri: Uri? = null
    private var fitMode: String = "Fill screen"
    private var surface: Surface? = null

    init {
        clipChildren = true
        clipToPadding = true
        texture.surfaceTextureListener = this
        addView(texture, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    fun setVideo(uriText: String?, mode: String) {
        val nextUri = uriText?.takeIf { it.isNotBlank() }?.let(Uri::parse)
        val uriChanged = nextUri != videoUri
        videoUri = nextUri
        val modeChanged = mode != fitMode
        fitMode = mode
        if (uriChanged) {
            releasePlayer()
            if (texture.isAvailable) prepareVideo()
        } else if (modeChanged) {
            adjustVideoTransform()
        }
    }

    private fun prepareVideo() {
        val uri = videoUri ?: return
        val textureSurface = texture.surfaceTexture ?: return
        releasePlayer()
        surface = Surface(textureSurface)
        player = MediaPlayer().apply {
            setDataSource(context, uri)
            setSurface(surface)
            isLooping = true
            setVolume(0f, 0f)
            setOnVideoSizeChangedListener { _, _, _ -> adjustVideoTransform() }
            setOnPreparedListener {
                adjustVideoTransform()
                start()
            }
            setOnErrorListener { _, _, _ -> true }
            prepareAsync()
        }
    }

    private fun adjustVideoTransform() {
        val width = width.toFloat()
        val height = height.toFloat()
        val videoWidth = player?.videoWidth?.toFloat() ?: 0f
        val videoHeight = player?.videoHeight?.toFloat() ?: 0f
        if (width <= 0f || height <= 0f || videoWidth <= 0f || videoHeight <= 0f) return
        val sx = width / videoWidth
        val sy = height / videoHeight
        val matrix = Matrix()
        when (fitMode) {
            "Stretch to screen" -> matrix.setScale(sx, sy)
            "Fit entire video" -> {
                val scale = minOf(sx, sy)
                val dx = (width - videoWidth * scale) / 2f
                val dy = (height - videoHeight * scale) / 2f
                matrix.setScale(scale, scale)
                matrix.postTranslate(dx, dy)
            }
            else -> {
                val scale = maxOf(sx, sy)
                val dx = (width - videoWidth * scale) / 2f
                val dy = (height - videoHeight * scale) / 2f
                matrix.setScale(scale, scale)
                matrix.postTranslate(dx, dy)
            }
        }
        texture.setTransform(matrix)
    }

    private fun releasePlayer() {
        runCatching { player?.stop() }
        player?.release()
        player = null
        surface?.release()
        surface = null
    }

    override fun onSurfaceTextureAvailable(surfaceTexture: android.graphics.SurfaceTexture, width: Int, height: Int) {
        if (videoUri != null) prepareVideo()
    }
    override fun onSurfaceTextureSizeChanged(surfaceTexture: android.graphics.SurfaceTexture, width: Int, height: Int) = adjustVideoTransform()
    override fun onSurfaceTextureDestroyed(surfaceTexture: android.graphics.SurfaceTexture): Boolean {
        releasePlayer()
        return true
    }
    override fun onSurfaceTextureUpdated(surfaceTexture: android.graphics.SurfaceTexture) = Unit

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        adjustVideoTransform()
    }
    override fun onDetachedFromWindow() {
        releasePlayer()
        super.onDetachedFromWindow()
    }
}

class MainActivity : ComponentActivity() {
    private var player: MediaPlayer? = null
    private var queue: List<Uri> = emptyList()
    private var queueIndex = 0
    private var repeatQueue = false
    private var queueChanged: ((Boolean) -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { OfflineMusicScreen(this, ::playTrack, ::togglePlayback, ::startQueue, ::skipQueue, ::setQueueRepeat) }
    }

    private fun playTrack(uri: Uri, changed: (Boolean) -> Unit) {
        runCatching {
            player?.release()
            player = MediaPlayer().apply {
                setDataSource(this@MainActivity, uri)
                setOnCompletionListener { changed(false) }
                prepare()
                start()
            }
            changed(true)
        }.onFailure { changed(false) }
    }

    private fun startQueue(items: List<Uri>, shuffled: Boolean, repeat: Boolean, changed: (Boolean) -> Unit) {
        queue = if (shuffled) items.shuffled() else items
        queueIndex = 0
        repeatQueue = repeat
        queueChanged = changed
        playQueueItem()
    }

    private fun setQueueRepeat(enabled: Boolean) { repeatQueue = enabled }

    private fun skipQueue(direction: Int) {
        if (queue.isEmpty()) return
        val next = queueIndex + direction
        if (next !in queue.indices) {
            if (!repeatQueue) { player?.pause(); queueChanged?.invoke(false); return }
            queueIndex = if (next < 0) queue.lastIndex else 0
        } else queueIndex = next
        playQueueItem()
    }

    private fun playQueueItem() {
        val uri = queue.getOrNull(queueIndex) ?: return
        runCatching {
            player?.release()
            player = MediaPlayer().apply {
                setDataSource(this@MainActivity, uri)
                setOnCompletionListener { skipQueue(1) }
                prepare(); start()
            }
            queueChanged?.invoke(true)
        }.onFailure { queueChanged?.invoke(false) }
    }

    private fun togglePlayback(changed: (Boolean) -> Unit) {
        runCatching {
            if (player?.isPlaying == true) player?.pause() else player?.start()
            changed(player?.isPlaying == true)
        }.onFailure { changed(false) }
    }

    override fun onDestroy() {
        player?.release()
        player = null
        super.onDestroy()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OfflineMusicScreen(
    context: Context,
    playTrack: (Uri, (Boolean) -> Unit) -> Unit,
    togglePlayback: ((Boolean) -> Unit) -> Unit,
    startQueue: (List<Uri>, Boolean, Boolean, (Boolean) -> Unit) -> Unit,
    skipQueue: (Int) -> Unit,
    setQueueRepeat: (Boolean) -> Unit
) {
    val prefs = remember { context.getSharedPreferences("offline_music", Context.MODE_PRIVATE) }
    val tracks = remember {
        mutableStateListOf<Track>().apply {
            val saved = runCatching { JSONArray(prefs.getString("tracks", "[]")) }.getOrNull()
            if (saved != null) for (i in 0 until saved.length()) {
                val item = saved.optJSONObject(i) ?: continue
                add(Track(item.optString("uri"), item.optString("title"), item.optString("artist"), item.optLong("batchId", 0L)))
            }
        }
    }
    val favourites = remember {
        mutableStateListOf<String>().apply {
            val saved = runCatching { JSONArray(prefs.getString("favourites", "[]")) }.getOrNull()
            if (saved != null) for (i in 0 until saved.length()) add(saved.optString(i))
        }
    }
    val playlists = remember {
        mutableStateMapOf<String, MutableList<String>>().apply {
            val saved = runCatching { JSONObject(prefs.getString("playlists", "{}")) }.getOrNull()
            if (saved != null) {
                val keys = saved.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val arr = saved.optJSONArray(key) ?: JSONArray()
                    put(key, MutableList(arr.length()) { i -> arr.optString(i) })
                }
            }
        }
    }
    var selectedTab by remember { mutableStateOf("Songs") }
    var backgroundVideoUri by remember { mutableStateOf(prefs.getString("background_video_uri", null)) }
    var backgroundVideoFit by remember { mutableStateOf(prefs.getString("background_video_fit", "Fill screen") ?: "Fill screen") }
    var selectedTheme by remember { mutableStateOf(prefs.getString("app_theme", "Midnight Glass") ?: "Midnight Glass") }
    var selectedBackdrop by remember { mutableStateOf(prefs.getString("app_backdrop", "Aurora") ?: "Aurora") }
    var selectedAccentName by remember { mutableStateOf(prefs.getString("app_accent", "Ice Blue") ?: "Ice Blue") }
    var glassStrength by remember { mutableFloatStateOf(prefs.getFloat("glass_strength", 0.42f)) }
    var glowStrength by remember { mutableFloatStateOf(prefs.getFloat("glow_strength", 0.55f)) }
    val backdropTransition = rememberInfiniteTransition(label = "ambient background")
    val backdropMotion by backdropTransition.animateFloat(initialValue = 0f, targetValue = 1f, animationSpec = infiniteRepeatable(animation = tween(durationMillis = 6500), repeatMode = RepeatMode.Restart), label = "background drift")
    var current by remember { mutableStateOf<Track?>(null) }
    var playing by remember { mutableStateOf(false) }
    var showFullPlayer by remember { mutableStateOf(false) }
    var playerRepeat by remember { mutableStateOf(false) }
    var search by remember { mutableStateOf("") }
    var showCreate by remember { mutableStateOf(false) }
    var playlistName by remember { mutableStateOf("") }
    var addSongsToPlaylist by remember { mutableStateOf<String?>(null) }
    val selectedTrackUris = remember { mutableStateListOf<String>() }
    var shuffle by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var discoveryResults by remember { mutableStateOf<List<ArchiveTrack>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun saveTracks() {
        val array = JSONArray()
        tracks.forEach { array.put(JSONObject().put("uri", it.uri).put("title", it.title).put("artist", it.artist).put("batchId", it.batchId)) }
        prefs.edit().putString("tracks", array.toString()).apply()
    }
    fun saveFavourites() {
        val array = JSONArray()
        favourites.forEach { array.put(it) }
        prefs.edit().putString("favourites", array.toString()).apply()
    }
    fun savePlaylists() {
        val obj = JSONObject()
        playlists.forEach { (name, songs) -> obj.put(name, JSONArray(songs)) }
        prefs.edit().putString("playlists", obj.toString()).apply()
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        val batchId = System.currentTimeMillis()
        uris.forEach { uri ->
            runCatching { context.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            if (tracks.none { it.uri == uri.toString() }) {
                var name = "Audio track"
                context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                    val column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (cursor.moveToFirst() && column >= 0) name = cursor.getString(column) ?: name
                }
                tracks.add(Track(uri.toString(), name.substringBeforeLast('.'), batchId = batchId))
            }
        }
        saveTracks()
        if (uris.isNotEmpty()) message = "Added ${uris.size} file(s) to your library"
    }

    val videoBackgroundPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                backgroundVideoUri = uri.toString()
                prefs.edit().putString("background_video_uri", uri.toString()).apply()
                message = "Video background saved. It will loop silently behind the player."
            }.onFailure { message = "Couldn't save that video. Please choose another file." }
        }
    }

    val spotifyImportPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                message = "Importing Spotify playlists…"
                try {
                    runCatching { context.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                    val imported = importSpotifyPlaylists(context, uri)
                    if (imported.isEmpty()) {
                        message = "No playlists found. Choose the Spotify playlist JSON file or the original Spotify data ZIP."
                    } else {
                        imported.forEach { (name, songs) ->
                            // Re-importing the same playlist replaces its older, incorrectly parsed version.
                            playlists[name] = songs.toMutableList()
                        }
                        savePlaylists()
                        message = "Imported ${imported.size} Spotify playlist(s). Song lists are saved in your app."
                    }
                } catch (e: Exception) {
                    message = "Import failed: ${e.message ?: "Please select your Spotify data ZIP or playlist JSON."}"
                }
            }
        }
    }

    val audioZipPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                message = "Importing songs from ZIP…"
                try {
                    val importedTracks = importAudioZip(context, uri)
                    var added = 0
                    importedTracks.forEach { track ->
                        val exists = tracks.any {
                            normaliseTrackText(it.title) == normaliseTrackText(track.title) &&
                                normaliseTrackText(it.artist) == normaliseTrackText(track.artist)
                        }
                        if (!exists) {
                            tracks.add(track)
                            added++
                        }
                    }
                    saveTracks()
                    message = "Imported $added song(s) from ZIP. Your playlist will now match the songs that are available."
                } catch (e: Exception) {
                    message = "ZIP import failed: ${e.message ?: "Choose a ZIP containing MP3 files."}"
                }
            }
        }
    }

    val visibleTracks = tracks.filter { it.title.contains(search, true) || it.artist.contains(search, true) }
    val themeBackground = when (selectedTheme) { "Mono Glass" -> Color(0xFF080808); "Arctic Glass" -> Color(0xFF101820); "Aurora Glass" -> Color(0xFF101426); "White Christmas" -> Color(0xFF0B1728); "Ocean Glass" -> Color(0xFF061B2B); "Sunset Glass" -> Color(0xFF261326); "Forest Glass" -> Color(0xFF071B16); "Lavender Glass" -> Color(0xFF171329); "Crimson Glass" -> Color(0xFF1B0B13); "Rose Glass" -> Color(0xFF24121D); "Sapphire Glass" -> Color(0xFF08162B); "Copper Glass" -> Color(0xFF24170F); "Pink Glass" -> Color(0xFF241321); "Teal Glass" -> Color(0xFF071F20); "Amethyst Glass" -> Color(0xFF1C1230); else -> Color(0xFF090D17) }
    val themeSurface = when (selectedTheme) { "Mono Glass" -> Color(0xFF202020); "Arctic Glass" -> Color(0xFF1D2A34); "Aurora Glass" -> Color(0xFF20213A); "White Christmas" -> Color(0xFF263B55); "Ocean Glass" -> Color(0xFF12384A); "Sunset Glass" -> Color(0xFF49263A); "Forest Glass" -> Color(0xFF183D31); "Lavender Glass" -> Color(0xFF302747); "Crimson Glass" -> Color(0xFF492033); "Rose Glass" -> Color(0xFF51283B); "Sapphire Glass" -> Color(0xFF17385E); "Copper Glass" -> Color(0xFF563820); "Pink Glass" -> Color(0xFF55304D); "Teal Glass" -> Color(0xFF15504D); "Amethyst Glass" -> Color(0xFF49336B); else -> Color(0xFF171F30) }
    val accentChoices = listOf("Ice Blue" to Color(0xFFBFD8FF), "Violet" to Color(0xFFC7A8FF), "Rose" to Color(0xFFFFB7D5), "Mint" to Color(0xFF9FE8D1), "Amber" to Color(0xFFFFD39A), "White" to Color(0xFFF4F6FF))
    val isChristmas = selectedTheme == "White Christmas" || selectedBackdrop == "Christmas"
    val themeAccent = if (isChristmas) Color(0xFFF3FAFF) else accentChoices.firstOrNull { it.first == selectedAccentName }?.second ?: Color(0xFFDDE7FF)
    val backdropColors = when (selectedBackdrop) { "Nebula" -> listOf(Color(0xFF080A18), Color(0xFF252044), Color(0xFF101A32)); "Deep Space" -> listOf(Color(0xFF03060D), Color(0xFF142238), Color(0xFF080F1E)); "Rose Haze" -> listOf(Color(0xFF100B18), Color(0xFF382238), Color(0xFF20182C)); "Emerald Night" -> listOf(Color(0xFF06120F), Color(0xFF183B37), Color(0xFF101D2B)); "Christmas" -> listOf(Color(0xFF09172B), Color(0xFF284B70), Color(0xFFB8D4E8), Color(0xFF10243C)); "Ocean" -> listOf(Color(0xFF031521), Color(0xFF08718A), Color(0xFF123B67)); "Sunset" -> listOf(Color(0xFF1B1024), Color(0xFF9B455E), Color(0xFFE99A71)); "Forest" -> listOf(Color(0xFF04140F), Color(0xFF1F6248), Color(0xFF183A38)); "Lavender" -> listOf(Color(0xFF151027), Color(0xFF65518A), Color(0xFF31264C)); "Crimson" -> listOf(Color(0xFF160811), Color(0xFF772B42), Color(0xFF32162B)); else -> listOf(Color(0xFF070B17), Color(0xFF27375A), Color(0xFF29234B)) }
    val backdropBrush = Brush.linearGradient(backdropColors)
    val glassPanel = (if (isChristmas) Color(0xFFEAF6FF) else Color(0xFFB9C9E8)).copy(alpha = if (isChristmas) (glassStrength * 0.58f).coerceIn(0.16f, 0.48f) else glassStrength)
    val glowTint = (if (isChristmas) Color(0xFFDDF2FF) else themeAccent).copy(alpha = glowStrength * 0.24f)

    MaterialTheme(colorScheme = darkColorScheme(
        primary = themeAccent, background = themeBackground,
        surface = themeSurface, onBackground = Color(0xFFF7F9FF),
        onSurface = Color(0xFFF7F9FF)
    )) {
        Scaffold(
            containerColor = Color.Transparent,
            topBar = {
                TopAppBar(
                    title = {
                        Column {
                            Text("Offline Music", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold, letterSpacing = 0.2.sp)
                            Text("Your music. No connection needed.", style = MaterialTheme.typography.bodySmall, color = Color(0xFFB9C3D8))
                        }
                    },
                    actions = { IconButton(onClick = { picker.launch(arrayOf("audio/mpeg", "audio/*")) }) { Icon(Icons.Default.Add, "Import music", tint = Color(0xFFDDE7FF)) } },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent)
                )
            },
            bottomBar = {
                Column {
                    current?.let { track ->
                        Row(Modifier.fillMaxWidth().background(Brush.horizontalGradient(listOf(Color(0xDD34425F), Color(0xDD1B263C))), RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp)).clickable { showFullPlayer = true }.padding(horizontal = 20.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(track.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                                Text(track.artist, style = MaterialTheme.typography.labelSmall, color = Color.Gray)
                            }
                            IconButton(onClick = { togglePlayback { playing = it } }) {
                                Icon(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow, "Play or pause", tint = Color(0xFFEAF1FF))
                            }
                        }
                    }
                    NavigationBar(containerColor = if (isChristmas) Color(0xDDDAEAF6) else Color(0xEE111A2B)) {
                        listOf("Songs", "Playlists", "Discover", "Settings").forEach { tab ->
                            NavigationBarItem(
                                selected = selectedTab == tab, onClick = { if (selectedTab != tab) search = ""; selectedTab = tab },
                                colors = NavigationBarItemDefaults.colors(selectedIconColor = if (isChristmas) Color(0xFF18324B) else themeAccent, selectedTextColor = if (isChristmas) Color(0xFF18324B) else themeAccent, indicatorColor = if (isChristmas) Color(0xCCF7FCFF) else Color(0x334B5D7A), unselectedIconColor = if (isChristmas) Color(0xFFEAF6FF) else Color(0xFFB9C3D8), unselectedTextColor = if (isChristmas) Color(0xFFEAF6FF) else Color(0xFFB9C3D8)),
                                icon = { Icon(when (tab) { "Playlists" -> Icons.Default.QueueMusic; "Settings" -> Icons.Default.Settings; "Discover" -> Icons.Default.FolderOpen; else -> Icons.Default.PlayArrow }, tab) },
                                label = { Text(tab) }
                            )
                        }
                    }
                }
            }
        ) { padding ->
            Box(Modifier.fillMaxSize()) {
                if (!backgroundVideoUri.isNullOrBlank()) {
                    AndroidView(
                        factory = { VideoWallpaperView(it) },
                        update = { view -> view.setVideo(backgroundVideoUri, backgroundVideoFit) },
                        modifier = Modifier.fillMaxSize()
                    )
                    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = (0.18f + glassStrength * 0.22f).coerceIn(0.18f, 0.42f))))
                }
                Column(Modifier.fillMaxSize().then(if (backgroundVideoUri.isNullOrBlank()) Modifier.background(backdropBrush) else Modifier.background(Color.Transparent)).drawBehind {
                if (backgroundVideoUri.isNullOrBlank() && isChristmas) {
                    // Distant snowy fir forest: each tree has a trunk and several distinct branch tiers.
                    fun firTree(cx: Float, base: Float, height: Float, width: Float, shade: Color, snow: Color, alpha: Float) {
                        drawRect(Color(0xFF263D52).copy(alpha = alpha), topLeft = Offset(cx - width * 0.055f, base - height * 0.12f), size = androidx.compose.ui.geometry.Size(width * 0.11f, height * 0.16f))
                        for (tier in 0..3) {
                            val top = base - height * (0.98f - tier * 0.205f)
                            val half = width * (0.16f + tier * 0.105f)
                            val bottom = top + height * 0.34f
                            val branches = Path().apply {
                                moveTo(cx, top)
                                lineTo(cx - half * 0.38f, top + height * 0.17f)
                                lineTo(cx - half * 0.78f, bottom - height * 0.035f)
                                lineTo(cx - half, bottom)
                                lineTo(cx - half * 0.30f, bottom - height * 0.035f)
                                lineTo(cx, bottom + height * 0.015f)
                                lineTo(cx + half * 0.30f, bottom - height * 0.035f)
                                lineTo(cx + half, bottom)
                                lineTo(cx + half * 0.78f, bottom - height * 0.035f)
                                lineTo(cx + half * 0.38f, top + height * 0.17f)
                                close()
                            }
                            drawPath(branches, shade.copy(alpha = alpha))
                            // Snow rests along the upper edges of each branch tier.
                            val snowLine = Path().apply {
                                moveTo(cx - half * 0.88f, bottom - height * 0.015f)
                                quadraticTo(cx - half * 0.48f, bottom - height * 0.10f, cx, bottom + height * 0.005f)
                                quadraticTo(cx + half * 0.48f, bottom - height * 0.10f, cx + half * 0.88f, bottom - height * 0.015f)
                            }
                            drawPath(snowLine, snow.copy(alpha = alpha * 0.96f), style = androidx.compose.ui.graphics.drawscope.Stroke(width = (height * 0.018f).coerceAtLeast(1.dp.toPx()), cap = androidx.compose.ui.graphics.StrokeCap.Round))
                        }
                    }
                    // Layered trees create depth; foreground trees are larger and darker.
                    for (i in 0..13) {
                        val x = size.width * (i / 13f) + if (i % 2 == 0) -12.dp.toPx() else 8.dp.toPx()
                        val h = size.height * (0.22f + (i % 4) * 0.035f)
                        val y = size.height * (0.84f + (i % 3) * 0.035f)
                        firTree(x, y, h, h * 0.62f, Color(0xFF41627F), Color(0xFFEAF5FF), 0.62f)
                    }
                    for (i in 0..8) {
                        val x = size.width * (i / 8f) + if (i % 2 == 0) 4.dp.toPx() else -10.dp.toPx()
                        val h = size.height * (0.35f + (i % 3) * 0.055f)
                        val y = size.height * (0.98f + (i % 2) * 0.015f)
                        firTree(x, y, h, h * 0.62f, Color(0xFF102B46), Color(0xFFF7FCFF), 0.96f)
                    }
                    // Snowflakes travel from above the screen to below it every few seconds.
                    repeat(150) { i ->
                        val x = ((i * 0.6180339f) % 1f) * size.width
                        val speed = 0.72f + (i % 9) * 0.16f
                        val y = ((i * 0.173f + backdropMotion * speed) % 1f) * size.height
                        val sway = sin((backdropMotion * 6.28318f * 2f + i * 0.73f).toDouble()).toFloat() * (3.dp.toPx() + (i % 5) * 1.7.dp.toPx())
                        val radius = (1.1f + (i % 5) * 0.62f).dp.toPx()
                        val centre = Offset(x + sway, y)
                        val alpha = 0.62f + (i % 4) * 0.09f
                        drawCircle(Color.White.copy(alpha = alpha), radius, centre)
                        if (i % 4 == 0) {
                            for (arm in 0..2) {
                                val angle = arm * 1.0472f
                                val dx = kotlin.math.cos(angle.toDouble()).toFloat() * radius * 2.3f
                                val dy = kotlin.math.sin(angle.toDouble()).toFloat() * radius * 2.3f
                                drawLine(Color.White.copy(alpha = alpha), Offset(centre.x - dx, centre.y - dy), Offset(centre.x + dx, centre.y + dy), strokeWidth = 0.9.dp.toPx())
                            }
                        }
                    }
                    drawRect(Brush.verticalGradient(listOf(Color(0x223C5875), Color.Transparent, Color(0xCC071629))))
                } else if (backgroundVideoUri.isNullOrBlank()) {
                    repeat(24) { i ->
                        val x = ((i * 0.6180339f) % 1f) * size.width
                        val y = (((i * 0.137f) + backdropMotion * 0.12f) % 1f) * size.height
                        val pulse = 0.5f + 0.5f * sin((backdropMotion * 6.28318f + i).toDouble()).toFloat()
                        drawCircle(color = themeAccent.copy(alpha = 0.035f + pulse * 0.055f), radius = 2.dp.toPx() + pulse * 2.dp.toPx(), center = Offset(x, y))
                    }
                }
                if (backgroundVideoUri.isNullOrBlank()) {
                    drawCircle(color = glowTint, radius = size.minDimension * 0.62f, center = Offset(size.width * (0.25f + backdropMotion * 0.18f), size.height * 0.18f))
                }
            }.padding(padding).padding(horizontal = 18.dp).animateContentSize()) {
                Spacer(Modifier.height(18.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(if (selectedTab == "Songs") "LIBRARY" else selectedTab.uppercase(), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, letterSpacing = 1.4.sp, modifier = Modifier.weight(1f))
                    if (selectedTab == "Playlists") FilledTonalIconButton(onClick = { showCreate = true }) { Icon(Icons.Default.Add, "Create playlist") }
                }
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                        value = search, onValueChange = { search = it },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text(if (selectedTab == "Discover") "Search free music" else "Find a track or artist") },
                        leadingIcon = { Icon(Icons.Default.FolderOpen, null, tint = Color(0xFFEAF1FF)) },
                        singleLine = true, shape = RoundedCornerShape(18.dp)
                    )
                Spacer(Modifier.height(10.dp))
                if (selectedTab == "Discover") {
                    Text("MUSIC DISCOVERY", color = Color(0xFFEAF1FF), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                    Text("Search by song title or artist. Results appear right here — no external website needed. Internet connection required.", color = Color(0xFFB9C3D8), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 5.dp, bottom = 10.dp))
                    Button(
                        onClick = {
                            if (search.isBlank()) message = "Enter a song title or artist first."
                            else scope.launch {
                                searching = true
                                message = "Searching free music…"
                                try {
                                    val report = FreeMusicArchive.search(search)
                                    discoveryResults = report.tracks
                                    message = if (report.tracks.isNotEmpty()) "Found ${report.tracks.size} authorised download(s)." else if (report.catalogueItems == 0) "The catalogue returned no results. Try a shorter title or artist." else if (report.licensedItems == 0) "Found ${report.catalogueItems} catalogue item(s), but none showed a supported free-use licence." else "Found ${report.licensedItems} licensed item(s), but no MP3 files were available."
                                } catch (e: Exception) {
                                    message = "Search failed: ${e.message ?: "Please try again."}"
                                } finally { searching = false }
                            }
                        },
                        enabled = !searching,
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFEAF1FF), contentColor = Color.Black)
                    ) { Text(if (searching) "SEARCHING…" else "SEARCH MUSIC", fontWeight = FontWeight.Bold) }
                    LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
                        items(discoveryResults, key = { it.identifier + it.fileName }) { result ->
                            Card(
                                Modifier.fillMaxWidth().padding(vertical = 9.dp),
                                shape = RoundedCornerShape(18.dp),
                                colors = CardDefaults.cardColors(containerColor = glassPanel)
                            ) {
                                Column(Modifier.padding(14.dp)) {
                                    Text(result.title, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    Text(result.creator, color = Color.Gray, style = MaterialTheme.typography.bodySmall)
                                    Text("Licence: ${result.licenseUrl.substringAfterLast('/').uppercase()}", color = Color(0xFFEAF1FF), style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 5.dp))
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                        TextButton(onClick = {
                                            scope.launch {
                                                message = "Downloading ${result.title}…"
                                                try {
                                                    val uri = FreeMusicArchive.download(context, result)
                                                    if (tracks.none { it.uri == uri.toString() }) {
                                                        tracks.add(Track(uri.toString(), result.title, result.creator))
                                                        saveTracks()
                                                    }
                                                    message = "Downloaded ${result.title} to Music/Offline Music"
                                                } catch (e: Exception) {
                                                    message = "Download failed: ${e.message ?: "Please try again."}"
                                                }
                                            }
                                        }) {
                                            Icon(Icons.Default.Add, null, tint = Color(0xFFEAF1FF))
                                            Text("DOWNLOAD", color = Color(0xFFEAF1FF), fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else if (selectedTab == "Settings") {
                    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        Text("APP THEMES", color = themeAccent, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge, letterSpacing = 1.5.sp)
                        Text("Choose the look of your music player. Your choice is saved automatically.", color = Color(0xFFB9C3D8), style = MaterialTheme.typography.bodyMedium)
                        val themeOptions = listOf(
                            Triple("Midnight Glass", "Deep navy glass with cool blue highlights", listOf(Color(0xFF101A2D), Color(0xFF34425F), Color(0xFFDDE7FF))),
                            Triple("Mono Glass", "Black, charcoal and clean white frosted glass", listOf(Color(0xFF080808), Color(0xFF303030), Color(0xFFF5F5F5))),
                            Triple("Arctic Glass", "Icy charcoal with pale silver-blue accents", listOf(Color(0xFF101820), Color(0xFF344B5A), Color(0xFFBDEBFF))),
                            Triple("Aurora Glass", "Midnight purple with soft violet highlights", listOf(Color(0xFF101426), Color(0xFF40365F), Color(0xFFC6B7FF))),
                            Triple("White Christmas", "Snowy fir forest, silver frost and falling snowflakes", listOf(Color(0xFF0B1C31), Color(0xFFBFD9EC), Color(0xFFF8FCFF))),
                            Triple("Ocean Glass", "Deep ocean blue with bright aqua highlights", listOf(Color(0xFF061B2B), Color(0xFF12617A), Color(0xFF8DEBFF))),
                            Triple("Sunset Glass", "Warm dusk gradients with coral and peach accents", listOf(Color(0xFF261326), Color(0xFF8B4660), Color(0xFFFFB98E))),
                            Triple("Forest Glass", "Dark evergreen tones with fresh mint highlights", listOf(Color(0xFF071B16), Color(0xFF245B48), Color(0xFF9BE6C1))),
                            Triple("Lavender Glass", "Soft violet haze with pale lilac glass", listOf(Color(0xFF171329), Color(0xFF514477), Color(0xFFE1D2FF))),
                            Triple("Crimson Glass", "Rich dark red with clean ruby highlights", listOf(Color(0xFF1B0B13), Color(0xFF65243A), Color(0xFFFFA9BD))),
                            Triple("Rose Glass", "Soft rosewood tones with blush highlights", listOf(Color(0xFF24121D), Color(0xFF87445D), Color(0xFFFFC2D5))),
                            Triple("Sapphire Glass", "Deep sapphire blue with electric ice accents", listOf(Color(0xFF08162B), Color(0xFF24558B), Color(0xFF9CCBFF))),
                            Triple("Copper Glass", "Dark copper and bronze with warm highlights", listOf(Color(0xFF24170F), Color(0xFF81532F), Color(0xFFFFD2A1))),
                            Triple("Pink Glass", "Modern dark pink glass with bright rose accents", listOf(Color(0xFF241321), Color(0xFF854C78), Color(0xFFFFBDEB))),
                            Triple("Teal Glass", "Deep teal with clean aqua highlights", listOf(Color(0xFF071F20), Color(0xFF23736E), Color(0xFF9AF2E7))),
                            Triple("Amethyst Glass", "Rich amethyst purple with lilac glow", listOf(Color(0xFF1C1230), Color(0xFF634A91), Color(0xFFE0C9FF)))
                        )
                        themeOptions.forEach { option ->
                            val chosen = selectedTheme == option.first
                            Card(Modifier.fillMaxWidth().clickable {
                                selectedTheme = option.first
                                val themeMood = when (option.first) {
                                    "White Christmas" -> "Christmas"
                                    "Ocean Glass" -> "Ocean"
                                    "Sunset Glass" -> "Sunset"
                                    "Forest Glass" -> "Forest"
                                    "Lavender Glass" -> "Lavender"
                                    "Crimson Glass" -> "Crimson"
                                    "Mono Glass" -> "Deep Space"
                                    "Arctic Glass" -> "Aurora"
                                    "Aurora Glass" -> "Nebula"
                                    else -> "Aurora"
                                }
                                selectedBackdrop = themeMood
                                selectedAccentName = when (option.first) {
                                    "White Christmas", "Mono Glass" -> "White"
                                    "Ocean Glass", "Arctic Glass" -> "Ice Blue"
                                    "Sunset Glass", "Crimson Glass" -> "Rose"
                                    "Forest Glass" -> "Mint"
                                    "Lavender Glass", "Aurora Glass" -> "Violet"
                                    else -> selectedAccentName
                                }
                                if (option.first == "White Christmas") {
                                    glassStrength = 0.48f
                                    glowStrength = 0.72f
                                }
                                prefs.edit().putString("app_backdrop", themeMood).putString("app_accent", selectedAccentName)
                                    .putFloat("glass_strength", glassStrength).putFloat("glow_strength", glowStrength)
                                    .putString("app_theme", option.first).apply()
                                message = "${option.first} theme applied."
                            }, shape = RoundedCornerShape(24.dp),
                                colors = CardDefaults.cardColors(containerColor = if (chosen) themeSurface.copy(alpha = 0.96f) else glassPanel),
                                border = androidx.compose.foundation.BorderStroke(if (chosen) 2.dp else 1.dp, if (chosen) themeAccent else Color(0x667D8CA8))) {
                                Row(Modifier.fillMaxWidth().padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                        option.third.forEach { swatch -> Box(Modifier.size(25.dp).background(swatch, CircleShape)) }
                                    }
                                    Spacer(Modifier.width(14.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(option.first, fontWeight = FontWeight.SemiBold, color = Color.White)
                                        Text(option.second, color = Color(0xFFB9C3D8), style = MaterialTheme.typography.bodySmall)
                                    }
                                    if (chosen) Text("✓", color = themeAccent, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleLarge)
                                }
                            }
                        }
                        Text("VIDEO WALLPAPER", color = themeAccent, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge, letterSpacing = 1.5.sp, modifier = Modifier.padding(top = 14.dp))
                        Text("Use a video saved on your phone as a silent, continuously looping background. MP4 is recommended.", color = Color(0xFFB9C3D8), style = MaterialTheme.typography.bodySmall)
                        OutlinedButton(onClick = { videoBackgroundPicker.launch(arrayOf("video/*")) }, modifier = Modifier.fillMaxWidth()) {
                            Icon(Icons.Default.FolderOpen, null); Spacer(Modifier.width(8.dp)); Text(if (backgroundVideoUri.isNullOrBlank()) "CHOOSE VIDEO BACKGROUND" else "CHANGE VIDEO BACKGROUND")
                        }
                        if (!backgroundVideoUri.isNullOrBlank()) {
                            Text("A video wallpaper is selected", color = Color(0xFFEAF1FF), style = MaterialTheme.typography.bodySmall)
                            OutlinedButton(onClick = {
                                backgroundVideoUri = null
                                prefs.edit().remove("background_video_uri").apply()
                                message = "Video background removed."
                            }, modifier = Modifier.fillMaxWidth()) { Text("REMOVE VIDEO · USE ANIMATED THEME") }
                        }
                        if (!backgroundVideoUri.isNullOrBlank()) {
                            Text("VIDEO FIT", color = themeAccent, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge, letterSpacing = 1.5.sp, modifier = Modifier.padding(top = 12.dp))
                            Text("Choose how the video fills your screen. Stretch can change the shape of people or objects.", color = Color(0xFFB9C3D8), style = MaterialTheme.typography.bodySmall)
                            listOf("Fill screen", "Stretch to screen", "Fit entire video").forEach { mode ->
                                Row(
                                    Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                                        .background(if (backgroundVideoFit == mode) glassPanel else Color(0x332C3850))
                                        .clickable {
                                            backgroundVideoFit = mode
                                            prefs.edit().putString("background_video_fit", mode).apply()
                                        }.padding(14.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(mode, color = Color.White, fontWeight = FontWeight.Medium)
                                        Text(when (mode) {
                                            "Stretch to screen" -> "Fills the full height and width, even if proportions change"
                                            "Fit entire video" -> "Shows the whole video with possible empty bars"
                                            else -> "Fills the screen while keeping proportions; edges may be cropped"
                                        }, color = Color(0xFFB9C3D8), style = MaterialTheme.typography.bodySmall)
                                    }
                                    if (backgroundVideoFit == mode) Text("✓", color = themeAccent, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                        Text("ATMOSPHERE", color = themeAccent, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge, letterSpacing = 1.5.sp, modifier = Modifier.padding(top = 14.dp))
                        Text("Choose a background mood", color = Color(0xFFB9C3D8), style = MaterialTheme.typography.bodySmall)
                        listOf("Aurora", "Nebula", "Deep Space", "Rose Haze", "Emerald Night", "Christmas", "Ocean", "Sunset", "Forest", "Lavender", "Crimson").forEach { mood ->
                            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(if (selectedBackdrop == mood) glassPanel else Color(0x332C3850)).clickable {
                                selectedBackdrop = mood
                                prefs.edit().putString("app_backdrop", mood).apply()
                            }.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(if (mood == "Christmas") "White Christmas Forest" else mood, color = Color.White, modifier = Modifier.weight(1f), fontWeight = FontWeight.Medium)
                                if (selectedBackdrop == mood) Text("✓", color = themeAccent, fontWeight = FontWeight.Bold)
                            }
                        }
                        Text("ACCENT COLOUR", color = themeAccent, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge, letterSpacing = 1.5.sp)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            accentChoices.forEach { choice ->
                                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.clickable {
                                    selectedAccentName = choice.first
                                    prefs.edit().putString("app_accent", choice.first).apply()
                                }) {
                                    Box(Modifier.size(32.dp).background(choice.second, CircleShape), contentAlignment = Alignment.Center) {
                                        if (selectedAccentName == choice.first) Text("✓", color = Color(0xFF111827), fontWeight = FontWeight.Bold)
                                    }
                                    Text(choice.first, color = Color(0xFFB9C3D8), style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                        Text("GLASS OPACITY", color = themeAccent, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge)
                        Slider(value = glassStrength, onValueChange = { glassStrength = it; prefs.edit().putFloat("glass_strength", it).apply() }, valueRange = 0.18f..0.72f)
                        Text("AMBIENT GLOW", color = themeAccent, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge)
                        Slider(value = glowStrength, onValueChange = { glowStrength = it; prefs.edit().putFloat("glow_strength", it).apply() }, valueRange = 0.05f..1f)
                        Text("LIBRARY & IMPORT", color = themeAccent, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge, letterSpacing = 1.5.sp, modifier = Modifier.padding(top = 12.dp))
                        OutlinedButton(onClick = { picker.launch(arrayOf("audio/mpeg", "audio/*")) }, modifier = Modifier.fillMaxWidth()) {
                            Icon(Icons.Default.Add, null); Spacer(Modifier.width(8.dp)); Text("IMPORT MUSIC")
                        }
                        OutlinedButton(onClick = { spotifyImportPicker.launch(arrayOf("application/zip", "application/json", "text/*", "*/*")) }, modifier = Modifier.fillMaxWidth()) {
                            Icon(Icons.Default.FolderOpen, null); Spacer(Modifier.width(8.dp)); Text("IMPORT SPOTIFY PLAYLIST")
                        }
                        OutlinedButton(onClick = { audioZipPicker.launch(arrayOf("application/zip", "application/x-zip-compressed", "*/*")) }, modifier = Modifier.fillMaxWidth()) {
                            Icon(Icons.Default.FolderOpen, null); Spacer(Modifier.width(8.dp)); Text("IMPORT SONGS FROM ZIP")
                        }
                        Text("${tracks.size} songs in your library · ${playlists.size} playlists", color = Color(0xFFB9C3D8), style = MaterialTheme.typography.bodySmall)
                    }
                } else if (selectedTab == "Playlists") {
                    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { spotifyImportPicker.launch(arrayOf("application/zip", "application/json", "text/*", "*/*")) }, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Default.FolderOpen, null); Spacer(Modifier.width(6.dp)); Text("IMPORT SPOTIFY")
                        }
                        OutlinedButton(onClick = { showCreate = true }) {
                            Icon(Icons.Default.Add, null); Text("NEW")
                        }
                    }
                    OutlinedButton(
                        onClick = { audioZipPicker.launch(arrayOf("application/zip", "application/x-zip-compressed", "*/*")) },
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp)
                    ) {
                        Icon(Icons.Default.FolderOpen, null)
                        Spacer(Modifier.width(8.dp))
                        Text("IMPORT SONGS FROM ZIP")
                    }
                    Text(
                        "Spotify imports bring in playlist names and track details. To play a song offline, its audio file must also be on your phone — import your MP3s above and matching tracks become playable here.",
                        color = Color(0xFF9BA3AD), style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(bottom = 8.dp)
                    )
                    val playlistRepeat = remember { mutableStateOf(false) }
                    if (playlists.isEmpty()) EmptyState("No playlists yet", "Import a Spotify playlist or create one.")
                    else playlists.keys.toList().forEach { name ->
                        val songs = playlists[name].orEmpty()
                        val playableCount = songs.count { song ->
                            val title = song.substringBefore(" — ").trim()
                            val artist = song.substringAfter(" — ", "").trim()
                            tracks.any { local ->
                                normaliseTrackText(local.title) == normaliseTrackText(title) &&
                                    (artist.isBlank() || artist.equals("Unknown artist", true) ||
                                     normaliseTrackText(local.artist) == normaliseTrackText(artist))
                            }
                        }
                        Card(Modifier.fillMaxWidth().padding(vertical = 9.dp), shape = RoundedCornerShape(25.dp), colors = CardDefaults.cardColors(containerColor = glassPanel)) {
                            Column(Modifier.padding(20.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Default.QueueMusic, null, tint = Color(0xFFEAF1FF))
                                    Spacer(Modifier.width(12.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(name, fontWeight = FontWeight.SemiBold)
                                        Text("$playableCount of ${songs.size} ready to play", color = Color(0xFFEAF1FF), style = MaterialTheme.typography.labelSmall)
                                    }
                                    Text("${songs.size}", color = Color.Gray)
                                }
                                val playableTracks = songs.mapNotNull { song ->
                                    val title = song.substringBefore(" — ").trim()
                                    val artist = song.substringAfter(" — ", "").trim()
                                    tracks.firstOrNull { local ->
                                        normaliseTrackText(local.title) == normaliseTrackText(title) &&
                                            (artist.isBlank() || artist.equals("Unknown artist", true) ||
                                             normaliseTrackText(local.artist) == normaliseTrackText(artist))
                                    }
                                }.distinctBy { it.uri }
                                Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(onClick = { if (playableTracks.isNotEmpty()) { current = playableTracks.first(); startQueue(playableTracks.map { Uri.parse(it.uri) }, false, playlistRepeat.value) { playing = it } } },
                                        enabled = playableTracks.isNotEmpty(), modifier = Modifier.weight(1f),
                                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFEAF1FF), contentColor = Color.Black)) {
                                        Icon(Icons.Default.PlayArrow, null); Text("PLAY ALL")
                                    }
                                    OutlinedButton(onClick = { if (playableTracks.isNotEmpty()) { current = playableTracks.first(); startQueue(playableTracks.map { Uri.parse(it.uri) }, true, playlistRepeat.value) { playing = it } } },
                                        enabled = playableTracks.isNotEmpty(), modifier = Modifier.weight(1f)) {
                                        Icon(Icons.Default.Shuffle, null); Text("SHUFFLE")
                                    }
                                }
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text("Repeat playlist", modifier = Modifier.weight(1f), color = Color.Gray)
                                    Switch(checked = playlistRepeat.value, onCheckedChange = { playlistRepeat.value = it; setQueueRepeat(it) })
                                }
                                val missingCount = songs.size - playableCount
                                OutlinedButton(
                                    onClick = {
                                        addSongsToPlaylist = name
                                        selectedTrackUris.clear()
                                    },
                                    modifier = Modifier.fillMaxWidth().padding(top = 10.dp)
                                ) {
                                    Icon(Icons.Default.Add, null)
                                    Spacer(Modifier.width(6.dp))
                                    Text("ADD SONGS FROM LIBRARY")
                                }
                                var playlistDownloading by remember(name) { mutableStateOf(false) }
                                if (missingCount > 0) {
                                    OutlinedButton(
                                        onClick = {
                                            if (playlistDownloading) return@OutlinedButton
                                            playlistDownloading = true
                                            scope.launch {
                                                var downloaded = 0
                                                var noCatalogueMatch = 0
                                                var noFreeLicence = 0
                                                var noMp3 = 0
                                                var searchErrors = 0
                                                var downloadErrors = 0
                                                try {
                                                    for (song in songs) {
                                                        val title = song.substringBefore(" — ").trim()
                                                        val artist = song.substringAfter(" — ", "").trim()
                                                        val alreadyOnPhone = tracks.any { local ->
                                                            normaliseTrackText(local.title) == normaliseTrackText(title) &&
                                                                (artist.isBlank() || artist.equals("Unknown artist", true) ||
                                                                 normaliseTrackText(local.artist) == normaliseTrackText(artist))
                                                        }
                                                        if (alreadyOnPhone) continue
                                                        message = "Searching: $title…"
                                                        val report = try {
                                                            FreeMusicArchive.search(title, artist)
                                                        } catch (e: Exception) {
                                                            searchErrors++
                                                            continue
                                                        }
                                                        if (report.catalogueItems == 0) {
                                                            noCatalogueMatch++
                                                            continue
                                                        }
                                                        if (report.licensedItems == 0) {
                                                            noFreeLicence++
                                                            continue
                                                        }
                                                        if (report.tracks.isEmpty()) {
                                                            noMp3++
                                                            continue
                                                        }
                                                        val wantedTitle = normaliseTrackText(title)
                                                        val wantedArtist = normaliseTrackText(artist)
                                                        val match = report.tracks.firstOrNull { candidate ->
                                                            val foundTitle = normaliseTrackText(candidate.title)
                                                            val titleMatches = foundTitle == wantedTitle ||
                                                                foundTitle.contains(wantedTitle) || wantedTitle.contains(foundTitle)
                                                            val foundArtist = normaliseTrackText(candidate.creator)
                                                            val artistMatches = wantedArtist.isBlank() || wantedArtist == "unknown artist" ||
                                                                foundArtist == wantedArtist ||
                                                                foundArtist.contains(wantedArtist) ||
                                                                wantedArtist.contains(foundArtist)
                                                            titleMatches && artistMatches
                                                        }
                                                        if (match == null) {
                                                            noCatalogueMatch++
                                                            continue
                                                        }
                                                        try {
                                                            val uri = FreeMusicArchive.download(context, match)
                                                            tracks.add(Track(uri.toString(), match.title, match.creator))
                                                            downloaded++
                                                        } catch (e: Exception) {
                                                            downloadErrors++
                                                        }
                                                    }
                                                    saveTracks()
                                                    message = "Finished: $downloaded downloaded. No catalogue match: $noCatalogueMatch; no supported licence: $noFreeLicence; no MP3: $noMp3; search errors: $searchErrors; download errors: $downloadErrors."
                                                } finally {
                                                    playlistDownloading = false
                                                }
                                            }
                                        },
                                        enabled = !playlistDownloading,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(if (playlistDownloading) "SEARCHING & DOWNLOADING…" else "FIND & DOWNLOAD MISSING SONGS ($missingCount)")
                                    }
                                }
                                if (songs.isNotEmpty()) {
                                    HorizontalDivider(color = Color(0xFF29313A), modifier = Modifier.padding(top = 10.dp))
                                    songs.forEachIndexed { index, song ->
                                        val title = song.substringBefore(" — ").trim()
                                        val artist = song.substringAfter(" — ", "").trim()
                                        val local = tracks.firstOrNull { candidate ->
                                            normaliseTrackText(candidate.title) == normaliseTrackText(title) &&
                                                (artist.isBlank() || artist.equals("Unknown artist", true) ||
                                                 normaliseTrackText(candidate.artist) == normaliseTrackText(artist))
                                        }
                                        Row(
                                            Modifier.fillMaxWidth()
                                                .clickable(enabled = local != null) {
                                                    local?.let {
                                                        current = it
                                                        playTrack(Uri.parse(it.uri)) { playing = it }
                                                    }
                                                }
                                                .padding(vertical = 13.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Icon(
                                                if (local != null) Icons.Default.PlayArrow else Icons.Default.FolderOpen,
                                                null,
                                                tint = if (local != null) Color(0xFFEAF1FF) else Color.Gray
                                            )
                                            Spacer(Modifier.width(10.dp))
                                            Column(Modifier.weight(1f)) {
                                                Text("$title", maxLines = 1, overflow = TextOverflow.Ellipsis, color = Color(0xFFE6E9ED), style = MaterialTheme.typography.bodyMedium)
                                                Text(
                                                    if (local != null) artist.ifBlank { local.artist } else "Audio file not on this device",
                                                    color = if (local != null) Color(0xFF9BA3AD) else Color(0xFFC9D8F2),
                                                    style = MaterialTheme.typography.labelSmall,
                                                    maxLines = 1, overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                            if (local != null) Text("PLAY", color = Color(0xFFEAF1FF), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                                        }
                                        if (index < songs.lastIndex) HorizontalDivider(color = Color(0xFF303B50))
                                    }
                                }
                            }
                        }
                    }
                    }
                } else if (visibleTracks.isEmpty()) {
                    EmptyState("Your music starts here", "Import MP3 files stored on your phone. Once imported, playback works without mobile data or Wi-Fi.")
                    Button(onClick = { picker.launch(arrayOf("audio/mpeg", "audio/*")) }, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFEAF1FF), contentColor = Color.Black)) {
                        Icon(Icons.Default.Add, null); Spacer(Modifier.width(8.dp)); Text("IMPORT MUSIC", fontWeight = FontWeight.Bold)
                    }
                } else {
                    if (selectedTab == "Songs") {
                        Card(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 18.dp), shape = RoundedCornerShape(30.dp), colors = CardDefaults.cardColors(containerColor = Color(0x884D5D7E))) {
                            Row(Modifier.fillMaxWidth().background(Brush.linearGradient(listOf(Color(0x995F7398), Color(0x665A5C91), Color(0x332E496A)))).padding(22.dp), verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(76.dp).background(Brush.radialGradient(listOf(Color(0xFFEAF1FF), Color(0x886E86B5), Color.Transparent)), CircleShape), contentAlignment = Alignment.Center) {
                                    Icon(Icons.Default.QueueMusic, null, tint = Color.White, modifier = Modifier.size(42.dp))
                                }
                                Spacer(Modifier.width(16.dp))
                                Column(Modifier.weight(1f)) {
                                    Text("Ready to Play", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleLarge)
                                    Text("${tracks.size} songs in your library", color = Color(0xFFD9E2F3), style = MaterialTheme.typography.bodyMedium)
                                }
                                Icon(Icons.Default.PlayArrow, null, tint = Color.White, modifier = Modifier.size(30.dp))
                            }
                        }
                        Text("QUICK ACTIONS", color = Color(0xFFDCE7FA), fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium, letterSpacing = 1.2.sp)
                        Row(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 18.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            listOf("Play All", "Shuffle", "Repeat", "Add").forEach { action ->
                                Card(Modifier.weight(1f).clickable {
                                    when (action) {
                                        "Play All" -> if (visibleTracks.isNotEmpty()) { current = visibleTracks.first(); startQueue(visibleTracks.map { Uri.parse(it.uri) }, false, false) { playing = it } }
                                        "Shuffle" -> if (visibleTracks.isNotEmpty()) { current = visibleTracks.first(); startQueue(visibleTracks.map { Uri.parse(it.uri) }, true, false) { playing = it } }
                                        "Repeat" -> message = "Use the repeat control in your playlist."
                                        "Add" -> picker.launch(arrayOf("audio/mpeg", "audio/*"))
                                    }
                                }, shape = RoundedCornerShape(20.dp), colors = CardDefaults.cardColors(containerColor = Color(0x66404D68))) {
                                    Column(Modifier.fillMaxWidth().padding(vertical = 16.dp, horizontal = 3.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                        Icon(when (action) { "Play All" -> Icons.Default.PlayArrow; "Shuffle" -> Icons.Default.Shuffle; "Repeat" -> Icons.Default.QueueMusic; else -> Icons.Default.Add }, null, tint = Color.White, modifier = Modifier.size(25.dp))
                                        Spacer(Modifier.height(6.dp))
                                        Text(action, color = Color.White, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                                    }
                                }
                            }
                        }
                        Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("RECENTLY ADDED", color = Color(0xFFDCE7FA), fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
                            Text("See all  ›", color = Color(0xFFBFCDE5), style = MaterialTheme.typography.labelSmall)
                        }
                    }
                    val batches = visibleTracks.filter { it.batchId > 0L }.groupBy { it.batchId }.toSortedMap(compareByDescending { it })
                    if (selectedTab == "Songs" && batches.isNotEmpty()) {
                        Text("IMPORT BATCHES", color = Color(0xFFEAF1FF), fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium)
                        batches.forEach { (batchId, batchTracks) ->
                            Card(Modifier.fillMaxWidth().padding(vertical = 9.dp), shape = RoundedCornerShape(24.dp), colors = CardDefaults.cardColors(containerColor = Color(0x66404D68))) {
                                Column(Modifier.padding(18.dp)) {
                                    Text(java.text.SimpleDateFormat("EEE d MMM, HH:mm", java.util.Locale.UK).format(java.util.Date(batchId)), fontWeight = FontWeight.SemiBold)
                                    Text("${batchTracks.size} tracks imported together", color = Color.Gray, style = MaterialTheme.typography.bodySmall)
                                    var batchTarget by remember(batchId) { mutableStateOf(false) }
                                    OutlinedButton(onClick = { batchTarget = true }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) { Text("ADD WHOLE BATCH TO PLAYLIST") }
                                    if (batchTarget) AlertDialog(onDismissRequest = { batchTarget = false }, title = { Text("Choose a playlist") },
                                        text = { Column { if (playlists.isEmpty()) Text("Create a playlist first.") else playlists.keys.forEach { target ->
                                            TextButton(onClick = {
                                                val dest = playlists[target] ?: mutableListOf<String>().also { playlists[target] = it }
                                                batchTracks.forEach { t -> val entry = "${t.title} — ${t.artist}"; if (dest.none { normaliseTrackText(it) == normaliseTrackText(entry) }) dest.add(entry) }
                                                savePlaylists(); message = "Added batch to $target"; batchTarget = false
                                            }) { Text(target) }
                                        } } }, confirmButton = { TextButton(onClick = { batchTarget = false }) { Text("Close") } })
                                }
                            }
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("${visibleTracks.size} TRACKS", color = Color.Gray, style = MaterialTheme.typography.labelSmall, modifier = Modifier.weight(1f))
                        TextButton(onClick = { shuffle = !shuffle }) { Icon(Icons.Default.Shuffle, null, tint = if (shuffle) Color(0xFFEAF1FF) else Color.Gray); Text("Shuffle") }
                    }
                    Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())) {
                        visibleTracks.forEach { track ->
                            Row(Modifier.fillMaxWidth().clickable { current = track; playTrack(Uri.parse(track.uri)) { playing = it } }.padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(58.dp).background(Brush.linearGradient(listOf(Color(0xFF7B8BAA), Color(0xFF394A6A), Color(0xFF5A5481))), RoundedCornerShape(18.dp)), contentAlignment = Alignment.Center) { Icon(Icons.Default.PlayArrow, null, tint = Color(0xFFEAF1FF), modifier = Modifier.size(25.dp)) }
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(track.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                                    Text(track.artist, color = Color.Gray, style = MaterialTheme.typography.bodySmall)
                                }
                                IconButton(onClick = { current = track; playTrack(Uri.parse(track.uri)) { playing = it } }) {
                                    Icon(Icons.Default.PlayArrow, "Play track", tint = Color(0xFFEAF1FF))
                                }
                            }
                            HorizontalDivider(color = Color(0xFF303B50))
                        }
                    }
                }
                if (message.isNotBlank()) Text(message, color = Color(0xFFEAF1FF), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 6.dp))
            }
        }
    }

    if (showFullPlayer && current != null) {
        Dialog(onDismissRequest = { showFullPlayer = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            val track = current!!
            Column(
                Modifier.fillMaxSize().background(Brush.linearGradient(listOf(Color(0xFF101B31), Color(0xFF080D19), Color(0xFF25213D)))).padding(horizontal = 26.dp, vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { showFullPlayer = false }) { Text("⌄", color = Color.White, style = MaterialTheme.typography.headlineLarge) }
                    Spacer(Modifier.weight(1f))
                    Text("NOW PLAYING", color = Color(0xFFDCE7FA), style = MaterialTheme.typography.labelMedium, letterSpacing = 2.sp)
                    Spacer(Modifier.weight(1f))
                    Text("⋮", color = Color.White, style = MaterialTheme.typography.headlineLarge)
                }
                TrackArtwork(context, track.uri, Modifier.fillMaxWidth().aspectRatio(1f).padding(8.dp), 30.dp)
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(track.title, color = Color.White, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold, maxLines = 2, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    Spacer(Modifier.height(6.dp))
                    Text(track.artist, color = Color(0xFFBCC9DF), style = MaterialTheme.typography.titleMedium)
                }
                Column(Modifier.fillMaxWidth()) {
                    Slider(value = 0f, onValueChange = {}, enabled = false, colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = Color.White, inactiveTrackColor = Color(0xFF64718B)))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(" ", color = Color(0xFFBFCDE5))
                        Text(" ", color = Color(0xFFBFCDE5))
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { playerRepeat = !playerRepeat; setQueueRepeat(playerRepeat) }) {
                        Icon(Icons.Default.QueueMusic, "Repeat playlist", tint = if (playerRepeat) Color.White else Color(0xFF9EABC1), modifier = Modifier.size(25.dp))
                    }
                    IconButton(onClick = { skipQueue(-1) }) { Icon(Icons.Default.PlayArrow, "Previous", tint = Color.White, modifier = Modifier.size(32.dp)) }
                    FilledIconButton(onClick = { togglePlayback { playing = it } }, modifier = Modifier.size(76.dp), colors = IconButtonDefaults.filledIconButtonColors(containerColor = Color(0xFFDFE8FA), contentColor = Color(0xFF10182A))) {
                        Icon(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow, "Play or pause", modifier = Modifier.size(38.dp))
                    }
                    IconButton(onClick = { skipQueue(1) }) { Icon(Icons.Default.PlayArrow, "Next", tint = Color.White, modifier = Modifier.size(32.dp)) }
                    IconButton(onClick = { message = "Shuffle is available from your library or playlist controls." }) { Icon(Icons.Default.Shuffle, "Shuffle", tint = Color(0xFF9EABC1), modifier = Modifier.size(25.dp)) }
                }
                Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(22.dp), colors = CardDefaults.cardColors(containerColor = Color(0x66404D68))) {
                    Row(Modifier.padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.QueueMusic, null, tint = Color.White)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text("Playing from your library", color = Color.White, fontWeight = FontWeight.SemiBold)
                            Text("Playback continues while you browse", color = Color(0xFFBCC9DF), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
    }
            }

    addSongsToPlaylist?.let { targetPlaylist ->
        val availableTracks = tracks.toList()
        AlertDialog(
            onDismissRequest = { addSongsToPlaylist = null; selectedTrackUris.clear() },
            title = { Text("Add songs to $targetPlaylist") },
            text = {
                if (availableTracks.isEmpty()) {
                    Text("Your music library is empty. Import some MP3 files first, then add them to this playlist.")
                } else {
                    Column(
                        Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState())
                    ) {
                        Text("Select the songs you want to add.", color = Color.Gray, style = MaterialTheme.typography.bodySmall)
                        Spacer(Modifier.height(8.dp))
                        availableTracks.forEach { track ->
                            val alreadyAdded = playlists[targetPlaylist].orEmpty().any { entry ->
                                val title = entry.substringBefore(" — ").trim()
                                val artist = entry.substringAfter(" — ", "").trim()
                                normaliseTrackText(title) == normaliseTrackText(track.title) &&
                                    (artist.isBlank() || normaliseTrackText(artist) == normaliseTrackText(track.artist))
                            }
                            Row(
                                Modifier.fillMaxWidth().clickable(enabled = !alreadyAdded) {
                                    if (selectedTrackUris.contains(track.uri)) selectedTrackUris.remove(track.uri)
                                    else selectedTrackUris.add(track.uri)
                                }.padding(vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(
                                    checked = selectedTrackUris.contains(track.uri) || alreadyAdded,
                                    enabled = !alreadyAdded,
                                    onCheckedChange = { checked ->
                                        if (checked) {
                                            if (!selectedTrackUris.contains(track.uri)) selectedTrackUris.add(track.uri)
                                        } else selectedTrackUris.remove(track.uri)
                                    }
                                )
                                Column(Modifier.weight(1f)) {
                                    Text(track.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        if (alreadyAdded) "Already in playlist" else track.artist,
                                        color = if (alreadyAdded) Color(0xFFEAF1FF) else Color.Gray,
                                        style = MaterialTheme.typography.labelSmall,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = selectedTrackUris.isNotEmpty(),
                    onClick = {
                        val destination = playlists[targetPlaylist] ?: mutableListOf<String>().also { playlists[targetPlaylist] = it }
                        val chosen = tracks.filter { selectedTrackUris.contains(it.uri) }
                        chosen.forEach { track ->
                            val entry = "${track.title} — ${track.artist}"
                            if (destination.none { existing ->
                                normaliseTrackText(existing.substringBefore(" — ").trim()) == normaliseTrackText(track.title) &&
                                    normaliseTrackText(existing.substringAfter(" — ", "").trim()) == normaliseTrackText(track.artist)
                            }) destination.add(entry)
                        }
                        savePlaylists()
                        message = "Added ${chosen.size} song(s) to $targetPlaylist."
                        selectedTrackUris.clear()
                        addSongsToPlaylist = null
                    }
                ) { Text("ADD SELECTED (${selectedTrackUris.size})") }
            },
            dismissButton = {
                TextButton(onClick = { addSongsToPlaylist = null; selectedTrackUris.clear() }) { Text("Cancel") }
            }
        )
    }

    if (showCreate) AlertDialog(
        onDismissRequest = { showCreate = false },
        title = { Text("New playlist") },
        text = { OutlinedTextField(value = playlistName, onValueChange = { playlistName = it }, label = { Text("Playlist name") }, singleLine = true) },
        confirmButton = {
            TextButton(onClick = {
                val name = playlistName.trim()
                if (name.isNotEmpty()) {
                    playlists[name] = mutableListOf()
                    savePlaylists()
                    playlistName = ""
                    showCreate = false
                    message = "Playlist created. Tap ADD SONGS FROM LIBRARY to add tracks."
                }
            }) { Text("Create") }
        },
        dismissButton = { TextButton(onClick = { showCreate = false }) { Text("Cancel") } }
    )
}


private suspend fun importAudioZip(context: Context, uri: Uri): List<Track> =
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val imported = mutableListOf<Track>()
        val resolver = context.contentResolver
        resolver.openInputStream(uri)?.use { input ->
            ZipInputStream(input).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (!entry.isDirectory && entry.name.endsWith(".mp3", true)) {
                        val fileName = entry.name.substringAfterLast('/')
                        val baseName = fileName.substringBeforeLast('.')
                            .replace(Regex("(?i)\\s*\\(SPOTISAVER\\)\\s*$"), "")
                            .trim()
                        val artistTitle = Regex("^(.+?)\\s+-\\s+(.+)$").matchEntire(baseName)
                        val artist = artistTitle?.groupValues?.get(1)?.trim().orEmpty().ifBlank { "Unknown artist" }
                        val title = artistTitle?.groupValues?.get(2)?.trim().orEmpty().ifBlank { baseName }
                        val values = android.content.ContentValues().apply {
                            put(android.provider.MediaStore.Audio.Media.DISPLAY_NAME, fileName)
                            put(android.provider.MediaStore.Audio.Media.MIME_TYPE, "audio/mpeg")
                            put(android.provider.MediaStore.Audio.Media.RELATIVE_PATH, "Music/Offline Music")
                            put(android.provider.MediaStore.Audio.Media.IS_PENDING, 1)
                        }
                        val collection = android.provider.MediaStore.Audio.Media.getContentUri(
                            android.provider.MediaStore.VOLUME_EXTERNAL_PRIMARY
                        )
                        val destination = resolver.insert(collection, values)
                            ?: error("Could not create audio file for $fileName")
                        try {
                            resolver.openOutputStream(destination, "w")?.use { output ->
                                zip.copyTo(output)
                            } ?: error("Could not save $fileName")
                            resolver.update(destination, android.content.ContentValues().apply {
                                put(android.provider.MediaStore.Audio.Media.IS_PENDING, 0)
                            }, null, null)
                            imported.add(Track(destination.toString(), title, artist))
                        } catch (e: Throwable) {
                            resolver.delete(destination, null, null)
                            throw e
                        }
                    }
                    zip.closeEntry()
                }
            }
        } ?: error("Could not open the selected ZIP file.")
        if (imported.isEmpty()) error("No MP3 files were found inside that ZIP.")
        imported
    }

private fun importSpotifyPlaylists(context: Context, uri: Uri): List<Pair<String, List<String>>> {
    val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
        ?: throw IllegalArgumentException("The selected file could not be opened.")
    val displayName = context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
        val column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        if (cursor.moveToFirst() && column >= 0) cursor.getString(column) else null
    } ?: "Spotify playlist"

    // Plain TXT exports (such as a playlist tracklist) need parsing as text, not JSON.
    val isZip = bytes.size >= 2 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()
    if (!isZip) {
        val raw = bytes.toString(Charsets.UTF_8).removePrefix("\uFEFF")
        val lines = raw.lineSequence().map { it.trim() }.filter { it.isNotBlank() }.toList()
        if (lines.isEmpty()) return emptyList()
        var playlistName = displayName.substringBeforeLast('.', displayName).ifBlank { "Imported Spotify playlist" }
        val songs = mutableListOf<String>()
        for (original in lines) {
            val line = original.replace(Regex("""^\d+[.)]\s*"""), "").trim()
            if (line.isBlank()) continue
            if (line.startsWith("playlist:", true)) {
                playlistName = line.substringAfter(':').trim().ifBlank { playlistName }
                continue
            }
            if (line.startsWith("track name", true) || line.equals("tracks", true) ||
                line.equals("songs", true) || line.equals("title", true)) continue
            val byMatch = Regex("""^(.+?)\s+by\s+(.+)$""", RegexOption.IGNORE_CASE).matchEntire(line)
            // Spotify playlist TXT exports commonly use "Artist - Track title".
            // Split only at the first separator so hyphens later in a song title are preserved.
            val artistFirst = Regex("""^(.+?)\s+-\s+(.+)$""").matchEntire(line)
            val titleFirst = Regex("""^(.+?)\s+[—–|\t]\s*(.+)$""").matchEntire(line)
            val title: String
            val artist: String
            when {
                artistFirst != null -> {
                    artist = artistFirst.groupValues[1].trim()
                    title = artistFirst.groupValues[2].trim()
                }
                byMatch != null -> {
                    title = byMatch.groupValues[1].trim()
                    artist = byMatch.groupValues[2].trim()
                }
                titleFirst != null -> {
                    title = titleFirst.groupValues[1].trim()
                    artist = titleFirst.groupValues[2].trim()
                }
                else -> {
                    title = line
                    artist = "Unknown artist"
                }
            }
            if (title.isNotBlank()) songs.add("$title — ${artist.ifBlank { "Unknown artist" }}")
        }
        return if (songs.isEmpty()) emptyList() else listOf(playlistName to songs.distinct())
    }

    val jsonFiles = mutableListOf<Pair<String, String>>()
    ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
        while (true) {
            val entry = zip.nextEntry ?: break
            if (!entry.isDirectory && entry.name.endsWith(".json", true)) {
                jsonFiles.add(entry.name to zip.readBytes().toString(Charsets.UTF_8))
            }
            zip.closeEntry()
        }
    }
    val output = mutableListOf<Pair<String, List<String>>>()
    for ((fileName, raw) in jsonFiles) {
        val root = runCatching { JSONObject(raw) }.getOrNull() ?: continue
        val playlistsArray = root.optJSONArray("playlists")
            ?: if (fileName.contains("playlist", true)) JSONArray().put(root) else null
            ?: continue
        for (i in 0 until playlistsArray.length()) {
            val playlist = playlistsArray.optJSONObject(i) ?: continue
            val name = playlist.optString("name").takeIf { it.isNotBlank() } ?: "Imported playlist"
            val items = playlist.optJSONArray("items") ?: playlist.optJSONArray("tracks") ?: JSONArray()
            val songs = mutableListOf<String>()
            for (j in 0 until items.length()) {
                val item = items.optJSONObject(j) ?: continue
                val track = item.optJSONObject("track") ?: item.optJSONObject("item") ?: item
                val title = track.optString("trackName").takeIf { it.isNotBlank() }
                    ?: track.optString("name").takeIf { it.isNotBlank() }
                    ?: track.optString("title").takeIf { it.isNotBlank() }
                    ?: continue
                val artist = track.optString("artistName").takeIf { it.isNotBlank() }
                    ?: track.optString("artist").takeIf { it.isNotBlank() }
                    ?: track.optJSONArray("artists")?.let { artists ->
                        (0 until artists.length()).mapNotNull { idx ->
                            val a = artists.opt(idx)
                            if (a is JSONObject) a.optString("name").takeIf { it.isNotBlank() }
                            else a?.toString()?.takeIf { it.isNotBlank() }
                        }.joinToString(", ").takeIf { it.isNotBlank() }
                    } ?: "Unknown artist"
                songs.add("$title — $artist")
            }
            if (songs.isNotEmpty()) output.add(name to songs)
        }
    }
    return output.distinctBy { it.first }
}


private fun normaliseTrackText(value: String): String =
    value.lowercase()
        .replace(Regex("""\\([^)]*\\)"""), " ")
        .replace(Regex("""\\[[^]]*\\]"""), " ")
        .replace(Regex("""[^a-z0-9]+"""), " ")
        .trim()
        .replace(Regex("""\\s+"""), " ")

@Composable
private fun TrackArtwork(context: Context, uri: String, modifier: Modifier = Modifier, corner: androidx.compose.ui.unit.Dp = 16.dp) {
    val bitmap = remember(uri) {
        runCatching {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, Uri.parse(uri))
                retriever.embeddedPicture?.let { bytes -> android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }
            } finally { retriever.release() }
        }.getOrNull()
    }
    Box(modifier.clip(RoundedCornerShape(corner)).background(
        Brush.linearGradient(listOf(Color(0xFF34415A), Color(0xFF202B43), Color(0xFF625A86)))
    ), contentAlignment = Alignment.Center) {
        if (bitmap != null) {
            Image(bitmap.asImageBitmap(), contentDescription = "Album artwork", modifier = Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
        } else {
            Icon(Icons.Default.QueueMusic, null, tint = Color(0xFFEAF1FF), modifier = Modifier.size(42.dp))
        }
    }
}

@Composable
private fun EmptyState(title: String, detail: String) {
    Column(Modifier.fillMaxWidth().padding(vertical = 30.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(76.dp).background(Color(0xFF202A3B), CircleShape), contentAlignment = Alignment.Center) {
            Icon(Icons.Default.QueueMusic, null, tint = Color(0xFFEAF1FF), modifier = Modifier.size(34.dp))
        }
        Spacer(Modifier.height(14.dp))
        Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(6.dp))
        Text(detail, color = Color(0xFF9BA3AD), style = MaterialTheme.typography.bodyMedium)
    }
}
