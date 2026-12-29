package com.maitouch.dx.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.maitouch.dx.data.LibrarySong
import com.maitouch.dx.data.PersonalBest
import com.maitouch.dx.data.PlayerSettings
import com.maitouch.dx.data.SongLevelEntry
import com.maitouch.dx.data.SongSource
import com.maitouch.dx.data.pbKey

/**
 * Official maimai DX-style song select (port of src/songSelect.ts):
 *  - 6 category modes: 曲风 / 等级 / 版本 / 评级 / 收藏 / 全曲 with their official sub-folders
 *  - official cabinet sort orders + "仅 BGA" filter + live search (title / kana / artist / designer / id)
 *  - DX ⇄ スタンダード counterpart switch, 宴会場 stamp/comment, folder CLEAR/SSS/FC/AP counters
 *  - LazyColumn list; single column on phones, two panes on tablets / landscape (WindowSizeClass)
 *  - 256 KB chorus preview via HTTP Range for remote songs
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SongSelectScreen(
    viewModel: MainViewModel,
    songs: List<LibrarySong>,
    favorites: Set<String>,
    personalBests: Map<String, PersonalBest>,
    settings: PlayerSettings,
    preferredSlot: Int,
    libraryReady: Boolean,
    twoPane: Boolean,
    onPlay: (LibrarySong, Int, Boolean) -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val mediaBase = settings.remoteLibraryUrl

    var mode by rememberSaveable { mutableStateOf(CategoryMode.GENRE) }
    var subId by rememberSaveable { mutableStateOf(SongSelectCatalog.defaultSubFolder(CategoryMode.GENRE)) }
    var sortMode by rememberSaveable { mutableStateOf(SortMode.DEFAULT) }
    var query by rememberSaveable { mutableStateOf("") }
    var bgaOnly by rememberSaveable { mutableStateOf(false) }
    var previewEnabled by rememberSaveable { mutableStateOf(true) }
    var selectedSongId by rememberSaveable { mutableStateOf<String?>(null) }
    // Web mutates entry.lockedSlot when a diff pill is pressed; native keeps a per-song override.
    var slotOverride by remember { mutableStateOf<Pair<String, Int>?>(null) }
    var showImport by remember { mutableStateOf(false) }
    var showSortMenu by remember { mutableStateOf(false) }

    // If only built-in/local songs exist, land on ALL → LOCAL_ONLY cleanly (web setSongs()).
    var autoSwitched by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(songs.size, libraryReady) {
        if (!autoSwitched && libraryReady && songs.isNotEmpty() && songs.none { it.source == SongSource.REMOTE }) {
            autoSwitched = true
            mode = CategoryMode.ALL
            subId = "ALL_SONGS"
        }
    }

    val subFolders = remember(mode) { SongSelectCatalog.subFolders(mode) }
    if (subFolders.none { it.id == subId }) {
        subId = subFolders.firstOrNull()?.id ?: subId
    }
    val folderCounts = remember(songs, mode, favorites, personalBests, preferredSlot) {
        subFolders.associate { tab ->
            tab.id to SongSelectQuery.buildEntriesForFolder(songs, mode, tab.id, preferredSlot, favorites, personalBests).size
        }
    }
    val entries = remember(songs, mode, subId, preferredSlot, favorites, personalBests, query, bgaOnly, sortMode) {
        SongSelectQuery.applyFilter(
            allSongs = songs,
            mode = mode,
            subId = subId,
            preferredSlot = preferredSlot,
            favorites = favorites,
            personalBests = personalBests,
            searchQuery = query,
            bgaOnly = bgaOnly,
            sortMode = sortMode,
        )
    }
    val selectedIndex = entries.indexOfFirst { it.song.id == selectedSongId }.let { if (it < 0) 0 else it }
    val selected = entries.getOrNull(selectedIndex)
    LaunchedEffect(selected?.song?.id, entries.size) {
        if (selected != null && selected.song.id != selectedSongId) selectedSongId = selected.song.id
    }
    val stats = remember(entries, preferredSlot, personalBests) {
        SongSelectQuery.folderStats(entries, preferredSlot, personalBests)
    }
    val activeColor = subFolders.firstOrNull { it.id == subId }?.color ?: 0xFF38BDF8

    // ---- chorus preview (debounced 240 ms, 256 KB Range, cancelled on scroll)
    LaunchedEffect(selected?.song?.id, previewEnabled, mediaBase) {
        viewModel.previewChorus(selected?.song, previewEnabled)
    }
    DisposableEffect(Unit) {
        onDispose { viewModel.stopPreview() }
    }

    fun moveSelection(delta: Int) {
        if (entries.isEmpty()) return
        val n = entries.size
        val next = ((selectedIndex + delta) % n + n) % n
        selectedSongId = entries[next].song.id
        slotOverride = null
        viewModel.audio.playUiTick()
    }

    fun selectMode(m: CategoryMode) {
        if (mode == m) return
        viewModel.audio.playUiTick()
        mode = m
        subId = SongSelectCatalog.defaultSubFolder(m)
        slotOverride = null
    }

    fun resolvedSlotOf(entry: SelectableEntry?, song: LibrarySong): Int {
        val preferred = (slotOverride?.takeIf { it.first == song.id }?.second) ?: entry?.lockedSlot ?: preferredSlot
        return song.resolvedLevel(preferred).slot
    }

    fun switchCounterpart() {
        val cur = selected ?: return
        val targetId = cur.song.counterpartId ?: return
        val idx = entries.indexOfFirst { it.song.id == targetId }
        if (idx >= 0) {
            viewModel.audio.playUiDiff(5)
            selectedSongId = targetId
            slotOverride = null
            return
        }
        val counterpart = songs.firstOrNull { it.id == targetId } ?: return
        viewModel.audio.playUiDiff(5)
        mode = CategoryMode.GENRE
        subId = counterpart.genre ?: "maimai"
        query = ""
        bgaOnly = false
        selectedSongId = targetId
        slotOverride = null
    }

    fun playSelected(auto: Boolean) {
        val entry = selected ?: return
        val slot = resolvedSlotOf(entry, entry.song)
        viewModel.audio.playUiDecide()
        onPlay(entry.song, slot, auto)
    }

    val content: @Composable () -> Unit = {
        if (twoPane) {
            Row(
                modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Column(modifier = Modifier.weight(1.05f).fillMaxHeight()) {
                    SongSelectHeader(query, { query = it }, onOpenImport = { showImport = true }, onOpenSettings = onOpenSettings)
                    Spacer(Modifier.height(8.dp))
                    SongSelectFilters(
                        sortMode, { showSortMenu = true }, bgaOnly, { bgaOnly = it },
                        previewEnabled, { previewEnabled = it }, query.isNotBlank(),
                        onPreviewToggle = {
                            previewEnabled = !previewEnabled
                            if (!previewEnabled) viewModel.stopPreview()
                        },
                    )
                    Spacer(Modifier.height(6.dp))
                    CategoryModeRow(mode, ::selectMode)
                    Spacer(Modifier.height(6.dp))
                    SubFolderRow(subFolders, subId, folderCounts, { tab ->
                        viewModel.audio.playUiTick()
                        subId = tab.id
                        slotOverride = null
                    })
                    Spacer(Modifier.height(4.dp))
                    FolderStatsRow(stats, selectedIndex, entries.size)
                    Spacer(Modifier.height(6.dp))
                    SongList(
                        entries = entries,
                        selectedSongId = selected?.song?.id,
                        preferredSlot = preferredSlot,
                        slotOverride = slotOverride,
                        personalBests = personalBests,
                        favorites = favorites,
                        mediaBase = mediaBase,
                        libraryReady = libraryReady,
                        query = query,
                        accent = activeColor,
                        onSelect = { e ->
                            if (e.song.id == selected?.song?.id) playSelected(false) else {
                                selectedSongId = e.song.id
                                slotOverride = null
                                viewModel.audio.playUiTick()
                            }
                        },
                        onFavorite = { viewModel.toggleFavorite(it) },
                        onLongPressPlay = { e -> viewModel.audio.playUiDecide(); onPlay(e.song, resolvedSlotOf(e, e.song), false) },
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                    )
                }
                Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
                    SelectedSongCard(
                        song = selected?.song,
                        entry = selected,
                        resolvedSlot = selected?.let { resolvedSlotOf(it, it.song) } ?: preferredSlot,
                        personalBests = personalBests,
                        favorites = favorites,
                        mediaBase = mediaBase,
                        twoPane = true,
                        autoPlay = settings.autoPlay,
                        onPlay = { playSelected(false) },
                        onAutoPlay = { playSelected(true) },
                        onFavorite = { selected?.song?.let { viewModel.toggleFavorite(it.id) } },
                        onSwitchCounterpart = ::switchCounterpart,
                        onSelectSlot = { slot ->
                            selected?.let { e ->
                                slotOverride = e.song.id to slot
                                viewModel.setPreferredSlot(slot)
                            }
                            viewModel.audio.playUiDiff(slot)
                        },
                        modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        MaiPill("◀ 上一首", { moveSelection(-1) }, enabled = entries.isNotEmpty(), modifier = Modifier.weight(1f))
                        MaiPill("下一首 ▶", { moveSelection(1) }, enabled = entries.isNotEmpty(), modifier = Modifier.weight(1f))
                    }
                }
            }
        } else {
            Column(modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 8.dp)) {
                SongSelectHeader(query, { query = it }, onOpenImport = { showImport = true }, onOpenSettings = onOpenSettings)
                Spacer(Modifier.height(6.dp))
                SongSelectFilters(
                    sortMode, { showSortMenu = true }, bgaOnly, { bgaOnly = it },
                    previewEnabled, { previewEnabled = it }, query.isNotBlank(),
                    onPreviewToggle = {
                        previewEnabled = !previewEnabled
                        if (!previewEnabled) viewModel.stopPreview()
                    },
                )
                Spacer(Modifier.height(4.dp))
                CategoryModeRow(mode, ::selectMode)
                Spacer(Modifier.height(4.dp))
                SubFolderRow(subFolders, subId, folderCounts, { tab ->
                    viewModel.audio.playUiTick()
                    subId = tab.id
                    slotOverride = null
                })
                Spacer(Modifier.height(2.dp))
                FolderStatsRow(stats, selectedIndex, entries.size)
                Spacer(Modifier.height(4.dp))
                SongList(
                    entries = entries,
                    selectedSongId = selected?.song?.id,
                    preferredSlot = preferredSlot,
                    slotOverride = slotOverride,
                    personalBests = personalBests,
                    favorites = favorites,
                    mediaBase = mediaBase,
                    libraryReady = libraryReady,
                    query = query,
                    accent = activeColor,
                    onSelect = { e ->
                        if (e.song.id == selected?.song?.id) playSelected(false) else {
                            selectedSongId = e.song.id
                            slotOverride = null
                            viewModel.audio.playUiTick()
                        }
                    },
                    onFavorite = { viewModel.toggleFavorite(it) },
                    onLongPressPlay = { e -> viewModel.audio.playUiDecide(); onPlay(e.song, resolvedSlotOf(e, e.song), false) },
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                )
                Spacer(Modifier.height(6.dp))
                SelectedSongCard(
                    song = selected?.song,
                    entry = selected,
                    resolvedSlot = selected?.let { resolvedSlotOf(it, it.song) } ?: preferredSlot,
                    personalBests = personalBests,
                    favorites = favorites,
                    mediaBase = mediaBase,
                    twoPane = false,
                    autoPlay = settings.autoPlay,
                    onPlay = { playSelected(false) },
                    onAutoPlay = { playSelected(true) },
                    onFavorite = { selected?.song?.let { viewModel.toggleFavorite(it.id) } },
                    onSwitchCounterpart = ::switchCounterpart,
                    onSelectSlot = { slot ->
                        selected?.let { e ->
                            slotOverride = e.song.id to slot
                            viewModel.setPreferredSlot(slot)
                        }
                        viewModel.audio.playUiDiff(slot)
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        DropdownMenu(expanded = showSortMenu, onDismissRequest = { showSortMenu = false }) {
            SortMode.entries.forEach { sm ->
                DropdownMenuItem(
                    text = {
                        Text(
                            sm.label,
                            color = if (sm == sortMode) MaiColors.Cyan else MaiColors.Text,
                            fontWeight = if (sm == sortMode) FontWeight.Bold else FontWeight.Normal,
                        )
                    },
                    onClick = {
                        sortMode = sm
                        showSortMenu = false
                        viewModel.audio.playUiTick()
                    },
                )
            }
        }
    }

    Box(modifier = modifier.fillMaxSize().safeDrawingPadding()) {
        content()
    }

    if (showImport) {
        ImportDialog(
            viewModel = viewModel,
            onDismiss = { showImport = false },
        )
    }
}

@Composable
private fun SongSelectHeader(
    query: String,
    onQueryChange: (String) -> Unit,
    onOpenImport: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(Brush.linearGradient(listOf(MaiColors.Cyan, MaiColors.Pink)))
                    .padding(horizontal = 10.dp, vertical = 5.dp),
            ) {
                Text("MaiTouch DX", color = Color(0xFF06101E), fontWeight = FontWeight.Black, fontSize = 15.sp)
            }
            Spacer(Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text("SELECT MUSIC", color = MaiColors.Text, fontSize = 15.sp, fontWeight = FontWeight.Black, letterSpacing = 1.5.sp)
                Text("官机曲库 · 原生 Android 版", color = MaiColors.TextDim, fontSize = 10.sp, maxLines = 1)
            }
            MaiPill("导入", onClick = onOpenImport, accent = MaiColors.Pink, fontSize = 12)
            Spacer(Modifier.width(6.dp))
            MaiPill("设置", onClick = onOpenSettings, fontSize = 12)
        }
        OutlinedTextField(
            value = query,
            onValueChange = onQueryChange,
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            placeholder = { Text("搜索曲名 / 假名 / 曲师 / 谱师…", color = MaiColors.TextDim, fontSize = 13.sp) },
            textStyle = androidx.compose.ui.text.TextStyle(color = MaiColors.Text, fontSize = 14.sp),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            shape = RoundedCornerShape(50),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = MaiColors.Cyan,
                unfocusedBorderColor = MaiColors.Border,
                cursorColor = MaiColors.Cyan,
                focusedContainerColor = Color(0x14FFFFFF),
                unfocusedContainerColor = Color(0x0EFFFFFF),
            ),
        )
    }
}

@Composable
private fun SongSelectFilters(
    sortMode: SortMode,
    onOpenSort: () -> Unit,
    bgaOnly: Boolean,
    onBgaOnly: (Boolean) -> Unit,
    previewEnabled: Boolean,
    onPreviewEnabled: (Boolean) -> Unit,
    hasQuery: Boolean,
    onPreviewToggle: () -> Unit,
) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        MaiPill("${sortMode.label} ▾", onOpenSort, fontSize = 12, horizontalPadding = 12.dp, verticalPadding = 6.dp)
        MaiPill("仅 BGA", { onBgaOnly(!bgaOnly) }, active = bgaOnly, accent = MaiColors.Pink, fontSize = 12, horizontalPadding = 12.dp, verticalPadding = 6.dp)
        MaiPill(if (previewEnabled) "🔊 试听" else "🔇 静音", onPreviewToggle, active = previewEnabled, accent = MaiColors.Green, fontSize = 12, horizontalPadding = 12.dp, verticalPadding = 6.dp)
        if (hasQuery) {
            Text("搜索范围为全部曲目", color = MaiColors.Amber, fontSize = 11.sp, modifier = Modifier.align(Alignment.CenterVertically))
        }
    }
}

@Composable
private fun CategoryModeRow(mode: CategoryMode, onSelect: (CategoryMode) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        CategoryMode.entries.forEach { m ->
            val active = m == mode
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (active) Brush.horizontalGradient(listOf(Color(0xFF2563EB), Color(0xFF38BDF8))) else Brush.horizontalGradient(listOf(Color(0x16FFFFFF), Color(0x16FFFFFF))))
                    .border(1.dp, if (active) Color.Transparent else MaiColors.Border, RoundedCornerShape(10.dp))
                    .clickable { onSelect(m) }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                Text(
                    m.label,
                    color = if (active) Color(0xFF04101E) else MaiColors.Text,
                    fontSize = 12.sp,
                    fontWeight = if (active) FontWeight.Black else FontWeight.SemiBold,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun SubFolderRow(
    subFolders: List<SubFolder>,
    activeId: String,
    counts: Map<String, Int>,
    onSelect: (SubFolder) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        subFolders.forEach { tab ->
            val active = tab.id == activeId
            val color = Color(tab.color)
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(color.copy(alpha = if (active) 0.26f else 0.08f))
                    .border(1.dp, color.copy(alpha = if (active) 0.95f else 0.32f), RoundedCornerShape(50))
                    .clickable { onSelect(tab) }
                    .padding(start = 12.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(tab.label, color = if (active) Color.White else MaiColors.Text, fontSize = 12.sp, fontWeight = if (active) FontWeight.Bold else FontWeight.Medium, maxLines = 1)
                Spacer(Modifier.width(6.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(color.copy(alpha = 0.28f))
                        .padding(horizontal = 5.dp, vertical = 1.dp),
                ) {
                    Text("${counts[tab.id] ?: 0}", color = Color(0xFFEAF4FF), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
private fun FolderStatsRow(stats: FolderStats, selectedIndex: Int, total: Int) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        StatPill("CLEAR ${stats.cleared}/${stats.total}", MaiColors.Cyan)
        StatPill("SSS ${stats.sss}", MaiColors.Amber)
        StatPill("FC ${stats.fc}", MaiColors.Green)
        StatPill("AP ${stats.ap}", MaiColors.Pink)
        Spacer(Modifier.weight(1f))
        Text("${if (total == 0) 0 else selectedIndex + 1} / $total", color = MaiColors.TextDim, fontSize = 11.sp)
    }
}

@Composable
private fun StatPill(text: String, color: Color) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(color.copy(alpha = 0.14f))
            .padding(horizontal = 7.dp, vertical = 2.dp),
    ) {
        Text(text, color = color, fontSize = 10.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun SongList(
    entries: List<SelectableEntry>,
    selectedSongId: String?,
    preferredSlot: Int,
    slotOverride: Pair<String, Int>?,
    personalBests: Map<String, PersonalBest>,
    favorites: Set<String>,
    mediaBase: String,
    libraryReady: Boolean,
    query: String,
    accent: Long,
    onSelect: (SelectableEntry) -> Unit,
    onFavorite: (String) -> Unit,
    onLongPressPlay: (SelectableEntry) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (entries.isEmpty()) {
        Box(modifier = modifier, contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(if (!libraryReady) "正在载入曲库…" else "此文件夹暂无曲目", color = MaiColors.TextDim, fontSize = 14.sp)
                if (libraryReady && query.isBlank()) {
                    Text("可切换分类、在设置里配置远端曲库地址，或导入本地 zip / maidata.txt", color = MaiColors.TextDim.copy(alpha = 0.7f), fontSize = 11.sp)
                }
            }
        }
        return
    }
    val listState = rememberLazyListState()
    val selectedIndex = entries.indexOfFirst { it.song.id == selectedSongId }.let { if (it < 0) 0 else it }
    LaunchedEffect(selectedIndex, entries.size) {
        if (entries.isNotEmpty()) runCatching { listState.animateScrollToItem(maxOf(0, selectedIndex - 2)) }
    }
    LazyColumn(
        state = listState,
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(6.dp),
        contentPadding = PaddingValues(bottom = 6.dp),
    ) {
        items(items = entries, key = { "${it.song.id}#${it.lockedSlot ?: 0}" }) { entry ->
            val song = entry.song
            val preferred = slotOverride?.takeIf { it.first == song.id }?.second ?: entry.lockedSlot ?: preferredSlot
            val lv = song.resolvedLevel(preferred)
            val slot = lv.slot
            val pb = personalBests[pbKey(song.id, slot)]
            val isSelected = song.id == selectedSongId
            val color = Color(SongSelectCatalog.accentColor(song, slot))
            SongRow(
                song = song,
                level = lv,
                slot = slot,
                pb = pb,
                favorite = favorites.contains(song.id),
                selected = isSelected,
                accent = color,
                mediaBase = mediaBase,
                onClick = { onSelect(entry) },
                onFavorite = { onFavorite(song.id) },
                onLongClick = { onLongPressPlay(entry) },
            )
        }
    }
}

@Composable
private fun SongRow(
    song: LibrarySong,
    level: SongLevelEntry,
    slot: Int,
    pb: PersonalBest?,
    favorite: Boolean,
    selected: Boolean,
    accent: Color,
    mediaBase: String,
    onClick: () -> Unit,
    onFavorite: () -> Unit,
    onLongClick: () -> Unit,
) {
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (selected) accent.copy(alpha = 0.16f) else Color(0x12FFFFFF))
            .border(if (selected) 1.5.dp else 1.dp, if (selected) accent else MaiColors.Border, shape)
            .clickable(onClick = onClick)
            .padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box {
            JacketImage(spec = song.bgPath ?: song.remoteBgUrl, mediaBase = mediaBase, modifier = Modifier.size(52.dp), corner = 9)
            if (song.chartType == LibrarySong.TYPE_UTAGE && !song.utageKanji.isNullOrBlank()) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(2.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(Color(0xCCEC4899))
                        .padding(horizontal = 3.dp, vertical = 1.dp),
                ) {
                    Text(song.utageKanji ?: "宴", color = Color.White, fontSize = 9.sp, fontWeight = FontWeight.Black)
                }
            }
        }
        Spacer(Modifier.width(9.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    song.title,
                    color = MaiColors.Text,
                    fontSize = 14.sp,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (song.hasBga) {
                    Spacer(Modifier.width(5.dp))
                    TagChip("BGA", MaiColors.Cyan)
                }
                if (song.source == SongSource.LOCAL) {
                    Spacer(Modifier.width(4.dp))
                    TagChip("本地", MaiColors.Amber)
                }
            }
            Spacer(Modifier.height(2.dp))
            Text(
                "${song.artist} · BPM ${song.bpm.toInt()}",
                color = MaiColors.TextDim,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(3.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                val meta = SongSelectCatalog.diffMeta(song, slot, level)
                Text(meta.short, color = Color(meta.color), fontSize = 10.sp, fontWeight = FontWeight.Black)
                Text(level.displayLevel(song.chartType), color = Color(meta.color), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                if (level.constant != null) {
                    Text(fmtFixed(level.constant, 1), color = MaiColors.TextDim, fontSize = 10.sp)
                }
                if (pb != null) {
                    Text("${pb.rank} ${fmtAch1(pb.achievement)}", color = MaiColors.Amber, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                }
                if (pb?.clearLamp?.isNotBlank() == true && pb.clearLamp != "NONE") {
                    Text(pb.clearLamp, color = MaiColors.Green, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        Spacer(Modifier.width(6.dp))
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .clickable(onClick = onFavorite)
                .padding(6.dp),
        ) {
            Text(if (favorite) "♥" else "♡", color = if (favorite) MaiColors.Pink else MaiColors.TextDim, fontSize = 18.sp)
        }
    }
}

@Composable
private fun TagChip(text: String, color: Color) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(4.dp))
            .background(color.copy(alpha = 0.2f))
            .padding(horizontal = 4.dp, vertical = 1.dp),
    ) {
        Text(text, color = color, fontSize = 9.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun SelectedSongCard(
    song: LibrarySong?,
    entry: SelectableEntry?,
    resolvedSlot: Int,
    personalBests: Map<String, PersonalBest>,
    favorites: Set<String>,
    mediaBase: String,
    twoPane: Boolean,
    autoPlay: Boolean,
    onPlay: () -> Unit,
    onAutoPlay: () -> Unit,
    onFavorite: () -> Unit,
    onSwitchCounterpart: () -> Unit,
    onSelectSlot: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    GlassPanel(modifier = modifier, corner = 18.dp, contentPadding = PaddingValues(12.dp)) {
        if (song == null) {
            Text("未选择曲目", color = MaiColors.TextDim, fontSize = 13.sp)
            return@GlassPanel
        }
        val lv = song.resolvedLevel(resolvedSlot)
        val slot = lv.slot
        val pb = personalBests[pbKey(song.id, slot)]
        val accent = Color(SongSelectCatalog.accentColor(song, slot))
        val isFav = favorites.contains(song.id)
        if (twoPane) {
            Row(verticalAlignment = Alignment.Top) {
                JacketImage(spec = song.bgPath ?: song.remoteBgUrl, mediaBase = mediaBase, modifier = Modifier.width(170.dp).height(170.dp), corner = 16)
                Spacer(Modifier.width(14.dp))
                Column(modifier = Modifier.weight(1f)) {
                    SongDetailInfo(song, lv, accent, pb, mediaBase)
                    Spacer(Modifier.height(8.dp))
                    SongActionRow(song, isFav, autoPlay, onPlay = onPlay, onAutoPlay = onAutoPlay, onFavorite = onFavorite, onSwitchCounterpart = onSwitchCounterpart)
                }
            }
            Spacer(Modifier.height(10.dp))
        } else {
            Row(verticalAlignment = Alignment.Top) {
                JacketImage(spec = song.bgPath ?: song.remoteBgUrl, mediaBase = mediaBase, modifier = Modifier.size(66.dp), corner = 12)
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    SongDetailInfo(song, lv, accent, pb, mediaBase, compact = true)
                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        MaiPill("▶ PLAY", onPlay, accent = MaiColors.Cyan, active = true, fontSize = 13, horizontalPadding = 18.dp, verticalPadding = 8.dp)
                        MaiPill(if (autoPlay) "AUTO ✓" else "AUTO 看谱", onAutoPlay, accent = MaiColors.Amber, active = autoPlay, fontSize = 12)
                        MaiPill(if (isFav) "♥ 已收藏" else "♡ 收藏", onFavorite, accent = MaiColors.Pink, active = isFav, fontSize = 12)
                        if (song.counterpartId != null) {
                            MaiPill(if (song.chartType == LibrarySong.TYPE_DX) "⇄ STD" else "⇄ DX", onSwitchCounterpart, accent = MaiColors.Purple, fontSize = 12)
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        // Difficulty dock: every available chart of the song, current one highlighted.
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            song.levels.sortedBy { it.slot }.forEach { l ->
                val meta = SongSelectCatalog.diffMeta(song, l.slot, l)
                val active = l.slot == slot
                val c = Color(meta.color)
                val lpb = personalBests[pbKey(song.id, l.slot)]
                Column(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(c.copy(alpha = if (active) 0.28f else 0.10f))
                        .border(if (active) 1.5.dp else 1.dp, if (active) c else c.copy(alpha = 0.35f), RoundedCornerShape(10.dp))
                        .clickable { onSelectSlot(l.slot) }
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(meta.short, color = c, fontSize = 10.sp, fontWeight = FontWeight.Black)
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(l.displayLevel(song.chartType), color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        if (l.constant != null) {
                            Spacer(Modifier.width(3.dp))
                            Text(fmtFixed(l.constant, 1), color = MaiColors.TextDim, fontSize = 9.sp)
                        }
                    }
                    Text(
                        if (lpb != null) "${lpb.rank} ${fmtAch1(lpb.achievement)}%" else l.designer?.takeIf { it != "-" } ?: " ",
                        color = if (lpb != null) MaiColors.Amber else MaiColors.TextDim,
                        fontSize = 9.sp,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun SongDetailInfo(
    song: LibrarySong,
    lv: SongLevelEntry,
    accent: Color,
    pb: PersonalBest?,
    mediaBase: String,
    compact: Boolean = false,
) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        ChartTypePill(song.chartTypeTag)
        if (!song.version.isNullOrBlank()) TagChip(song.version ?: "", MaiColors.Purple)
        if (song.hasBga) TagChip("BGA", MaiColors.Cyan)
        if (song.source == SongSource.REMOTE && mediaBase.isBlank()) TagChip("未配置媒体源", MaiColors.Amber)
    }
    Spacer(Modifier.height(3.dp))
    Text(
        song.title,
        color = Color.White,
        fontSize = if (compact) 15.sp else 20.sp,
        fontWeight = FontWeight.Black,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
    Text(song.artist, color = MaiColors.TextDim, fontSize = if (compact) 11.sp else 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    if (!song.utageComment.isNullOrBlank() && !compact) {
        Text("「${song.utageComment}」", color = MaiColors.Pink, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
    Spacer(Modifier.height(3.dp))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        MetaText("BPM ${song.bpm.toInt()}")
        MetaText("定数 ${lv.constant?.let { fmtFixed(it, 1) } ?: lv.level}")
        if (lv.maxNotes != null) MetaText("NOTES ${lv.maxNotes}")
        if (!lv.designer.isNullOrBlank() && lv.designer != "-") MetaText("譜面: ${lv.designer}")
        if (!song.sortName.isNullOrBlank()) MetaText(song.sortName ?: "")
    }
    Spacer(Modifier.height(4.dp))
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (pb != null) {
            Text(fmtAch(pb.achievement), color = accent, fontSize = 16.sp, fontWeight = FontWeight.Black)
            if (pb.clearLamp.isNotBlank() && pb.clearLamp != "NONE") {
                Text(pb.clearLamp, color = MaiColors.Pink, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
            if (pb.dxStars > 0) Text(stars(pb.dxStars), color = MaiColors.Gold, fontSize = 12.sp)
            Text("PB ${pb.dxScore}/${pb.maxDxScore}", color = MaiColors.TextDim, fontSize = 11.sp)
        } else {
            Text("NEW · 点击 PLAY 开始演奏", color = MaiColors.TextDim, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun MetaText(text: String) {
    Text(text, color = MaiColors.TextDim, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun ChartTypePill(tag: String) {
    val (label, color) = when (tag) {
        "STD" -> "スタンダード" to Color(0xFF3B82F6)
        "UTAGE" -> "宴" to Color(0xFFEC4899)
        "LAB" -> "LAB" to Color(0xFF22C55E)
        else -> tag to Color(0xFFF472B6)
    }
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(5.dp))
            .background(color.copy(alpha = 0.24f))
            .border(1.dp, color.copy(alpha = 0.6f), RoundedCornerShape(5.dp))
            .padding(horizontal = 6.dp, vertical = 1.dp),
    ) {
        Text(label, color = color, fontSize = 10.sp, fontWeight = FontWeight.Black)
    }
}

@Composable
private fun SongActionRow(
    song: LibrarySong,
    favorite: Boolean,
    autoPlay: Boolean,
    onPlay: () -> Unit,
    onAutoPlay: () -> Unit,
    onFavorite: () -> Unit,
    onSwitchCounterpart: () -> Unit,
) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        MaiPill("▶ PLAY", onPlay, accent = MaiColors.Cyan, active = true, fontSize = 15, horizontalPadding = 24.dp, verticalPadding = 10.dp)
        MaiPill(if (autoPlay) "AUTO ✓" else "AUTO 看谱", onAutoPlay, accent = MaiColors.Amber, active = autoPlay, fontSize = 13)
        MaiPill(if (favorite) "♥ 已收藏" else "♡ 收藏", onFavorite, accent = MaiColors.Pink, active = favorite, fontSize = 13)
        if (song.counterpartId != null) {
            MaiPill(if (song.chartType == LibrarySong.TYPE_DX) "⇄ STD" else "⇄ DX", onSwitchCounterpart, accent = MaiColors.Purple, fontSize = 13)
        }
    }
}

// ==========================================================================================
// Import dialog (SAF): .zip packages, maidata.txt + optional audio/bg/pv, or pasted simai
// ==========================================================================================

@Composable
private fun ImportDialog(viewModel: MainViewModel, onDismiss: () -> Unit) {
    var rawText by remember { mutableStateOf("") }
    var rawName by remember { mutableStateOf<String?>(null) }
    var audioUri by remember { mutableStateOf<android.net.Uri?>(null) }
    var bgUri by remember { mutableStateOf<android.net.Uri?>(null) }
    var videoUri by remember { mutableStateOf<android.net.Uri?>(null) }
    var audioName by remember { mutableStateOf<String?>(null) }
    var bgName by remember { mutableStateOf<String?>(null) }
    var videoName by remember { mutableStateOf<String?>(null) }

    val zipLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            viewModel.importZip(uri)
            onDismiss()
        }
    }
    val maidataLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            viewModel.readMaidataText(uri) { text ->
                rawText = text
                rawName = uri.lastPathSegment?.substringAfterLast('/') ?: "maidata.txt"
            }
        }
    }
    val audioLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            audioUri = uri
            audioName = uri.lastPathSegment?.substringAfterLast('/')
        }
    }
    val bgLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            bgUri = uri
            bgName = uri.lastPathSegment?.substringAfterLast('/')
        }
    }
    val videoLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            videoUri = uri
            videoName = uri.lastPathSegment?.substringAfterLast('/')
        }
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(modifier = Modifier.fillMaxWidth(0.94f).widthIn(max = 620.dp)) {
            GlassPanel(modifier = Modifier.fillMaxWidth(), corner = 22.dp, tint = Color(0xF2101A30), contentPadding = PaddingValues(18.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("谱面导入", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Black, modifier = Modifier.weight(1f))
                    MaiPill("关闭", onDismiss, fontSize = 12)
                }
                Spacer(Modifier.height(10.dp))
                Text("① Majdata / MaiViewer .zip 谱面包（maidata.txt + track.* + bg.* + pv.*）", color = MaiColors.TextDim, fontSize = 12.sp)
                Spacer(Modifier.height(6.dp))
                MaiPill(
                    "选择 .zip 文件",
                    { zipLauncher.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream", "*/*")) },
                    accent = MaiColors.Cyan, active = true, fontSize = 14, modifier = Modifier.fillMaxWidth(), verticalPadding = 11.dp,
                )
                Spacer(Modifier.height(10.dp))
                HorizontalDivider(color = MaiColors.Border)
                Spacer(Modifier.height(10.dp))
                Text("② 或 maidata.txt / .simai + 可选音频、背景图、PV", color = MaiColors.TextDim, fontSize = 12.sp)
                Spacer(Modifier.height(6.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    MaiPill("选择 maidata.txt", { maidataLauncher.launch(arrayOf("text/plain", "application/octet-stream", "*/*")) }, fontSize = 12)
                    MaiPill(if (audioName != null) "♪ ${audioName!!.take(14)}" else "音频 (可选)", { audioLauncher.launch(arrayOf("audio/*")) }, active = audioName != null, accent = MaiColors.Green, fontSize = 12)
                    MaiPill(if (bgName != null) "▣ ${bgName!!.take(14)}" else "背景图 (可选)", { bgLauncher.launch(arrayOf("image/*")) }, active = bgName != null, accent = MaiColors.Amber, fontSize = 12)
                    MaiPill(if (videoName != null) "▶ ${videoName!!.take(14)}" else "PV 视频 (可选)", { videoLauncher.launch(arrayOf("video/*")) }, active = videoName != null, accent = MaiColors.Purple, fontSize = 12)
                }
                if (rawName != null) {
                    Spacer(Modifier.height(4.dp))
                    Text("已读取 $rawName（${rawText.length} 字符）", color = MaiColors.Green, fontSize = 11.sp)
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = rawText,
                    onValueChange = { rawText = it },
                    modifier = Modifier.fillMaxWidth().height(120.dp),
                    placeholder = { Text("或直接粘贴 simai：&title=My Practice\n&wholebpm=140\n&inote_5=\n(140){4}1,2,3,4,1-5[4:2],,E", color = MaiColors.TextDim, fontSize = 11.sp) },
                    textStyle = androidx.compose.ui.text.TextStyle(color = MaiColors.Text, fontSize = 12.sp),
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = MaiColors.Cyan,
                        unfocusedBorderColor = MaiColors.Border,
                        cursorColor = MaiColors.Cyan,
                        focusedContainerColor = Color(0x14FFFFFF),
                        unfocusedContainerColor = Color(0x0EFFFFFF),
                    ),
                )
                Spacer(Modifier.height(10.dp))
                MaiPill(
                    "导入并加入曲库",
                    {
                        if (rawText.isNotBlank()) {
                            viewModel.updateImportedMedia(rawText, audioUri, bgUri, videoUri) { ok -> if (ok) onDismiss() }
                        }
                    },
                    accent = MaiColors.Pink, active = rawText.isNotBlank(), enabled = rawText.isNotBlank(),
                    fontSize = 14, modifier = Modifier.fillMaxWidth(), verticalPadding = 11.dp,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "提示：仅选择 maidata.txt 时，谱面会使用静默时钟；配置「远端曲库地址」后内置官方曲库的谱面/音频/BGA 会从该地址拉取。",
                    color = MaiColors.TextDim.copy(alpha = 0.8f), fontSize = 10.sp,
                )
            }
        }
    }
}
