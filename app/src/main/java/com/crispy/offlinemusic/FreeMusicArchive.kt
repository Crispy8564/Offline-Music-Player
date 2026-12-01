package com.crispy.offlinemusic

import android.content.ContentValues
import android.content.Context
import android.provider.MediaStore
import android.net.Uri
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class ArchiveTrack(
    val identifier: String,
    val title: String,
    val creator: String,
    val licenseUrl: String,
    val fileName: String
)

object FreeMusicArchive {
    private val allowedLicenseMarkers = listOf(
        "creativecommons.org/licenses/by/4.0",
        "creativecommons.org/licenses/by-sa/4.0",
        "creativecommons.org/publicdomain/zero/1.0",
        "creativecommons.org/publicdomain/mark/1.0"
    )

    private fun getJson(url: String): JSONObject {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000
            readTimeout = 20000
            requestMethod = "GET"
            setRequestProperty("User-Agent", "OfflineMusicAndroid/1.0")
            setRequestProperty("Accept", "application/json")
        }
        try {
            if (connection.responseCode !in 200..299) error("Music source returned HTTP ${connection.responseCode}")
            return connection.inputStream.bufferedReader().use { JSONObject(it.readText()) }
        } finally {
            connection.disconnect()
        }
    }

    suspend fun search(query: String): List<ArchiveTrack> = withContext(Dispatchers.IO) {
        val safeQuery = query.trim().take(80)
        if (safeQuery.isBlank()) return@withContext emptyList()
        // Search title and creator first. Internet Archive's licence field is not
        // consistently searchable with wildcard clauses, so validate the licence
        // against each item's metadata after retrieving the candidate results.
        val luceneSafe = safeQuery.replace(Regex("[^A-Za-z0-9 ]"), " ").trim().replace(Regex("\\s+"), " ")
        if (luceneSafe.isBlank()) return@withContext emptyList()
        val q = "mediatype:audio AND (title:\"${luceneSafe}\" OR creator:\"${luceneSafe}\")"
        val url = "https://archive.org/advancedsearch.php?q=" +
            URLEncoder.encode(q, "UTF-8") + "&fl[]=" + URLEncoder.encode("identifier", "UTF-8") +
            "&fl[]=" + URLEncoder.encode("title", "UTF-8") +
            "&fl[]=" + URLEncoder.encode("creator", "UTF-8") +
            "&fl[]=" + URLEncoder.encode("licenseurl", "UTF-8") +
            "&rows=50&page=1&output=json"
        val docs = getJson(url).optJSONObject("response")?.optJSONArray("docs")
            ?: return@withContext emptyList()
        val results = mutableListOf<ArchiveTrack>()
        for (i in 0 until docs.length()) {
            val item = docs.optJSONObject(i) ?: continue
            val id = item.optString("identifier")
            val title = item.optString("title", "Untitled")
            val creator = item.opt("creator")?.let { value ->
                if (value is org.json.JSONArray) value.optString(0) else value.toString()
            } ?: "Unknown artist"
            if (id.isBlank()) continue
            val metadata = runCatching { getJson("https://archive.org/metadata/${Uri.encode(id)}") }.getOrNull() ?: continue
            val metadataInfo = metadata.optJSONObject("metadata")
            val license = sequenceOf(
                item.optString("licenseurl"),
                metadataInfo?.optString("licenseurl").orEmpty(),
                metadataInfo?.optString("rights").orEmpty()
            ).firstOrNull { candidate -> allowedLicenseMarkers.any { candidate.contains(it, true) } }.orEmpty()
            if (license.isBlank()) continue
            val files = metadata.optJSONArray("files") ?: continue
            var mp3: String? = null
            for (j in 0 until files.length()) {
                val file = files.optJSONObject(j) ?: continue
                val name = file.optString("name")
                val format = file.optString("format")
                if (name.endsWith(".mp3", true) &&
                    (format.contains("mp3", true) || format.contains("mpeg", true)) &&
                    file.optString("source") != "metadata" &&
                    !name.startsWith("__")) {
                    mp3 = name
                    break
                }
            }
            if (mp3 != null) results.add(ArchiveTrack(id, title, creator, license, mp3))
        }
        results
    }

    suspend fun download(context: Context, track: ArchiveTrack): Uri = withContext(Dispatchers.IO) {
        require(allowedLicenseMarkers.any { track.licenseUrl.contains(it, true) }) {
            "This track does not have a supported free-use licence."
        }
        val encodedFile = URLEncoder.encode(track.fileName, "UTF-8").replace("+", "%20")
        val downloadUrl = "https://archive.org/download/${Uri.encode(track.identifier)}/${encodedFile}"
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, track.fileName.substringAfterLast('/'))
            put(MediaStore.Audio.Media.MIME_TYPE, "audio/mpeg")
            put(MediaStore.Audio.Media.RELATIVE_PATH, "Music/Offline Music")
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val collection = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val destination = resolver.insert(collection, values) ?: error("Could not create the downloaded music file")
        try {
            val connection = (URL(downloadUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15000
                readTimeout = 30000
                setRequestProperty("User-Agent", "OfflineMusicAndroid/1.0")
            }
            try {
                if (connection.responseCode !in 200..299) error("Download failed (HTTP ${connection.responseCode})")
                resolver.openOutputStream(destination, "w")?.use { output ->
                    connection.inputStream.use { input -> input.copyTo(output) }
                } ?: error("Could not save the downloaded file")
            } finally {
                connection.disconnect()
            }
            val complete = ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }
            resolver.update(destination, complete, null, null)
            destination
        } catch (error: Throwable) {
            resolver.delete(destination, null, null)
            throw error
        }
    }
}
