package com.maitouch.dx.ui

import com.maitouch.dx.data.LibrarySong
import com.maitouch.dx.data.PersonalBest
import com.maitouch.dx.data.SongLevelEntry
import com.maitouch.dx.data.pbKey
import java.text.Collator
import java.util.Locale

/**
 * Pure (Android-free) port of the official maimai DX song-select organisation in
 * src/songSelect.ts: 6 category modes, official sub-folders, folder membership rules and the
 * 11 official sort orders. Kept free of Compose/Android types so it is unit-testable on the JVM.
 */
enum class CategoryMode(val id: String, val label: String) {
    GENRE("genre", "ジャンル 曲风"),
    LEVEL("level", "レベル 等级"),
    VERSION("version", "バージョン 版本"),
    RANK("rank", "ランク 评级"),
    FAVORITE("favorite", "♥ 收藏"),
    ALL("all", "ALL 全曲/导入"),
}

enum class SortMode(val id: String, val label: String) {
    DEFAULT("default", "排序: 官机默认"),
    TITLE_ASC("title_asc", "排序: 曲名 (50音/A-Z)"),
    LEVEL_ASC("level_asc", "排序: 等级 低→高"),
    LEVEL_DESC("level_desc", "排序: 等级 高→低"),
    ACH_DESC("ach_desc", "排序: 达成率 高→低"),
    ACH_ASC("ach_asc", "排序: 达成率 低→高"),
    DX_DESC("dx_desc", "排序: DX Score 高→低"),
    BPM_DESC("bpm_desc", "排序: BPM 高→低"),
    BPM_ASC("bpm_asc", "排序: BPM 低→高"),
    VER_DESC("ver_desc", "排序: 收录版本 新→旧"),
    VER_ASC("ver_asc", "排序: 收录版本 旧→新"),
}

/** One folder tab in the sub-folder strip (`SubFolder` in src/songSelect.ts). */
data class SubFolder(val id: String, val label: String, val color: Long)

data class DifficultyMeta(val short: String, val name: String, val color: Long)

/** One selectable row: a song, optionally locked to a difficulty slot (Level folders). */
data class SelectableEntry(val song: LibrarySong, val lockedSlot: Int? = null)

data class FolderStats(val total: Int, val cleared: Int, val sss: Int, val fc: Int, val ap: Int)

fun hexColor(hex: String): Long = 0xFF000000L or hex.removePrefix("#").toLong(16)

object SongSelectCatalog {
    /** Official maimai DX genre order & colors (genreId 101..107). */
    val OFFICIAL_GENRES: List<SubFolder> = listOf(
        SubFolder("POPSアニメ", "POPS & アニメ", hexColor("#ff9500")),
        SubFolder("niconicoボーカロイド", "niconico & ボカロ", hexColor("#00b4d8")),
        SubFolder("東方Project", "東方Project", hexColor("#9333ea")),
        SubFolder("ゲームバラエティ", "ゲーム & バラエティ", hexColor("#22c55e")),
        SubFolder("maimai", "maimai", hexColor("#f43f5e")),
        SubFolder("オンゲキCHUNITHM", "オンゲキ & CHUNITHM", hexColor("#2563eb")),
        SubFolder("宴会場", "宴会場", hexColor("#ec4899")),
    )

    /** Official SEGA 23 musicLevelID folders (1..6, 7/7+..14/14+, 15). */
    val OFFICIAL_LEVELS: List<SubFolder> = listOf(
        "1", "2", "3", "4", "5", "6",
        "7", "7+", "8", "8+", "9", "9+",
        "10", "10+", "11", "11+", "12", "12+",
        "13", "13+", "14", "14+", "15",
    ).map { lv ->
        val num = lv.takeWhile { it.isDigit() }.toIntOrNull() ?: 0
        val color = when {
            num <= 5 -> hexColor("#22c55e")
            num <= 8 -> hexColor("#f59e0b")
            num <= 11 -> hexColor("#f43f5e")
            num <= 13 -> hexColor("#a855f7")
            else -> hexColor("#ec4899")
        }
        SubFolder(lv, "Lv $lv", color)
    }

    /** Official chronological maimai versions (versionId 0..25) with signature theme colors. */
    private val VERSION_TABLE: List<Triple<Int, String, String>> = listOf(
        Triple(25, "CiRCLE", "#38bdf8"),
        Triple(24, "PRiSM PLUS", "#c084fc"),
        Triple(23, "PRiSM", "#818cf8"),
        Triple(21, "BUDDiES", "#fbbf24"),
        Triple(19, "FESTiVAL", "#a855f7"),
        Triple(17, "UNiVERSE", "#2563eb"),
        Triple(15, "Splash", "#06b6d4"),
        Triple(13, "maimai でらっくす", "#3b82f6"),
        Triple(12, "FiNALE", "#f59e0b"),
        Triple(11, "MiLK PLUS", "#f9a8d4"),
        Triple(10, "MiLK", "#fbcfe8"),
        Triple(9, "MURASAKi PLUS", "#9333ea"),
        Triple(8, "MURASAKi", "#7e22ce"),
        Triple(7, "PiNK PLUS", "#ec4899"),
        Triple(6, "PiNK", "#f472b6"),
        Triple(5, "ORANGE PLUS", "#ea580c"),
        Triple(4, "ORANGE", "#fb923c"),
        Triple(3, "GreeN PLUS", "#16a34a"),
        Triple(2, "GreeN", "#4ade80"),
        Triple(1, "maimai PLUS", "#0284c7"),
        Triple(0, "maimai", "#38bdf8"),
    )

    val OFFICIAL_VERSIONS: List<SubFolder> = VERSION_TABLE.map { (vid, label, color) ->
        SubFolder(vid.toString(), label, hexColor(color))
    }

    val RANK_FOLDERS: List<SubFolder> = listOf(
        SubFolder("UNPLAYED", "未游玩", hexColor("#64748b")),
        SubFolder("BELOW_S", "D ~ AAA", hexColor("#38bdf8")),
        SubFolder("S", "S / S+", hexColor("#f59e0b")),
        SubFolder("SS", "SS / SS+", hexColor("#fb923c")),
        SubFolder("SSS", "SSS / SSS+", hexColor("#fde047")),
        SubFolder("FC", "FC / FC+", hexColor("#4ade80")),
        SubFolder("AP", "AP / AP+", hexColor("#f472b6")),
    )

    val ALL_SUBFOLDERS: List<SubFolder> = listOf(
        SubFolder("ALL_SONGS", "全曲 ALL", hexColor("#38bdf8")),
        SubFolder("DX_ONLY", "DX 谱面", hexColor("#f472b6")),
        SubFolder("STD_ONLY", "スタンダード STD", hexColor("#3b82f6")),
        SubFolder("LOCAL_ONLY", "内置 / 本地导入", hexColor("#eab308")),
    )

    val FAVORITE_FOLDER: List<SubFolder> = listOf(SubFolder("FAV_ALL", "♥ 我的收藏夹", hexColor("#f43f5e")))

    val DIFF_META: Map<Int, DifficultyMeta> = mapOf(
        2 to DifficultyMeta("BAS", "BASIC", hexColor("#3bb36b")),
        3 to DifficultyMeta("ADV", "ADVANCED", hexColor("#f0a020")),
        4 to DifficultyMeta("EXP", "EXPERT", hexColor("#e2455a")),
        5 to DifficultyMeta("MAS", "MASTER", hexColor("#9b51e0")),
        6 to DifficultyMeta("Re:M", "Re:MASTER", hexColor("#d8b4fe")),
    )

    val UTAGE_COLOR: Long = hexColor("#ec4899")
    val UNKNOWN_DIFF_COLOR: Long = hexColor("#64748b")

    fun subFolders(mode: CategoryMode): List<SubFolder> = when (mode) {
        CategoryMode.GENRE -> OFFICIAL_GENRES
        CategoryMode.LEVEL -> OFFICIAL_LEVELS
        CategoryMode.VERSION -> OFFICIAL_VERSIONS
        CategoryMode.RANK -> RANK_FOLDERS
        CategoryMode.FAVORITE -> FAVORITE_FOLDER
        CategoryMode.ALL -> ALL_SUBFOLDERS
    }

    /** Same smart defaults as the web: Lv 13 in Level mode, CiRCLE in Version mode, else first tab. */
    fun defaultSubFolder(mode: CategoryMode): String = when (mode) {
        CategoryMode.LEVEL -> "13"
        CategoryMode.VERSION -> "25"
        else -> subFolders(mode).first().id
    }

    /** Difficulty pill metadata; Utage charts show the 宴 stamp style from the web dock. */
    fun diffMeta(song: LibrarySong, slot: Int, entry: SongLevelEntry? = null): DifficultyMeta {
        if (song.chartType == LibrarySong.TYPE_UTAGE) {
            val kanji = song.utageKanji ?: "宴"
            return DifficultyMeta("宴", "宴 [$kanji]", UTAGE_COLOR)
        }
        return DIFF_META[slot]
            ?: DifficultyMeta((entry?.name ?: "???").take(3), entry?.name ?: "UNKNOWN", UNKNOWN_DIFF_COLOR)
    }

    /** Accent color for the current chart card (`--diff-accent` in the web view). */
    fun accentColor(song: LibrarySong, slot: Int): Long =
        if (song.chartType == LibrarySong.TYPE_UTAGE) UTAGE_COLOR else DIFF_META[slot]?.color ?: hexColor("#a855f7")

    val SOURCE_LABELS: Map<String, String> = mapOf(
        "builtin" to "内置", "local" to "本地", "remote" to "官谱",
    )
}

object SongSelectQuery {

    /** `getResolvedLevel(entry)` → slot picked for the entry (locked slot wins over preferred). */
    fun resolvedSlot(entry: SelectableEntry, preferredSlot: Int): Int =
        entry.song.resolvedLevel(entry.lockedSlot ?: preferredSlot).slot

    /** `buildEntriesForFolder`: folder membership rules of the web view. */
    fun buildEntriesForFolder(
        songs: List<LibrarySong>,
        mode: CategoryMode,
        subId: String,
        preferredSlot: Int,
        favorites: Set<String>,
        personalBests: Map<String, PersonalBest>,
    ): List<SelectableEntry> {
        val res = ArrayList<SelectableEntry>()
        if (mode == CategoryMode.LEVEL) {
            // Level folders list every chart whose exact level equals the folder id and lock the
            // matching difficulty slot. Utage charts live in 宴会場, matching the official cabinet.
            for (s in songs) {
                if (s.chartType == LibrarySong.TYPE_UTAGE) continue
                for (lv in s.levels) {
                    if (lv.level == subId) res.add(SelectableEntry(s, lv.slot))
                }
            }
            return res
        }
        for (s in songs) {
            val ok = when (mode) {
                CategoryMode.GENRE -> (s.genre ?: "") == subId
                CategoryMode.VERSION -> s.source.wire == "remote" && (s.versionId ?: -1).toString() == subId
                CategoryMode.FAVORITE -> favorites.contains(s.id)
                CategoryMode.ALL -> when (subId) {
                    "ALL_SONGS" -> true
                    "DX_ONLY" -> s.chartType == LibrarySong.TYPE_DX
                    "STD_ONLY" -> s.chartType == LibrarySong.TYPE_STD
                    "LOCAL_ONLY" -> s.source.wire == "builtin" || s.source.wire == "local"
                    else -> false
                }

                CategoryMode.RANK -> {
                    val slot = s.resolvedLevel(preferredSlot).slot
                    val pb = personalBests[pbKey(s.id, slot)]
                    if (subId == "UNPLAYED") {
                        pb == null
                    } else if (pb != null) {
                        when (subId) {
                            "BELOW_S" -> pb.achievement < 97.0
                            "S" -> pb.achievement >= 97.0 && pb.achievement < 99.0
                            "SS" -> pb.achievement >= 99.0 && pb.achievement < 100.0
                            "SSS" -> pb.achievement >= 100.0
                            "FC" -> pb.clearLamp in FC_LAMPS
                            "AP" -> pb.clearLamp == "AP" || pb.clearLamp == "AP+"
                            else -> false
                        }
                    } else {
                        false
                    }
                }

                else -> false
            }
            if (ok) res.add(SelectableEntry(s))
        }
        return res
    }

    /**
     * `applyFilter` — search over ALL songs when a query is present (designer names included),
     * then apply the official sort. Level folders default to ascending constant order.
     */
    fun applyFilter(
        allSongs: List<LibrarySong>,
        mode: CategoryMode,
        subId: String,
        preferredSlot: Int,
        favorites: Set<String>,
        personalBests: Map<String, PersonalBest>,
        searchQuery: String,
        bgaOnly: Boolean,
        sortMode: SortMode,
    ): List<SelectableEntry> {
        val q = searchQuery.trim().lowercase(Locale.ROOT)
        var list: List<SelectableEntry> = if (q.isNotEmpty()) {
            allSongs.map { SelectableEntry(it) }
        } else {
            buildEntriesForFolder(allSongs, mode, subId, preferredSlot, favorites, personalBests)
        }
        if (bgaOnly) list = list.filter { it.song.hasBga }
        if (q.isNotEmpty()) {
            list = list.filter { e ->
                val s = e.song
                s.title.lowercase(Locale.ROOT).contains(q) ||
                    (s.sortName ?: "").lowercase(Locale.ROOT).contains(q) ||
                    s.artist.lowercase(Locale.ROOT).contains(q) ||
                    s.id.lowercase(Locale.ROOT).contains(q) ||
                    s.levels.any { (it.designer ?: "").lowercase(Locale.ROOT).contains(q) }
            }
        }

        fun lvValue(e: SelectableEntry): Double =
            e.song.resolvedLevel(e.lockedSlot ?: preferredSlot).numericValue

        fun pbOf(e: SelectableEntry): PersonalBest? =
            personalBests[pbKey(e.song.id, resolvedSlot(e, preferredSlot))]

        return when (sortMode) {
            SortMode.TITLE_ASC -> list.sortedWith { a, b ->
                compareJapanese(a.song.sortName ?: a.song.title, b.song.sortName ?: b.song.title)
            }

            SortMode.LEVEL_ASC -> list.sortedWith(
                compareBy<SelectableEntry> { lvValue(it) }.thenBy { it.song.musicId ?: 0 },
            )

            SortMode.LEVEL_DESC -> list.sortedWith(
                compareByDescending<SelectableEntry> { lvValue(it) }.thenBy { it.song.musicId ?: 0 },
            )

            SortMode.ACH_DESC -> list.sortedByDescending { pbOf(it)?.achievement ?: -1.0 }
            SortMode.ACH_ASC -> list.sortedBy { pbOf(it)?.achievement ?: 999.0 }
            SortMode.DX_DESC -> list.sortedByDescending { pbOf(it)?.dxScore ?: -1 }
            SortMode.BPM_DESC -> list.sortedByDescending { it.song.bpm }
            SortMode.BPM_ASC -> list.sortedBy { it.song.bpm }
            SortMode.VER_DESC -> list.sortedWith(
                compareByDescending<SelectableEntry> { it.song.versionId ?: -1 }.thenBy { it.song.musicId ?: 0 },
            )

            SortMode.VER_ASC -> list.sortedWith(
                compareBy<SelectableEntry> { it.song.versionId ?: 999 }.thenBy { it.song.musicId ?: 0 },
            )

            SortMode.DEFAULT -> if (mode == CategoryMode.LEVEL && q.isEmpty() && !bgaOnly) {
                list.sortedWith(
                    compareBy<SelectableEntry> { lvValue(it) }.thenBy { it.song.genreId ?: 999 },
                )
            } else {
                // Stable: keeps the Room/library order (catalog order, then local imports).
                list
            }
        }
    }

    /** `renderFolderStats`: CLEAR (≥80%), SSS (≥100%), FC (FC/FC+/AP/AP+), AP (AP/AP+). */
    fun folderStats(
        entries: List<SelectableEntry>,
        preferredSlot: Int,
        personalBests: Map<String, PersonalBest>,
    ): FolderStats {
        var cleared = 0
        var sss = 0
        var fc = 0
        var ap = 0
        for (e in entries) {
            val pb = personalBests[pbKey(e.song.id, resolvedSlot(e, preferredSlot))] ?: continue
            if (pb.achievement >= 80.0) cleared++
            if (pb.achievement >= 100.0) sss++
            if (pb.clearLamp in FC_LAMPS) fc++
            if (pb.clearLamp == "AP" || pb.clearLamp == "AP+") ap++
        }
        return FolderStats(entries.size, cleared, sss, fc, ap)
    }

    /**
     * `switchCounterpart`: DX ⇄ スタンダード. Returns the new index inside the current folder, or
     * null when the counterpart lives in another folder — then `focusSongId` must be selected
     * after switching to `Genre` mode with the counterpart's genre (as the web does).
     */
    fun findCounterpartInFolder(entries: List<SelectableEntry>, currentIndex: Int): Int? {
        val cur = entries.getOrNull(currentIndex) ?: return null
        val targetId = cur.song.counterpartId ?: return null
        val idx = entries.indexOfFirst { it.song.id == targetId }
        return if (idx >= 0) idx else null
    }

    private val FC_LAMPS = setOf("FC", "FC+", "AP", "AP+")

    private fun compareJapanese(a: String, b: String): Int = try {
        val collator = Collator.getInstance(Locale.JAPANESE)
        collator.compare(a, b)
    } catch (_: Throwable) {
        a.compareTo(b)
    }
}
