package com.maitouch.dx.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.util.UUID
import java.util.zip.ZipInputStream

/** Result of the lightweight maidata header scan (`extractMaidataMeta` in src/storage.ts). */
data class MaidataMeta(
    val title: String,
    val artist: String,
    val bpm: Double,
    val levels: List<SongLevelEntry>,
)

object MaidataMetaParser {
    private val SLOT_NAMES: List<Pair<Int, String>> = listOf(
        1 to "EASY",
        2 to "BASIC",
        3 to "ADVANCED",
        4 to "EXPERT",
        5 to "MASTER",
        6 to "Re:MASTER",
        7 to "ORIGINAL",
    )

    /**
     * Mirrors `extractMaidataMeta`:
     *  - `&key=value` blocks are collected (multi-line chart bodies simply stay attached);
     *  - only slots with a non-empty `inote_<slot>` count; level comes from `lv_<slot>` or "?";
     *  - title/artist fall back to the web defaults ("Imported Chart" / "Unknown Artist");
     *  - bpm comes from `wholebpm` or `bpm`, invalid/zero → 120.
     */
    fun parse(text: String): MaidataMeta {
        val map = LinkedHashMap<String, String>()
        var curKey: String? = null
        val curVal = StringBuilder()
        for (rawLine in text.removePrefix("\uFEFF").split(Regex("\\r?\\n"))) {
            if (rawLine.startsWith("&") && rawLine.contains('=')) {
                if (curKey != null) map[curKey] = curVal.toString().trim()
                val idx = rawLine.indexOf('=')
                curKey = rawLine.substring(1, idx).trim().lowercase()
                curVal.setLength(0)
                curVal.append(rawLine.substring(idx + 1))
            } else if (curKey != null) {
                curVal.append('\n').append(rawLine)
            }
        }
        if (curKey != null) map[curKey] = curVal.toString().trim()

        val levels = ArrayList<SongLevelEntry>()
        for ((slot, name) in SLOT_NAMES) {
            val inote = map["inote_$slot"]
            if (!inote.isNullOrBlank()) {
                levels.add(SongLevelEntry(slot = slot, name = name, level = map["lv_$slot"] ?: "?"))
            }
        }
        if (levels.isEmpty()) levels.add(SongLevelEntry(slot = 5, name = "MASTER", level = "?"))

        val bpmRaw = (map["wholebpm"] ?: map["bpm"])?.trim()
        val bpm = bpmRaw?.toDoubleOrNull()?.takeIf { it > 0.0 && it.isFinite() } ?: 120.0

        return MaidataMeta(
            title = map["title"]?.takeIf { it.isNotBlank() } ?: "Imported Chart",
            artist = map["artist"]?.takeIf { it.isNotBlank() } ?: "Unknown Artist",
            bpm = bpm,
            levels = levels,
        )
    }
}

/**
 * SAF importer: `.zip` packages (maidata.txt / *.simai + track.* / bg.* / pv.*) and raw
 * maidata.txt, mirroring `importZipFile` / `importRawMaidata` in src/storage.ts.
 *
 * Local media is copied into app-private storage: `filesDir/songs/<songId>/{track,bg,pv}.<ext>`.
 * Business rules kept from the web:
 *  - matching is done on the base name (`lower.split('/').pop()`), so nested folders inside the
 *    zip work exactly like before;
 *  - audio entries start with `track.` or end in mp3 / ogg / wav / m4a;
 *    video entries start with `pv.` or end in mp4 / webm;
 *    background entries start with `bg.` or end in jpg / jpeg / png / webp;
 *    maidata is `maidata.txt` or any `.simai` file;
 *  - a later matching entry overrides an earlier one;
 *  - missing maidata.txt → error "压缩包中未找到 maidata.txt".
 */
class MaidataImporter(private val context: Context) {

    fun localSongsDir(): File = File(context.filesDir, "songs")

    fun localSongDir(songId: String): File = File(localSongsDir(), songId)

    /** Imports a `.zip` (or a single maidata `.simai`/`.txt` chosen from SAF). */
    suspend fun importZip(uri: Uri, displayName: String? = null): LibrarySong = withContext(Dispatchers.IO) {
        val name = displayName ?: queryDisplayName(uri) ?: "import.zip"
        val workDir = File(context.cacheDir, "import_" + UUID.randomUUID())
        workDir.mkdirs()
        try {
            var maidataText: String? = null
            var audioFile: File? = null
            var bgFile: File? = null
            var videoFile: File? = null
            var extracted = 0L

            val stream = context.contentResolver.openInputStream(uri)
                ?: throw MaiTouchException("无法打开文件: $name")
            ZipInputStream(stream.buffered()).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (entry.isDirectory) continue
                    val lower = entry.name.replace('\\', '/').lowercase()
                    val base = lower.substringAfterLast('/')
                    when {
                        base == "maidata.txt" || base.endsWith(".simai") -> {
                            val bytes = zip.readLimited(MAX_MAIDATA_BYTES)
                            maidataText = bytes.toString(Charsets.UTF_8)
                        }

                        base.startsWith("track.") || base.endsWith(".mp3") || base.endsWith(".ogg") ||
                            base.endsWith(".wav") || base.endsWith(".m4a") -> {
                            extracted += MAX_MEDIA_BYTES
                            if (extracted > MAX_TOTAL_BYTES) throw MaiTouchException("压缩包解压内容过大")
                            if (audioFile != null) audioFile!!.delete()
                            audioFile = File(workDir, "track.${base.substringAfterLast('.', "mp3")}")
                            zip.copyToFile(audioFile, MAX_MEDIA_BYTES)
                        }

                        base.startsWith("pv.") || base.endsWith(".mp4") || base.endsWith(".webm") -> {
                            extracted += MAX_MEDIA_BYTES
                            if (extracted > MAX_TOTAL_BYTES) throw MaiTouchException("压缩包解压内容过大")
                            if (videoFile != null) videoFile!!.delete()
                            videoFile = File(workDir, "pv.${base.substringAfterLast('.', "mp4")}")
                            zip.copyToFile(videoFile, MAX_VIDEO_BYTES)
                        }

                        base.startsWith("bg.") || base.endsWith(".jpg") || base.endsWith(".jpeg") ||
                            base.endsWith(".png") || base.endsWith(".webp") -> {
                            extracted += MAX_BG_BYTES
                            if (extracted > MAX_TOTAL_BYTES) throw MaiTouchException("压缩包解压内容过大")
                            if (bgFile != null) bgFile!!.delete()
                            bgFile = File(workDir, "bg.${base.substringAfterLast('.', "jpg")}")
                            zip.copyToFile(bgFile, MAX_BG_BYTES)
                        }
                    }
                    zip.closeEntry()
                }
            }

            val text = maidataText
            if (text.isNullOrBlank()) {
                throw MaiTouchException("压缩包中未找到 maidata.txt")
            }
            val meta = MaidataMetaParser.parse(text)
            val fallbackTitle = name.replace(Regex("\\.zip$", RegexOption.IGNORE_CASE), "")
            persistLocalSong(
                maidataText = text,
                meta = meta,
                fallbackTitle = fallbackTitle,
                audioSrc = audioFile,
                bgSrc = bgFile,
                videoSrc = videoFile,
            )
        } finally {
            workDir.deleteRecursively()
        }
    }

    /** Imports a raw `maidata.txt` selected through SAF (no media). */
    suspend fun importMaidata(uri: Uri, displayName: String? = null): LibrarySong = withContext(Dispatchers.IO) {
        val name = displayName ?: queryDisplayName(uri) ?: "maidata.txt"
        val text = context.contentResolver.openInputStream(uri)?.use { input ->
            input.readLimited(MAX_MAIDATA_BYTES).toString(Charsets.UTF_8)
        } ?: throw MaiTouchException("无法读取 $name")
        if (text.isBlank()) throw MaiTouchException("maidata.txt 内容为空")
        val meta = MaidataMetaParser.parse(text)
        persistLocalSong(
            maidataText = text,
            meta = meta,
            fallbackTitle = name.substringBeforeLast('.'),
            audioSrc = null,
            bgSrc = null,
            videoSrc = null,
        )
    }

    /** Copies user-picked audio/bg/pv (optional) into app storage, returning absolute paths. */
    suspend fun importMediaFiles(audioUri: Uri?, bgUri: Uri?, videoUri: Uri?): MediaPaths = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "media_" + UUID.randomUUID())
        dir.mkdirs()
        try {
            val audio = audioUri?.let { uri ->
                val ext = displayExtension(uri) ?: "mp3"
                File(dir, "track.$ext").also { copyUri(uri, it, MAX_MEDIA_BYTES) }
            }
            val bg = bgUri?.let { uri ->
                val ext = displayExtension(uri) ?: "jpg"
                File(dir, "bg.$ext").also { copyUri(uri, it, MAX_BG_BYTES) }
            }
            val video = videoUri?.let { uri ->
                val ext = displayExtension(uri) ?: "mp4"
                File(dir, "pv.$ext").also { copyUri(uri, it, MAX_VIDEO_BYTES) }
            }
            MediaPaths(audio, bg, video, dir)
        } catch (e: Throwable) {
            dir.deleteRecursively()
            throw e
        }
    }

    data class MediaPaths(val audio: File?, val bg: File?, val video: File?, val workDir: File)

    /**
     * `importRawMaidata` equivalent: raw maidata text + optional media files.
     * Media files are moved into `filesDir/songs/<songId>/`; [MediaPaths.workDir] is cleaned up.
     */
    suspend fun importRawMaidata(
        maidataText: String,
        audio: File? = null,
        bg: File? = null,
        video: File? = null,
        fallbackTitle: String? = null,
        cleanupDir: File? = null,
    ): LibrarySong = withContext(Dispatchers.IO) {
        try {
            if (maidataText.isBlank()) throw MaiTouchException("maidata.txt 内容为空")
            val meta = MaidataMetaParser.parse(maidataText)
            persistLocalSong(maidataText, meta, fallbackTitle, audio, bg, video)
        } finally {
            cleanupDir?.deleteRecursively()
        }
    }

    private fun persistLocalSong(
        maidataText: String,
        meta: MaidataMeta,
        fallbackTitle: String?,
        audioSrc: File?,
        bgSrc: File?,
        videoSrc: File?,
    ): LibrarySong {
        val id = "local-${System.currentTimeMillis()}-${(100000 + (0..899999).random()).toString(36)}"
        val destDir = localSongDir(id)
        destDir.mkdirs()
        val movedAudio = audioSrc?.let { moveInto(it, File(destDir, it.name)) }
        val movedBg = bgSrc?.let { moveInto(it, File(destDir, it.name)) }
        val movedVideo = videoSrc?.let { moveInto(it, File(destDir, it.name)) }
        val title = if (meta.title == "Imported Chart" && !fallbackTitle.isNullOrBlank()) {
            fallbackTitle
        } else {
            meta.title
        }
        return LibrarySong(
            id = id,
            source = SongSource.LOCAL,
            title = title,
            artist = meta.artist,
            bpm = meta.bpm,
            maidata = maidataText,
            levels = meta.levels,
            audioPath = movedAudio?.absolutePath,
            bgPath = movedBg?.absolutePath,
            videoPath = movedVideo?.absolutePath,
            addedAt = System.currentTimeMillis(),
        )
    }

    private fun moveInto(src: File, dest: File): File {
        dest.parentFile?.mkdirs()
        if (src.absolutePath == dest.absolutePath) return dest
        if (src.renameTo(dest)) return dest
        src.copyTo(dest, overwrite = true)
        src.delete()
        return dest
    }

    private fun copyUri(uri: Uri, dest: File, maxBytes: Long) {
        val input = context.contentResolver.openInputStream(uri) ?: throw MaiTouchException("无法打开所选文件")
        input.use { copyToFile(it, dest, maxBytes) }
    }

    private fun queryDisplayName(uri: Uri): String? {
        return try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
        } catch (_: Throwable) {
            uri.lastPathSegment
        }
    }

    private fun displayExtension(uri: Uri): String? {
        val name = queryDisplayName(uri) ?: uri.lastPathSegment ?: return null
        return name.substringAfterLast('.', "").lowercase().takeIf { it.isNotEmpty() && it.length <= 5 }
    }

    companion object {
        const val MAX_MAIDATA_BYTES: Long = 16L * 1024 * 1024
        const val MAX_BG_BYTES: Long = 32L * 1024 * 1024
        const val MAX_MEDIA_BYTES: Long = 400L * 1024 * 1024
        const val MAX_VIDEO_BYTES: Long = 800L * 1024 * 1024
        const val MAX_TOTAL_BYTES: Long = 2L * 1024 * 1024 * 1024
    }
}

private fun InputStream.readLimited(maxBytes: Long): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(16 * 1024)
    var total = 0L
    while (true) {
        val n = read(buf)
        if (n < 0) break
        total += n
        if (total > maxBytes) throw MaiTouchException("maidata 文件过大")
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}

private fun ZipInputStream.copyToFile(dest: File, maxBytes: Long): Long {
    dest.parentFile?.mkdirs()
    var total = 0L
    val buf = ByteArray(64 * 1024)
    dest.outputStream().use { out ->
        while (true) {
            val n = read(buf)
            if (n < 0) break
            total += n
            if (total > maxBytes) throw MaiTouchException("压缩包内媒体文件过大")
            out.write(buf, 0, n)
        }
    }
    return total
}

private fun copyToFile(input: InputStream, dest: File, maxBytes: Long): Long {
    dest.parentFile?.mkdirs()
    var total = 0L
    val buf = ByteArray(64 * 1024)
    input.use { ins ->
        dest.outputStream().use { out ->
            while (true) {
                val n = ins.read(buf)
                if (n < 0) break
                total += n
                if (total > maxBytes) throw MaiTouchException("所选文件过大")
                out.write(buf, 0, n)
            }
        }
    }
    return total
}
