package id.pemutar.musik

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class Song(
    val id: String, val title: String, val artist: String, val album: String,
    val durationMs: Long, val uri: Uri, val art: Uri?, val fileName: String?
)

data class Line(val timeMs: Long, val text: String)

fun localSongs(context: Context): List<Song> {
    val out = mutableListOf<Song>()
    val base = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
    val cols = arrayOf(
        MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST,
        MediaStore.Audio.Media.ALBUM, MediaStore.Audio.Media.DURATION,
        MediaStore.Audio.Media.ALBUM_ID, MediaStore.Audio.Media.DISPLAY_NAME
    )
    context.contentResolver.query(
        base, cols, "${MediaStore.Audio.Media.IS_MUSIC} != 0", null, MediaStore.Audio.Media.TITLE
    )?.use { c ->
        while (c.moveToNext()) {
            val id = c.getLong(0)
            val art = ContentUris.withAppendedId(Uri.parse("content://media/external/audio/albumart"), c.getLong(5))
            out += Song(
                "local$id", c.getString(1) ?: "Tanpa judul", c.getString(2) ?: "Tidak diketahui",
                c.getString(3) ?: "-", c.getLong(4), ContentUris.withAppendedId(base, id), art, c.getString(6)
            )
        }
    }
    return out
}

/** Panggil di thread latar. Hanya streaming lewat API resmi Jamendo. */
fun onlineSongs(clientId: String, query: String): List<Song> {
    val q = if (query.isBlank()) "&order=popularity_week"
    else "&search=" + URLEncoder.encode(query, "UTF-8")
    val url = "https://api.jamendo.com/v3.0/tracks/?client_id=" +
        URLEncoder.encode(clientId, "UTF-8") + "&format=json&limit=50&audioformat=mp32" + q
    val conn = URL(url).openConnection() as HttpURLConnection
    conn.connectTimeout = 10000
    conn.readTimeout = 10000
    try {
        val json = JSONObject(conn.inputStream.bufferedReader().readText())
        val head = json.getJSONObject("headers")
        check(head.getString("status") == "success") { head.optString("error_message") }
        val list = json.getJSONArray("results")
        return (0 until list.length()).map { i ->
            val t = list.getJSONObject(i)
            Song(
                "jamendo" + t.getString("id"), t.getString("name"), t.getString("artist_name"),
                t.optString("album_name", "-"), t.optLong("duration") * 1000,
                Uri.parse(t.getString("audio")), Uri.parse(t.optString("image")), null
            )
        }
    } finally {
        conn.disconnect()
    }
}

private val TAG = Regex("""\[(\d+):(\d{1,2}(?:[.:]\d+)?)]""")

fun parseLrc(text: String): List<Line> = text.lines().flatMap { raw ->
    val tags = TAG.findAll(raw).toList()
    val words = TAG.replace(raw, "").trim()
    tags.map {
        val seconds = it.groupValues[2].replace(':', '.').toDouble()
        Line(it.groupValues[1].toLong() * 60000 + (seconds * 1000).toLong(), words)
    }
}.sortedBy { it.timeMs }

fun readText(context: Context, uri: Uri): String? = runCatching {
    context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
}.getOrNull()

/** Cari file .lrc bernama sama dengan file lagu di folder pilihan pengguna. */
fun findLrc(context: Context, tree: Uri, fileName: String): Uri? = runCatching {
    val wanted = fileName.substringBeforeLast('.') + ".lrc"
    val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
    val cols = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME)
    context.contentResolver.query(children, cols, null, null, null)?.use { c ->
        while (c.moveToNext()) {
            if (c.getString(1).equals(wanted, ignoreCase = true)) {
                return@runCatching DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0))
            }
        }
    }
    null
}.getOrNull()
