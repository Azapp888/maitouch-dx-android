package com.maitouch.dx.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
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
 *
 * Visual structure (Impeccable pass):
 *  - left pane = "browse": brand header + search, filter chips, category segmented control,
 *    sub-folder pills, folder stats, and the dense song list (selection bar, PB badge per row);
 *  - right pane = "stage": hero card with jacket, title, meta, PB, difficulty dock and the single
 *    primary PLAY action; scrolls on short landscape screens so nothing is ever clipped;
 *  - phone layout = same ingredients in one column with the compact stage card pinned at the bottom.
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

    // ---- shared interaction lambdas (single source of truth for both layouts)
    val onPreviewToggle: () -> Unit = {
        previewEnabled = !previewEnabled
        if (!previewEnabled) viewModel.stopPreview()
    }
    val onTabSelect: (SubFolder) -> Unit = { tab ->
        viewModel.audio.playUiTick()
        subId = tab.id
        slotOverride = null
    }
    val onListSelect: (SelectableEntry) -> Unit = { e ->
        if (e.song.id == selected?.song?.id) {
            playSelected(false)
        } else {
            selectedSongId = e.song.id
            slotOverride = null
            viewModel.audio.playUiTick()
        }
    }
    val onLongPressPlay: (SelectableEntry) -> Unit = { e ->
        viewModel.audio.playUiDecide()
        onPlay(e.song, resolvedSlotOf(e, e.song), false)
    }
    val onFavoriteToggle: (String) -> Unit = { viewModel.toggleFavorite(it) }
    val onSelectSlot: (Int) -> Unit = { slot ->
        selected?.let { e ->
            slotOverride = e.song.id to slot
            viewModel.setPreferredSlot(slot)
        }
        viewModel.audio.playUiDiff(slot)
    }
    val songCard: @Composable (Modifier, Boolean) -> Unit = { cardModifier, pane ->
        SelectedSongCard(
            song = selected?.song,
            entry = selected,
            resolvedSlot = selected?.let { resolvedSlotOf(it, it.song) } ?: preferredSlot,
            personalBests = personalBests,
            favorites = favorites,
            mediaBase = mediaBase,
            twoPane = pane,
            autoPlay = settings.autoPlay,
            onPlay = { playSelected(false) },
            onAutoPlay = { playSelected(true) },
            onFavorite = { selected?.song?.let { viewModel.toggleFavorite(it.id) } },
            onSwitchCounterpart = ::switchCounterpart,
            onSelectSlot = onSelectSlot,
            modifier = cardModifier,
        )
    }

    Box(modifier = modifier.fillMaxSize().safeDrawingPadding()) {
        if (twoPane) {
            Row(
                modifier = Modifier.fillMaxSize().padding(horizontal = MaiSpace.xl, vertical = MaiSpace.md),
                horizontalArrangement = Arrangement.spacedBy(MaiSpace.lg),
            ) {
                // ------------------------------------------------------------ browse pane
                Column(modifier = Modifier.weight(1.08f).fillMaxHeight()) {
                    SongSelectHeader(query, { query = it }, onOpenImport = { showImport = true }, onOpenSettings = onOpenSettings)
                    Spacer(Modifier.height(MaiSpace.md))
                    SongSelectFilters(
                        sortMode, { showSortMenu = true }, bgaOnly, { bgaOnly = it },
                        previewEnabled, onPreviewToggle, query.isNotBlank(),
                    )
                    Spacer(Modifier.height(MaiSpace.sm))
                    CategoryModeRow(mode, ::selectMode)
                    Spacer(Modifier.height(MaiSpace.sm))
                    SubFolderRow(subFolders, subId, folderCounts, onTabSelect)
                    Spacer(Modifier.height(MaiSpace.sm))
                    FolderStatsRow(stats, selectedIndex, entries.size)
                    Spacer(Modifier.height(MaiSpace.sm))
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
                        onSelect = onListSelect,
                        onFavorite = onFavoriteToggle,
                        onLongPressPlay = onLongPressPlay,
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                    )
                }
                // ------------------------------------------------------------ stage pane
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .verticalScroll(rememberScrollState()),
                ) {
                    songCard(Modifier.fillMaxWidth(), true)
                    Spacer(Modifier.height(MaiSpace.md))
                    Row(horizontalArrangement = Arrangement.spacedBy(MaiSpace.sm)) {
                        MaiButton(
                            "◀ 上一首", { moveSelection(-1) },
                            accent = MaiColors.Cyan, style = MaiButtonStyle.Outline,
                            enabled = entries.isNotEmpty(),
                            modifier = Modifier.weight(1f), height = 44.dp, fontSize = 13,
                        )
                        MaiButton(
                            "下一首 ▶", { moveSelection(1) },
                            accent = MaiColors.Cyan, style = MaiButtonStyle.Outline,
                            enabled = entries.isNotEmpty(),
                            modifier = Modifier.weight(1f), height = 44.dp, fontSize = 13,
                        )
                    }
                    Spacer(Modifier.height(MaiSpace.sm))
                    Text(
                        "点按选择 · 再次点按或长按即开始演奏 · 选中曲目自动试听副歌",
                        color = MaiColors.TextFaint,
                        fontSize = 11.sp,
                        modifier = Modifier.align(Alignment.CenterHorizontally),
                    )
                }
            }
        } else {
            // ------------------------------------------------------------ phone single column
            Column(modifier = Modifier.fillMaxSize().padding(horizontal = MaiSpace.md, vertical = MaiSpace.sm)) {
                SongSelectHeader(query, { query = it }, onOpenImport = { showImport = true }, onOpenSettings = onOpenSettings)
                Spacer(Modifier.height(MaiSpace.sm))
                SongSelectFilters(
                    sortMode, { showSortMenu = true }, bgaOnly, { bgaOnly = it },
                    previewEnabled, onPreviewToggle, query.isNotBlank(),
                )
                Spacer(Modifier.height(MaiSpace.sm))
                CategoryModeRow(mode, ::selectMode)
                Spacer(Modifier.height(MaiSpace.sm))
                SubFolderRow(subFolders, subId, folderCounts, onTabSelect)
                Spacer(Modifier.height(MaiSpace.sm))
                FolderStatsRow(stats, selectedIndex, entries.size)
                Spacer(Modifier.height(MaiSpace.sm))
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
                    onSelect = onListSelect,
                    onFavorite = onFavoriteToggle,
                    onLongPressPlay = onLongPressPlay,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                )
                Spacer(Modifier.height(MaiSpace.sm))
                songCard(Modifier.fillMaxWidth(), false)
            }
        }

        DropdownMenu(expanded = showSortMenu, onDismissRequest = { showSortMenu = false }) {
            SortMode.entries.forEach { sm ->
                DropdownMenuItem(
                    text = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                if (sm == sortMode) "✓" else " ",
                                color = MaiColors.Cyan,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Black,
                            )
                            Spacer(Modifier.width(MaiSpace.sm))
                            Text(
                                sm.label,
                                color = if (sm == sortMode) MaiColors.Cyan else MaiColors.Text,
                                fontSize = 13.sp,
                                fontWeight = if (sm == sortMode) FontWeight.Bold else FontWeight.Normal,
                            )
                        }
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

    if (showImport) {
        ImportDialog(
            viewModel = viewModel,
            onDismiss = { showImport = false },
        )
    }
}

// ==========================================================================================
// Header · filters · navigation strips
// ==========================================================================================

@Composable
private fun SongSelectHeader(
    query: String,
    onQueryChange: (String) -> Unit,
    onOpenImport: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(MaiSpace.sm)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(MaiRadius.md))
                    .background(Brush.linearGradient(MaiColors.BrandGradient))
                    .padding(horizontal = 11.dp, vertical = 6.dp),
            ) {
                Text(
                    "MaiTouch DX",
                    color = MaiColors.Ink,
                    fontWeight = FontWeight.Black,
                    fontSize = 14.sp,
                    letterSpacing = 0.1.sp,
                )
            }
            Spacer(Modifier.width(MaiSpace.md))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    "SELECT MUSIC",
                    color = MaiColors.Text,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Black,
                    letterSpacing = 2.4.sp,
                    maxLines = 1,
                )
                Text(
                    "官机曲库 · 原生 Android 版",
                    color = MaiColors.TextFaint,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            MaiPill("导入", onClick = onOpenImport, accent = MaiColors.Pink, fontSize = 12, horizontalPadding = 14.dp, verticalPadding = 7.dp)
            Spacer(Modifier.width(MaiSpace.sm))
            MaiPill("设置", onClick = onOpenSettings, fontSize = 12, horizontalPadding = 14.dp, verticalPadding = 7.dp)
        }
        MaiTextField(
            value = query,
            onValueChange = onQueryChange,
            modifier = Modifier.fillMaxWidth(),
            placeholder = "搜索曲名 / 假名 / 曲师 / 谱师…",
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            trailing = if (query.isNotEmpty()) {
                {
                    Text(
                        "清除",
                        color = MaiColors.Cyan,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onQueryChange("") }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
            } else {
                null
            },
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
    onPreviewToggle: () -> Unit,
    hasQuery: Boolean,
) {
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        MaiPill(
            "${sortMode.label} ▾", onOpenSort,
            fontSize = 12, horizontalPadding = 12.dp, verticalPadding = 7.dp,
        )
        MaiPill(
            "仅 BGA", { onBgaOnly(!bgaOnly) },
            active = bgaOnly, accent = MaiColors.Pink,
            fontSize = 12, horizontalPadding = 12.dp, verticalPadding = 7.dp,
        )
        MaiPill(
            if (previewEnabled) "♪ 试听" else "♪ 静音", onPreviewToggle,
            active = previewEnabled, accent = MaiColors.Green,
            fontSize = 12, horizontalPadding = 12.dp, verticalPadding = 7.dp,
        )
        if (hasQuery) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                modifier = Modifier.padding(start = 2.dp),
            ) {
                MaiDot(MaiColors.Amber)
                Text("搜索范围为全部曲目", color = MaiColors.Amber, fontSize = 11.sp, fontWeight = FontWeight.Medium, maxLines = 1)
            }
        }
    }
}

@Composable
private fun CategoryModeRow(mode: CategoryMode, onSelect: (CategoryMode) -> Unit) {
    MaiSegmentedRow(
        items = CategoryMode.entries,
        selected = mode,
        label = { it.label },
        onSelect = onSelect,
        accent = MaiColors.Cyan,
        scrollable = true,
    )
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
            val bg by animateColorAsState(
                targetValue = if (active) color.copy(alpha = 0.22f) else MaiColors.Panel.copy(alpha = 0.55f),
                animationSpec = tween(MaiMotion.Quick),
                label = "subBg",
            )
            val bd by animateColorAsState(
                targetValue = if (active) color.copy(alpha = 0.9f) else MaiColors.Border,
                animationSpec = tween(MaiMotion.Quick),
                label = "subBorder",
            )
            val fg by animateColorAsState(
                targetValue = if (active) MaiColors.Text else MaiColors.TextDim,
                animationSpec = tween(MaiMotion.Quick),
                label = "subFg",
            )
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(bg)
                    .border(1.dp, bd, RoundedCornerShape(50))
                    .clickable { onSelect(tab) }
                    .padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    tab.label,
                    color = fg,
                    fontSize = 12.sp,
                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                    maxLines = 1,
                )
                Spacer(Modifier.width(6.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(color.copy(alpha = if (active) 0.34f else 0.14f))
                        .padding(horizontal = 6.dp, vertical = 1.dp),
                ) {
                    Text(
                        "${counts[tab.id] ?: 0}",
                        color = if (active) MaiColors.Text else color.copy(alpha = 0.92f),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        style = MaiType.Numeric,
                    )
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
        Text(
            "${if (total == 0) 0 else selectedIndex + 1} / $total",
            color = MaiColors.TextDim,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            style = MaiType.Numeric,
        )
    }
}

@Composable
private fun StatPill(text: String, color: Color) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(color.copy(alpha = 0.10f))
            .border(1.dp, color.copy(alpha = 0.18f), RoundedCornerShape(50))
            .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        MaiDot(color, size = 5.dp)
        Text(text, color = color, fontSize = 10.sp, fontWeight = FontWeight.Bold, style = MaiType.Numeric, maxLines = 1)
    }
}

// ==========================================================================================
// Song list
// ==========================================================================================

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
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(MaiSpace.sm),
                modifier = Modifier.padding(horizontal = MaiSpace.xxl),
            ) {
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .clip(RoundedCornerShape(50))
                        .background(MaiColors.PanelHi.copy(alpha = 0.78f))
                        .border(1.dp, MaiColors.Border, RoundedCornerShape(50)),
                    contentAlignment = Alignment.Center,
                ) {
                    if (!libraryReady) {
                        CircularProgressIndicator(
                            color = MaiColors.Cyan,
                            strokeWidth = 2.5.dp,
                            modifier = Modifier.size(22.dp),
                        )
                    } else {
                        Text("♪", color = MaiColors.TextDim, fontSize = 22.sp)
                    }
                }
                Text(
                    if (!libraryReady) "正在载入曲库…" else "此文件夹暂无曲目",
                    color = MaiColors.Text,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                if (libraryReady && query.isBlank()) {
                    Text(
                        "可切换分类、在设置里配置远端曲库地址，或导入本地 zip / maidata.txt",
                        color = MaiColors.TextDim,
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        textAlign = TextAlign.Center,
                    )
                }
                if (libraryReady && query.isNotBlank()) {
                    Text(
                        "没有匹配「$query」的曲目，换个关键词试试",
                        color = MaiColors.TextDim,
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        textAlign = TextAlign.Center,
                    )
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
        contentPadding = PaddingValues(top = 2.dp, bottom = 8.dp),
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

@OptIn(ExperimentalFoundationApi::class)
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
    val shape = RoundedCornerShape(MaiRadius.md)
    val bg by animateColorAsState(
        targetValue = if (selected) accent.copy(alpha = 0.14f) else MaiColors.Panel.copy(alpha = 0.58f),
        animationSpec = tween(MaiMotion.Quick),
        label = "rowBg",
    )
    val bd by animateColorAsState(
        targetValue = if (selected) accent.copy(alpha = 0.72f) else MaiColors.Border,
        animationSpec = tween(MaiMotion.Quick),
        label = "rowBorder",
    )
    val bar by animateColorAsState(
        targetValue = if (selected) accent else Color.Transparent,
        animationSpec = tween(MaiMotion.Quick),
        label = "rowBar",
    )
    val favScale by animateFloatAsState(
        targetValue = if (favorite) 1.1f else 1f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
        label = "favScale",
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(bg)
            .border(if (selected) 1.5.dp else 1.dp, bd, shape)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(start = 8.dp, end = 4.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .width(3.dp)
                .height(30.dp)
                .clip(RoundedCornerShape(50))
                .background(bar),
        )
        Spacer(Modifier.width(7.dp))
        Box {
            JacketImage(spec = song.bgPath ?: song.remoteBgUrl, mediaBase = mediaBase, modifier = Modifier.size(48.dp), corner = 10)
            if (song.chartType == LibrarySong.TYPE_UTAGE && !song.utageKanji.isNullOrBlank()) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(2.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(Color(0xE6EC4899))
                        .padding(horizontal = 3.dp, vertical = 1.dp),
                ) {
                    Text(song.utageKanji ?: "宴", color = Color.White, fontSize = 9.sp, fontWeight = FontWeight.Black)
                }
            }
        }
        Spacer(Modifier.width(MaiSpace.sm))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    song.title,
                    color = if (selected) MaiColors.Text else MaiColors.Text.copy(alpha = 0.94f),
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
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(3.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                val meta = SongSelectCatalog.diffMeta(song, slot, level)
                Text(meta.short, color = Color(meta.color), fontSize = 10.sp, fontWeight = FontWeight.Black)
                Text(level.displayLevel(song.chartType), color = Color(meta.color), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                if (level.constant != null) {
                    Text(fmtFixed(level.constant, 1), color = MaiColors.TextFaint, fontSize = 11.sp, style = MaiType.Numeric)
                }
                if (pb != null) {
                    Text(pb.rank, color = rankAccent(pb.rank), fontSize = 11.sp, fontWeight = FontWeight.Black)
                    Text(fmtAch1(pb.achievement), color = MaiColors.Amber, fontSize = 11.sp, fontWeight = FontWeight.Bold, style = MaiType.Numeric)
                }
                if (pb?.clearLamp?.isNotBlank() == true && pb.clearLamp != "NONE") {
                    Text(pb.clearLamp, color = MaiColors.Green, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        Spacer(Modifier.width(MaiSpace.xs))
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(50))
                .clickable(onClick = onFavorite),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                if (favorite) "♥" else "♡",
                color = if (favorite) MaiColors.Pink else MaiColors.TextFaint,
                fontSize = 19.sp,
                modifier = Modifier.graphicsLayer {
                    scaleX = favScale
                    scaleY = favScale
                },
            )
        }
    }
}

// ==========================================================================================
// Hero stage card: jacket + metadata + PB + difficulty dock + PLAY
// ==========================================================================================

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
    Crossfade(targetState = song, modifier = modifier, animationSpec = tween(200), label = "selectedSong") { current ->
        if (current == null) {
            GlassPanel(
                modifier = Modifier.fillMaxWidth(),
                corner = MaiRadius.xl,
                tint = MaiColors.Panel.copy(alpha = 0.88f),
                contentPadding = PaddingValues(MaiSpace.xl),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MaiSpace.md)) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(RoundedCornerShape(MaiRadius.md))
                            .background(MaiColors.PanelHi),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("♪", color = MaiColors.TextFaint, fontSize = 20.sp)
                    }
                    Text("未选择曲目", color = MaiColors.TextDim, fontSize = 14.sp)
                }
            }
        } else {
            val lv = current.resolvedLevel(resolvedSlot)
            val slot = lv.slot
            val pb = personalBests[pbKey(current.id, slot)]
            val accent = Color(SongSelectCatalog.accentColor(current, slot))
            val isFav = favorites.contains(current.id)
            GlassPanel(
                modifier = Modifier.fillMaxWidth(),
                corner = MaiRadius.xl,
                tint = MaiColors.Panel.copy(alpha = 0.92f),
                contentPadding = PaddingValues(MaiSpace.lg),
                borderColor = accent.copy(alpha = 0.24f),
                elevation = 18.dp,
            ) {
                if (twoPane) {
                    Row(verticalAlignment = Alignment.Top) {
                        SongHeroJacket(current, mediaBase, accent, 188.dp)
                        Spacer(Modifier.width(MaiSpace.lg))
                        Column(modifier = Modifier.weight(1f)) {
                            SongDetailInfo(current, lv, accent, pb, mediaBase, compact = false)
                        }
                    }
                } else {
                    Row(verticalAlignment = Alignment.Top) {
                        SongHeroJacket(current, mediaBase, accent, 80.dp)
                        Spacer(Modifier.width(MaiSpace.md))
                        Column(modifier = Modifier.weight(1f)) {
                            SongDetailInfo(current, lv, accent, pb, mediaBase, compact = true)
                        }
                    }
                }
                Spacer(Modifier.height(MaiSpace.md))
                DifficultyDock(current, slot, personalBests, onSelectSlot)
                Spacer(Modifier.height(MaiSpace.md))
                SongActionRow(current, isFav, autoPlay, onPlay, onAutoPlay, onFavorite, onSwitchCounterpart, twoPane)
            }
        }
    }
}

@Composable
private fun SongHeroJacket(song: LibrarySong, mediaBase: String, accent: Color, size: Dp) {
    val outer = RoundedCornerShape(MaiRadius.lg)
    val inner = (MaiRadius.lg - 3.dp)
    Box(
        modifier = Modifier
            .size(size)
            .clip(outer)
            .background(Brush.linearGradient(listOf(accent.copy(alpha = 0.55f), MaiColors.PanelHi)))
            .padding(3.dp),
    ) {
        JacketImage(
            spec = song.bgPath ?: song.remoteBgUrl,
            mediaBase = mediaBase,
            modifier = Modifier.fillMaxSize(),
            corner = inner.value.toInt(),
            contentScale = ContentScale.Crop,
        )
    }
}

@Composable
private fun DifficultyDock(
    song: LibrarySong,
    slot: Int,
    personalBests: Map<String, PersonalBest>,
    onSelectSlot: (Int) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(MaiSpace.xs)) {
        Text("难度", color = MaiColors.TextFaint, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.4.sp)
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
                val bg by animateColorAsState(
                    targetValue = if (active) c.copy(alpha = 0.26f) else c.copy(alpha = 0.07f),
                    animationSpec = tween(MaiMotion.Quick),
                    label = "dockBg",
                )
                val bd by animateColorAsState(
                    targetValue = if (active) c.copy(alpha = 0.95f) else c.copy(alpha = 0.30f),
                    animationSpec = tween(MaiMotion.Quick),
                    label = "dockBorder",
                )
                Column(
                    modifier = Modifier
                        .defaultMinSize(minWidth = 58.dp)
                        .clip(RoundedCornerShape(MaiRadius.sm))
                        .background(bg)
                        .border(if (active) 1.5.dp else 1.dp, bd, RoundedCornerShape(MaiRadius.sm))
                        .clickable { onSelectSlot(l.slot) }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(meta.short, color = c, fontSize = 10.sp, fontWeight = FontWeight.Black, letterSpacing = 0.3.sp, maxLines = 1)
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(l.displayLevel(song.chartType), color = MaiColors.Text, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                        if (l.constant != null) {
                            Spacer(Modifier.width(3.dp))
                            Text(fmtFixed(l.constant, 1), color = MaiColors.TextFaint, fontSize = 10.sp, style = MaiType.Numeric)
                        }
                    }
                    Text(
                        if (lpb != null) "${lpb.rank} ${fmtAch1(lpb.achievement)}%" else l.designer?.takeIf { it != "-" } ?: " ",
                        color = if (lpb != null) MaiColors.Amber else MaiColors.TextFaint,
                        fontSize = 10.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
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
    FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        ChartTypePill(song.chartTypeTag)
        if (!song.version.isNullOrBlank()) TagChip(song.version ?: "", MaiColors.Purple)
        if (song.hasBga) TagChip("BGA", MaiColors.Cyan)
        if (song.source == SongSource.LOCAL) TagChip("本地", MaiColors.Amber)
        if (song.source == SongSource.REMOTE && mediaBase.isBlank()) TagChip("未配置媒体源", MaiColors.Amber)
    }
    Spacer(Modifier.height(6.dp))
    Text(
        song.title,
        color = MaiColors.Text,
        fontSize = if (compact) 17.sp else 24.sp,
        lineHeight = if (compact) 22.sp else 30.sp,
        fontWeight = FontWeight.Black,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
    Spacer(Modifier.height(2.dp))
    Text(
        song.artist,
        color = MaiColors.TextDim,
        fontSize = if (compact) 12.sp else 13.sp,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
    if (!song.utageComment.isNullOrBlank() && !compact) {
        Spacer(Modifier.height(2.dp))
        Text("「${song.utageComment}」", color = MaiColors.Pink, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
    Spacer(Modifier.height(if (compact) 6.dp else 8.dp))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        MetaText("BPM ${song.bpm.toInt()}", MaiColors.Text, strong = true)
        MetaText("定数 ${lv.constant?.let { fmtFixed(it, 1) } ?: lv.level}", MaiColors.Text, strong = true)
        if (lv.maxNotes != null) MetaText("NOTES ${lv.maxNotes}")
        if (!lv.designer.isNullOrBlank() && lv.designer != "-") MetaText("譜面: ${lv.designer}")
        if (!song.sortName.isNullOrBlank() && !compact) MetaText(song.sortName ?: "")
    }
    Spacer(Modifier.height(MaiSpace.sm))
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (pb != null) {
            Text(
                fmtAch(pb.achievement),
                color = accent,
                fontSize = if (compact) 18.sp else 22.sp,
                fontWeight = FontWeight.Black,
                style = MaiType.Numeric,
                maxLines = 1,
            )
            if (pb.clearLamp.isNotBlank() && pb.clearLamp != "NONE") {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(MaiColors.Pink.copy(alpha = 0.14f))
                        .border(1.dp, MaiColors.Pink.copy(alpha = 0.4f), RoundedCornerShape(50))
                        .padding(horizontal = 7.dp, vertical = 2.dp),
                ) {
                    Text(pb.clearLamp, color = MaiColors.Pink, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
            if (pb.dxStars > 0) Text(stars(pb.dxStars), color = MaiColors.Gold, fontSize = 12.sp)
            if (!compact) Text("PB ${pb.dxScore}/${pb.maxDxScore}", color = MaiColors.TextFaint, fontSize = 11.sp, style = MaiType.Numeric)
        } else {
            MaiDot(MaiColors.Amber)
            Text("NEW · 点击 PLAY 开始演奏", color = MaiColors.TextDim, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        }
    }
    if (pb != null && compact) {
        Spacer(Modifier.height(2.dp))
        Text("PB ${pb.dxScore}/${pb.maxDxScore}", color = MaiColors.TextFaint, fontSize = 11.sp, style = MaiType.Numeric, maxLines = 1)
    }
}

@Composable
private fun MetaText(text: String, color: Color = MaiColors.TextDim, strong: Boolean = false) {
    Text(
        text,
        color = color,
        fontSize = 12.sp,
        fontWeight = if (strong) FontWeight.SemiBold else FontWeight.Normal,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun ChartTypePill(tag: String) {
    val (label, color) = when (tag) {
        "STD" -> "スタンダード" to Color(0xFF3B82F6)
        "UTAGE" -> "宴" to Color(0xFFEC4899)
        "LAB" -> "LAB" to Color(0xFF22C55E)
        else -> tag to MaiColors.Pink
    }
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(5.dp))
            .background(color.copy(alpha = 0.20f))
            .border(1.dp, color.copy(alpha = 0.55f), RoundedCornerShape(5.dp))
            .padding(horizontal = 6.dp, vertical = 1.dp),
    ) {
        Text(label, color = color, fontSize = 10.sp, fontWeight = FontWeight.Black, maxLines = 1)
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
    twoPane: Boolean,
) {
    val autoLabel = if (autoPlay) "AUTO ✓" else "AUTO 看谱"
    val favLabel = if (favorite) "♥ 已收藏" else "♡ 收藏"
    val switchLabel = if (song.chartType == LibrarySong.TYPE_DX) "⇄ STD" else "⇄ DX"
    if (twoPane) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MaiSpace.sm),
        ) {
            MaiButton(
                "▶ PLAY", onPlay,
                accent = MaiColors.Cyan, style = MaiButtonStyle.Primary,
                modifier = Modifier.weight(1f), height = 46.dp, fontSize = 15,
            )
            MaiButton(autoLabel, onAutoPlay, accent = MaiColors.Amber, style = MaiButtonStyle.Tonal, height = 46.dp, fontSize = 13)
            MaiButton(favLabel, onFavorite, accent = MaiColors.Pink, style = MaiButtonStyle.Tonal, height = 46.dp, fontSize = 13)
            if (song.counterpartId != null) {
                MaiButton(switchLabel, onSwitchCounterpart, accent = MaiColors.Purple, style = MaiButtonStyle.Tonal, height = 46.dp, fontSize = 13)
            }
        }
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(MaiSpace.sm)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MaiSpace.sm),
            ) {
                MaiButton(
                    "▶ PLAY", onPlay,
                    accent = MaiColors.Cyan, style = MaiButtonStyle.Primary,
                    modifier = Modifier.weight(1.3f), height = 44.dp, fontSize = 14,
                )
                MaiButton(autoLabel, onAutoPlay, accent = MaiColors.Amber, style = MaiButtonStyle.Tonal, modifier = Modifier.weight(1f), height = 44.dp, fontSize = 13)
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MaiSpace.sm),
            ) {
                MaiButton(favLabel, onFavorite, accent = MaiColors.Pink, style = MaiButtonStyle.Tonal, modifier = Modifier.weight(1f), height = 40.dp, fontSize = 13)
                if (song.counterpartId != null) {
                    MaiButton(switchLabel, onSwitchCounterpart, accent = MaiColors.Purple, style = MaiButtonStyle.Tonal, modifier = Modifier.weight(1f), height = 40.dp, fontSize = 13)
                } else {
                    Spacer(Modifier.weight(1f))
                }
            }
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
        Box(modifier = Modifier.fillMaxWidth(0.94f).widthIn(max = 640.dp), contentAlignment = Alignment.Center) {
            GlassPanel(
                modifier = Modifier.fillMaxWidth(),
                corner = MaiRadius.xl,
                tint = Color(0xFF0F192D),
                contentPadding = PaddingValues(horizontal = MaiSpace.xl, vertical = MaiSpace.lg),
                borderColor = MaiColors.Cyan.copy(alpha = 0.22f),
                elevation = 26.dp,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("谱面导入", color = MaiColors.Text, fontSize = 20.sp, fontWeight = FontWeight.Black)
                        Spacer(Modifier.height(2.dp))
                        Text("zip 谱面包 · maidata.txt · 直接粘贴 simai", color = MaiColors.TextFaint, fontSize = 12.sp)
                    }
                    MaiPill("关闭", onDismiss, fontSize = 12, horizontalPadding = 14.dp, verticalPadding = 7.dp)
                }
                Spacer(Modifier.height(MaiSpace.lg))
                Text("① Majdata / MaiViewer .zip 谱面包（maidata.txt + track.* + bg.* + pv.*）", color = MaiColors.TextDim, fontSize = 12.sp, lineHeight = 18.sp)
                Spacer(Modifier.height(MaiSpace.sm))
                MaiButton(
                    "选择 .zip 文件",
                    { zipLauncher.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream", "*/*")) },
                    accent = MaiColors.Cyan, style = MaiButtonStyle.Primary,
                    modifier = Modifier.fillMaxWidth(), height = 44.dp, fontSize = 14,
                )
                Spacer(Modifier.height(MaiSpace.lg))
                MaiDivider()
                Spacer(Modifier.height(MaiSpace.lg))
                Text("② 或 maidata.txt / .simai + 可选音频、背景图、PV", color = MaiColors.TextDim, fontSize = 12.sp, lineHeight = 18.sp)
                Spacer(Modifier.height(MaiSpace.sm))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    MaiPill("选择 maidata.txt", { maidataLauncher.launch(arrayOf("text/plain", "application/octet-stream", "*/*")) }, fontSize = 12, verticalPadding = 8.dp)
                    MaiPill(if (audioName != null) "♪ ${audioName!!.take(14)}" else "音频 (可选)", { audioLauncher.launch(arrayOf("audio/*")) }, active = audioName != null, accent = MaiColors.Green, fontSize = 12, verticalPadding = 8.dp)
                    MaiPill(if (bgName != null) "▣ ${bgName!!.take(14)}" else "背景图 (可选)", { bgLauncher.launch(arrayOf("image/*")) }, active = bgName != null, accent = MaiColors.Amber, fontSize = 12, verticalPadding = 8.dp)
                    MaiPill(if (videoName != null) "▶ ${videoName!!.take(14)}" else "PV 视频 (可选)", { videoLauncher.launch(arrayOf("video/*")) }, active = videoName != null, accent = MaiColors.Purple, fontSize = 12, verticalPadding = 8.dp)
                }
                if (rawName != null) {
                    Spacer(Modifier.height(MaiSpace.sm))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        MaiDot(MaiColors.Green)
                        Text("已读取 $rawName（${rawText.length} 字符）", color = MaiColors.Green, fontSize = 12.sp)
                    }
                }
                Spacer(Modifier.height(MaiSpace.sm))
                MaiTextField(
                    value = rawText,
                    onValueChange = { rawText = it },
                    modifier = Modifier.fillMaxWidth().height(120.dp),
                    placeholder = "或直接粘贴 simai：&title=My Practice\n&wholebpm=140\n&inote_5=\n(140){4}1,2,3,4,1-5[4:2],,E",
                    singleLine = false,
                    shape = RoundedCornerShape(MaiRadius.md),
                )
                Spacer(Modifier.height(MaiSpace.md))
                MaiButton(
                    "导入并加入曲库",
                    {
                        if (rawText.isNotBlank()) {
                            viewModel.updateImportedMedia(rawText, audioUri, bgUri, videoUri) { ok -> if (ok) onDismiss() }
                        }
                    },
                    accent = MaiColors.Pink,
                    style = if (rawText.isNotBlank()) MaiButtonStyle.Primary else MaiButtonStyle.Outline,
                    enabled = rawText.isNotBlank(),
                    modifier = Modifier.fillMaxWidth(), height = 46.dp, fontSize = 14,
                )
                Spacer(Modifier.height(MaiSpace.sm))
                Text(
                    "提示：仅选择 maidata.txt 时，谱面会使用静默时钟；配置「远端曲库地址」后内置官方曲库的谱面/音频/BGA 会从该地址拉取。",
                    color = MaiColors.TextFaint,
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                )
            }
        }
    }
}
