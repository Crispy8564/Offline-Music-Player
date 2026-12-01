package com.crispy.offlinemusic

import android.content.Context
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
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
import androidx.compose.material.icons.filled.QueueMusic
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.launch
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream

private data class Track(val uri: String, val title: String, val artist: String = "Unknown artist")

class MainActivity : ComponentActivity() {
    private var player: MediaPlayer? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { OfflineMusicScreen(this, ::playTrack, ::togglePlayback) }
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
    togglePlayback: ((Boolean) -> Unit) -> Unit
) {
    val prefs = remember { context.getSharedPreferences("offline_music", Context.MODE_PRIVATE) }
    val tracks = remember {
        mutableStateListOf<Track>().apply {
            val saved = runCatching { JSONArray(prefs.getString("tracks", "[]")) }.getOrNull()
            if (saved != null) for (i in 0 until saved.length()) {
                val item = saved.optJSONObject(i) ?: continue
                add(Track(item.optString("uri"), item.optString("title"), item.optString("artist")))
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
    var current by remember { mutableStateOf<Track?>(null) }
    var playing by remember { mutableStateOf(false) }
    var search by remember { mutableStateOf("") }
    var showCreate by remember { mutableStateOf(false) }
    var playlistName by remember { mutableStateOf("") }
    var shuffle by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var discoveryResults by remember { mutableStateOf<List<ArchiveTrack>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun saveTracks() {
        val array = JSONArray()
        tracks.forEach { array.put(JSONObject().put("uri", it.uri).put("title", it.title).put("artist", it.artist)) }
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
        uris.forEach { uri ->
            runCatching { context.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            if (tracks.none { it.uri == uri.toString() }) {
                var name = "Audio track"
                context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                    val column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (cursor.moveToFirst() && column >= 0) name = cursor.getString(column) ?: name
                }
                tracks.add(Track(uri.toString(), name.substringBeforeLast('.')))
            }
        }
        saveTracks()
        if (uris.isNotEmpty()) message = "Added ${uris.size} file(s) to your library"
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
                            val uniqueName = if (playlists.containsKey(name)) "$name (Spotify)" else name
                            playlists[uniqueName] = songs.toMutableList()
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

    val visibleTracks = (if (selectedTab == "Favourites") tracks.filter { favourites.contains(it.uri) } else tracks)
        .filter { it.title.contains(search, true) || it.artist.contains(search, true) }

    MaterialTheme(colorScheme = darkColorScheme(
        primary = Color(0xFFB7F36B), background = Color(0xFF090B0E),
        surface = Color(0xFF14181E), onBackground = Color(0xFFF4F6F8),
        onSurface = Color(0xFFF4F6F8)
    )) {
        Scaffold(
            containerColor = Color(0xFF090B0E),
            topBar = {
                TopAppBar(
                    title = {
                        Column {
                            Text("OFFLINE MUSIC", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Black, letterSpacing = 2.sp)
                            Text("YOUR MUSIC. NO CONNECTION NEEDED.", style = MaterialTheme.typography.labelSmall, color = Color(0xFF9BA3AD))
                        }
                    },
                    actions = { IconButton(onClick = { picker.launch(arrayOf("audio/mpeg", "audio/*")) }) { Icon(Icons.Default.Add, "Import music", tint = Color(0xFFB7F36B)) } },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Color(0xFF090B0E))
                )
            },
            bottomBar = {
                Column {
                    current?.let { track ->
                        Row(Modifier.fillMaxWidth().background(Color(0xFF1B2229)).padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(track.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                                Text(track.artist, style = MaterialTheme.typography.labelSmall, color = Color.Gray)
                            }
                            IconButton(onClick = { togglePlayback { playing = it } }) {
                                Icon(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow, "Play or pause", tint = Color(0xFFB7F36B))
                            }
                        }
                    }
                    NavigationBar(containerColor = Color(0xFF101419)) {
                        listOf("Songs", "Favourites", "Playlists", "Discover").forEach { tab ->
                            NavigationBarItem(
                                selected = selectedTab == tab, onClick = { selectedTab = tab },
                                icon = { Icon(if (tab == "Favourites") Icons.Default.Favorite else if (tab == "Playlists") Icons.Default.QueueMusic else Icons.Default.FolderOpen, tab) },
                                label = { Text(tab) }
                            )
                        }
                    }
                }
            }
        ) { padding ->
            Column(Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp)) {
                Spacer(Modifier.height(10.dp))
                Box(
                    Modifier.fillMaxWidth()
                        .background(
                            Brush.linearGradient(
                                listOf(Color(0xFF263C32), Color(0xFF17242A), Color(0xFF30243C))
                            ),
                            RoundedCornerShape(28.dp)
                        )
                        .padding(20.dp)
                ) {
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Surface(color = Color(0x33B7F36B), shape = RoundedCornerShape(50)) {
                                Text("OFFLINE MODE READY", modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp), color = Color(0xFFB7F36B), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                            }
                            Spacer(Modifier.weight(1f))
                            Icon(Icons.Default.QueueMusic, null, tint = Color(0xFFB7F36B), modifier = Modifier.size(25.dp))
                        }
                        Spacer(Modifier.height(20.dp))
                        Text(
                            if (selectedTab == "Songs") "Your sound.\nYour rules." else selectedTab,
                            style = MaterialTheme.typography.headlineLarge,
                            fontWeight = FontWeight.Black,
                            lineHeight = 37.sp,
                            color = Color.White
                        )
                        Spacer(Modifier.height(7.dp))
                        Text(
                            "${tracks.size} tracks in your personal library",
                            color = Color(0xFFCFD8D3),
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Spacer(Modifier.height(17.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton(
                                onClick = { if (selectedTab == "Playlists") showCreate = true else picker.launch(arrayOf("audio/mpeg", "audio/*")) },
                                colors = ButtonDefaults.textButtonColors(contentColor = Color(0xFFB7F36B))
                            ) {
                                Text(if (selectedTab == "Playlists") "CREATE PLAYLIST" else "ADD YOUR MUSIC", fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                                Spacer(Modifier.width(5.dp))
                                Icon(Icons.Default.Add, null)
                            }
                            Spacer(Modifier.weight(1f))
                            Text("NO DATA NEEDED", color = Color(0xFF9BA3AD), style = MaterialTheme.typography.labelSmall, letterSpacing = 1.sp)
                        }
                    }
                }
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
                        leadingIcon = { Icon(Icons.Default.FolderOpen, null, tint = Color(0xFFB7F36B)) },
                        singleLine = true, shape = RoundedCornerShape(18.dp)
                    )
                Spacer(Modifier.height(10.dp))
                if (selectedTab == "Discover") {
                    Text("MUSIC DISCOVERY", color = Color(0xFFB7F36B), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                    Text("Search by song title or artist. Results appear right here — no external website needed. Internet connection required.", color = Color(0xFF9BA3AD), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 5.dp, bottom = 10.dp))
                    Button(
                        onClick = {
                            if (search.isBlank()) message = "Enter a song title or artist first."
                            else scope.launch {
                                searching = true
                                message = "Searching free music…"
                                try {
                                    discoveryResults = FreeMusicArchive.search(search)
                                    message = if (discoveryResults.isEmpty()) "No matching tracks with supported licence information were found. Try another title." else "Found ${discoveryResults.size} matching track(s)."
                                } catch (e: Exception) {
                                    message = "Search failed: ${e.message ?: "Please try again."}"
                                } finally { searching = false }
                            }
                        },
                        enabled = !searching,
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFB7F36B), contentColor = Color.Black)
                    ) { Text(if (searching) "SEARCHING…" else "SEARCH MUSIC", fontWeight = FontWeight.Bold) }
                    LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
                        items(discoveryResults, key = { it.identifier + it.fileName }) { result ->
                            Card(
                                Modifier.fillMaxWidth().padding(vertical = 6.dp),
                                shape = RoundedCornerShape(18.dp),
                                colors = CardDefaults.cardColors(containerColor = Color(0xFF151B22))
                            ) {
                                Column(Modifier.padding(14.dp)) {
                                    Text(result.title, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    Text(result.creator, color = Color.Gray, style = MaterialTheme.typography.bodySmall)
                                    Text("Licence: ${result.licenseUrl.substringAfterLast('/').uppercase()}", color = Color(0xFFB7F36B), style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 5.dp))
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
                                            Icon(Icons.Default.Add, null, tint = Color(0xFFB7F36B))
                                            Text("DOWNLOAD", color = Color(0xFFB7F36B), fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else if (selectedTab == "Playlists") {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { spotifyImportPicker.launch(arrayOf("application/zip", "application/json", "text/*", "*/*")) }, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Default.FolderOpen, null); Spacer(Modifier.width(6.dp)); Text("IMPORT SPOTIFY")
                        }
                        OutlinedButton(onClick = { showCreate = true }) {
                            Icon(Icons.Default.Add, null); Text("NEW")
                        }
                    }
                    if (playlists.isEmpty()) EmptyState("No playlists yet", "Import your Spotify data ZIP or create a playlist.")
                    else playlists.keys.toList().forEach { name ->
                        Card(Modifier.fillMaxWidth().padding(vertical = 6.dp), shape = RoundedCornerShape(20.dp), colors = CardDefaults.cardColors(containerColor = Color(0xFF151B22))) {
                            Column(Modifier.padding(16.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Default.QueueMusic, null, tint = Color(0xFFB7F36B)); Spacer(Modifier.width(12.dp))
                                    Text(name, Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                                    Text("${playlists[name]?.size ?: 0}", color = Color.Gray)
                                }
                                playlists[name]?.forEach { song ->
                                    Text(song, color = Color(0xFFB9C1CA), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(start = 36.dp, top = 7.dp))
                                }
                            }
                        }
                    }
                } else if (visibleTracks.isEmpty()) {
                    EmptyState("Your music starts here", "Import MP3 files stored on your phone. Once imported, playback works without mobile data or Wi-Fi.")
                    Button(onClick = { picker.launch(arrayOf("audio/mpeg", "audio/*")) }, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFB7F36B), contentColor = Color.Black)) {
                        Icon(Icons.Default.Add, null); Spacer(Modifier.width(8.dp)); Text("IMPORT MUSIC", fontWeight = FontWeight.Bold)
                    }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("${visibleTracks.size} TRACKS", color = Color.Gray, style = MaterialTheme.typography.labelSmall, modifier = Modifier.weight(1f))
                        TextButton(onClick = { shuffle = !shuffle }) { Icon(Icons.Default.Shuffle, null, tint = if (shuffle) Color(0xFFB7F36B) else Color.Gray); Text("Shuffle") }
                    }
                    LazyColumn(contentPadding = PaddingValues(bottom = 12.dp)) {
                        items(visibleTracks, key = { it.uri }) { track ->
                            Row(Modifier.fillMaxWidth().clickable { current = track; playTrack(Uri.parse(track.uri)) { playing = it } }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(52.dp).background(Brush.linearGradient(listOf(Color(0xFF314A3B), Color(0xFF263044))), RoundedCornerShape(15.dp)), contentAlignment = Alignment.Center) { Icon(Icons.Default.PlayArrow, null, tint = Color(0xFFB7F36B), modifier = Modifier.size(25.dp)) }
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(track.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                                    Text(track.artist, color = Color.Gray, style = MaterialTheme.typography.bodySmall)
                                }
                                IconButton(onClick = { if (favourites.contains(track.uri)) favourites.remove(track.uri) else favourites.add(track.uri); saveFavourites() }) {
                                    Icon(if (favourites.contains(track.uri)) Icons.Default.Favorite else Icons.Default.FavoriteBorder, "Favourite", tint = if (favourites.contains(track.uri)) Color(0xFFB7F36B) else Color.Gray)
                                }
                            }
                            HorizontalDivider(color = Color(0xFF222830))
                        }
                    }
                }
                if (message.isNotBlank()) Text(message, color = Color(0xFFB7F36B), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 6.dp))
            }
        }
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
                    message = "Playlist created. Adding tracks is the next improvement."
                }
            }) { Text("Create") }
        },
        dismissButton = { TextButton(onClick = { showCreate = false }) { Text("Cancel") } }
    )
}


private fun importSpotifyPlaylists(context: Context, uri: Uri): List<Pair<String, List<String>>> {
    val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
        ?: throw IllegalArgumentException("The selected file could not be opened.")

    val displayName = context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
        val column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        if (cursor.moveToFirst() && column >= 0) cursor.getString(column) else null
    } ?: "Spotify playlist"

    // Spotisaver exports plain TXT files, while Spotify's own export is usually a ZIP of JSON.
    // A text file must be parsed as text rather than passed to JSONObject.
    val looksLikeZip = bytes.size >= 2 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()
    if (!looksLikeZip) {
        val raw = bytes.toString(Charsets.UTF_8).removePrefix("\uFEFF")
        val lines = raw.lineSequence().map { it.trim() }
            .filter { it.isNotBlank() }
            .toList()
        if (lines.isEmpty()) return emptyList()

        var playlistName = displayName.substringBeforeLast('.', displayName)
            .ifBlank { "Imported Spotify playlist" }
        val songs = mutableListOf<String>()
        for (original in lines) {
            val line = original
                .replace(Regex("^\\\\d+[.)]\\\\s*"), "")
                .trim()
            if (line.isBlank()) continue
            if (line.startsWith("playlist:", true)) {
                playlistName = line.substringAfter(':').trim().ifBlank { playlistName }
                continue
            }
            if (line.startsWith("track name", true) || line.equals("tracks", true) ||
                line.equals("songs", true) || line.equals("title", true)) continue
            val byMatch = Regex("^(.+?)\\\\s+by\\\\s+(.+)$", RegexOption.IGNORE_CASE).matchEntire(line)
            val splitMatch = Regex("^(.+?)\\\\s+(?:—|–|\\\\||\\\\t| - )\\\\s*(.+)$").matchEntire(line)
            val title: String
            val artist: String
            when {
                byMatch != null -> {
                    title = byMatch.groupValues[1].trim()
                    artist = byMatch.groupValues[2].trim()
                }
                splitMatch != null -> {
                    title = splitMatch.groupValues[1].trim()
                    artist = splitMatch.groupValues[2].trim()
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
                val content = zip.readBytes().toString(Charsets.UTF_8)
                jsonFiles.add(entry.name to content)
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
            val items = playlist.optJSONArray("items")
                ?: playlist.optJSONArray("tracks")
                ?: JSONArray()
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
                    }
                    ?: "Unknown artist"
                songs.add("$title — $artist")
            }
            if (songs.isNotEmpty()) output.add(name to songs)
        }
    }
    return output.distinctBy { it.first }
}

@Composable
private fun EmptyState(title: String, detail: String) {
    Column(Modifier.fillMaxWidth().padding(vertical = 30.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(76.dp).background(Color(0xFF172019), CircleShape), contentAlignment = Alignment.Center) {
            Icon(Icons.Default.QueueMusic, null, tint = Color(0xFFB7F36B), modifier = Modifier.size(34.dp))
        }
        Spacer(Modifier.height(14.dp))
        Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(6.dp))
        Text(detail, color = Color(0xFF9BA3AD), style = MaterialTheme.typography.bodyMedium)
    }
}
