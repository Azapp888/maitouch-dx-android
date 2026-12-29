package com.maitouch.dx.ui

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.maitouch.dx.audio.AudioEngine
import com.maitouch.dx.data.LibrarySong
import com.maitouch.dx.data.MediaRoutes
import com.maitouch.dx.data.PersonalBest
import com.maitouch.dx.data.PlayerSettings
import com.maitouch.dx.data.RemoteRepo
import com.maitouch.dx.data.SongRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File

sealed interface AppScreen {
    data object SongSelect : AppScreen
    data object Game : AppScreen
}

data class UiMessage(val id: Long, val text: String, val isError: Boolean = false)

/**
 * Application-level state holder for the single-Activity Compose UI:
 *  - Room-backed library / personal bests + DataStore settings & favorites as StateFlows
 *  - top-level navigation (`SongSelect` ↔ `Game`), with Settings and Result as overlays so the
 *    playfield stays alive underneath (web: modal dialogs over the play screen)
 *  - SAF import, remote library fetch, chorus preview and the active [GameSession].
 */
class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application
    val repo: SongRepository = SongRepository.get(application)
    val audio: AudioEngine = AudioEngine.get(application)

    private val _screen = MutableStateFlow<AppScreen>(AppScreen.SongSelect)
    val screen: StateFlow<AppScreen> = _screen
    private val _showSettings = MutableStateFlow(false)
    val showSettings: StateFlow<Boolean> = _showSettings
    private val _result = MutableStateFlow<ResultPayload?>(null)
    val result: StateFlow<ResultPayload?> = _result
    private val _session = MutableStateFlow<GameSession?>(null)
    val session: StateFlow<GameSession?> = _session
    private val _busy = MutableStateFlow<String?>(null)
    val busy: StateFlow<String?> = _busy
    private val _message = MutableStateFlow<UiMessage?>(null)
    val message: StateFlow<UiMessage?> = _message
    private val _libraryReady = MutableStateFlow(false)
    val libraryReady: StateFlow<Boolean> = _libraryReady

    val songs: StateFlow<List<LibrarySong>> = repo.songs
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val favorites: StateFlow<Set<String>> = repo.favorites
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())
    val personalBests: StateFlow<Map<String, PersonalBest>> = repo.personalBests
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())
    val settings: StateFlow<PlayerSettings> = repo.settingsStore.settings
        .stateIn(viewModelScope, SharingStarted.Eagerly, PlayerSettings.DEFAULT)

    private val prefs = application.getSharedPreferences("maitouch_ui_state", android.content.Context.MODE_PRIVATE)
    private val _preferredSlot = MutableStateFlow(prefs.getInt(KEY_PREFERRED_SLOT, 5))
    /** Difficulty focused in the song select (default MASTER, same as the web `preferredSlot`). */
    val preferredSlot: StateFlow<Int> = _preferredSlot

    @Volatile private var latestSettings: PlayerSettings = PlayerSettings.DEFAULT
    private var messageSeq = 0L

    init {
        audio.preloadSfx()
        viewModelScope.launch {
            repo.settingsStore.settings.collect { s ->
                latestSettings = s
                audio.applySettings(s)
            }
        }
        viewModelScope.launch {
            try {
                val seeded = repo.seedCatalogIfNeeded()
                if (seeded > 0) Log.i(TAG, "catalog seeded: $seeded songs")
            } catch (t: Throwable) {
                Log.e(TAG, "catalog seed failed", t)
                toast("内置曲库初始化失败: ${t.message}", true)
            } finally {
                _libraryReady.value = true
            }
        }
        // Original-server default: when the user has not set a custom media base, probe the
        // original MaiTouch DX routes (CN → INTL) and persist the reachable one.
        viewModelScope.launch {
            try {
                val stored = repo.settingsStore.settings.first()
                if (stored.remoteLibraryUrl.isBlank()) {
                    val detected = MediaRoutes.detect()
                    if (detected != null) {
                        updateSettings { it.copy(remoteLibraryUrl = detected) }
                        Log.i(TAG, "media route detected: $detected")
                    } else {
                        Log.w(TAG, "media route detection failed (offline?)")
                    }
                }
            } catch (t: Throwable) {
                Log.w(TAG, "media route detection error", t)
            }
        }
    }

    // ------------------------------------------------------------------ navigation

    fun play(song: LibrarySong, slot: Int, autoPlay: Boolean = false) {
        _result.value = null
        _showSettings.value = false
        _session.value?.release()
        _session.value = null
        setPreferredSlot(slot)
        viewModelScope.launch {
            if (latestSettings.autoPlay != autoPlay) {
                updateSettings { it.copy(autoPlay = autoPlay) }
            }
            val s = GameSession(
                song = song,
                initialDiffSlot = slot,
                repo = repo,
                audio = audio,
                scope = viewModelScope,
                settingsProvider = { latestSettings },
                onFinished = { payload -> _result.value = payload },
                onError = { msg -> toast(msg, true) },
            )
            _session.value = s
            _screen.value = AppScreen.Game
            s.start()
        }
    }

    fun exitToSongSelect() {
        _result.value = null
        _session.value?.release()
        _session.value = null
        _screen.value = AppScreen.SongSelect
    }

    fun openSettings() {
        if (_screen.value == AppScreen.Game) _session.value?.pausePlayback()
        _showSettings.value = true
    }

    fun closeSettings() {
        _showSettings.value = false
    }

    fun showResultNow() {
        _session.value?.finishNow()
    }

    /** Result → ↺ 再来一局. */
    fun retryFromResult() {
        val s = _session.value
        _result.value = null
        s?.consumeResult()
        s?.restartPlayback()
    }

    /** Result → 继续练习 (returns to the frozen playfield). */
    fun continuePractice() {
        val s = _session.value
        _result.value = null
        s?.consumeResult()
    }

    /** Result → 切换曲目. */
    fun switchSongFromResult() {
        exitToSongSelect()
    }

    // ------------------------------------------------------------------ settings

    fun updateSettings(transform: (PlayerSettings) -> PlayerSettings) {
        val next = transform(latestSettings)
        latestSettings = next
        viewModelScope.launch {
            runCatching { repo.settingsStore.saveSettings(next) }
                .onFailure { Log.w(TAG, "saveSettings failed", it) }
        }
    }

    fun resetSettings() = updateSettings { PlayerSettings.DEFAULT }

    fun cycleSpeed() = updateSettings {
        it.copy(playbackSpeed = GameSession.nextSpeedPreset(it.playbackSpeed))
    }

    fun toggleAutoPlay() = updateSettings { it.copy(autoPlay = !it.autoPlay) }

    fun cycleCenterDisplay() = updateSettings {
        val modes = CenterDisplayOrder
        val idx = modes.indexOf(it.centerDisplay).let { i -> if (i < 0) 0 else i }
        it.copy(centerDisplay = modes[(idx + 1) % modes.size])
    }

    // ------------------------------------------------------------------ favorites

    fun toggleFavorite(songId: String) {
        viewModelScope.launch {
            runCatching { repo.toggleFavorite(songId) }
                .onFailure { toast("收藏失败: ${it.message}", true) }
        }
    }

    fun setPreferredSlot(slot: Int) {
        _preferredSlot.value = slot
        prefs.edit().putInt(KEY_PREFERRED_SLOT, slot).apply()
    }

    // ------------------------------------------------------------------ imports (SAF)

    fun importZip(uri: Uri) = runBusy("正在导入压缩包…") {
        val name = queryDisplayName(uri)
        val song = repo.importZip(uri, name)
        "已导入：${song.title}（${song.levels.size} 个难度）"
    }

    fun readMaidataText(uri: Uri, onLoaded: (String) -> Unit) {
        viewModelScope.launch {
            try {
                val text = repo.readMaidataText(uri)
                onLoaded(text)
            } catch (t: Throwable) {
                toast(t.message ?: "读取 maidata 失败", true)
            }
        }
    }

    fun updateImportedMedia(
        maidataText: String,
        audioUri: Uri?,
        bgUri: Uri?,
        videoUri: Uri?,
        onDone: (Boolean) -> Unit,
    ) {
        if (_busy.value != null) return
        viewModelScope.launch {
            _busy.value = "正在导入谱面…"
            try {
                val song = repo.importRawMaidata(maidataText, audioUri, bgUri, videoUri, null)
                toast("已导入：${song.title}")
                onDone(true)
            } catch (t: Throwable) {
                toast(t.message ?: "导入失败", true)
                onDone(false)
            } finally {
                _busy.value = null
            }
        }
    }

    // ------------------------------------------------------------------ remote library

    fun fetchRemoteLibrary(url: String, onLoaded: (Int) -> Unit) {
        val clean = url.trim()
        if (clean.isEmpty()) {
            toast("请输入远端曲库地址", true)
            return
        }
        if (!RemoteRepo.isValidRemoteUrl(clean)) {
            toast("远端曲库地址无效（需 http:// 或 https:// 开头）", true)
            return
        }
        if (_busy.value != null) return
        viewModelScope.launch {
            _busy.value = "正在拉取远端曲库索引…"
            try {
                updateSettings { it.copy(remoteLibraryUrl = clean) }
                val list = repo.fetchAndStoreRemoteLibrary(clean)
                toast("成功加载 ${list.size} 首远程谱面")
                onLoaded(list.size)
            } catch (t: Throwable) {
                toast(t.message ?: "拉取远端曲库失败", true)
                onLoaded(-1)
            } finally {
                _busy.value = null
            }
        }
    }

    fun reloadBundledCatalog() {
        if (_busy.value != null) return
        viewModelScope.launch {
            _busy.value = "正在重载内置曲库…"
            try {
                val n = repo.resetBundledCatalog()
                toast("内置曲库已重载：$n 首")
            } catch (t: Throwable) {
                toast(t.message ?: "重载失败", true)
            } finally {
                _busy.value = null
            }
        }
    }

    // ------------------------------------------------------------------ chorus preview

    /**
     * Bounded 256 KB chorus preview for the highlighted remote song (web: `schedulePreview` /
     * `loadBoundedPreview`: 240 ms debounce, HTTP Range, loop at 45 %). Call from a
     * `LaunchedEffect(selectedSongId, previewEnabled)` so cancellation aborts the request and
     * no server-side streaming happens while scrolling quickly.
     */
    suspend fun previewChorus(song: LibrarySong?, enabled: Boolean) {
        if (!enabled || song == null || song.source.wire != "remote") {
            audio.stopPreview()
            return
        }
        val url = repo.trackUrlOf(song, latestSettings.remoteLibraryUrl)
        if (url == null) {
            audio.stopPreview()
            return
        }
        kotlinx.coroutines.delay(240)
        val bytes = repo.remote.fetchRangeBytes(url, RemoteRepo.PREVIEW_MAX_BYTES)
        if (bytes == null || bytes.isEmpty()) return
        kotlin.coroutines.coroutineContext.ensureActive()
        if (!enabled) return
        val file = File(app.cacheDir, "preview/chorus_preview.mp3")
        file.parentFile?.mkdirs()
        val ok = withIo { file.writeBytes(bytes); true } ?: false
        if (ok) {
            audio.stopPreview()
            audio.playPreviewFile(file)
        }
    }

    fun stopPreview() = audio.stopPreview()

    // ------------------------------------------------------------------ messages / helpers

    fun toast(text: String, isError: Boolean = false) {
        _message.value = UiMessage(++messageSeq, text, isError)
    }

    fun consumeMessage(id: Long) {
        if (_message.value?.id == id) _message.value = null
    }

    private fun runBusy(label: String, block: suspend () -> String) {
        if (_busy.value != null) return
        viewModelScope.launch {
            _busy.value = label
            try {
                val msg = block()
                toast(msg)
            } catch (t: Throwable) {
                Log.w(TAG, "import failed", t)
                toast(t.message ?: "操作失败", true)
            } finally {
                _busy.value = null
            }
        }
    }

    private suspend fun <T> withIo(block: () -> T): T? = kotlinx.coroutines.withContext(Dispatchers.IO) {
        runCatching(block).getOrNull()
    }

    private fun queryDisplayName(uri: Uri): String? = try {
        app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    } catch (_: Throwable) {
        null
    }

    override fun onCleared() {
        _session.value?.release()
        _session.value = null
        super.onCleared()
    }

    companion object {
        private const val TAG = "MaiViewModel"
        private const val KEY_PREFERRED_SLOT = "preferred_slot"

        /** Order used by the web's tap-the-score-pill cycle (`centerModes` in src/main.ts). */
        val CenterDisplayOrder = listOf(
            com.maitouch.dx.data.CenterDisplayMode.ACH_ADD,
            com.maitouch.dx.data.CenterDisplayMode.ACH_SUB_101,
            com.maitouch.dx.data.CenterDisplayMode.COMBO,
            com.maitouch.dx.data.CenterDisplayMode.DX_SCORE,
        )
    }
}
