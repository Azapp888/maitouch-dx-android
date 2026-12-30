package com.maitouch.dx.game

import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer

/**
 * Parses the snapshots returned by the Rust engine into the Kotlin models.
 *
 * Two interchangeable decoders exist for `FrameSnapshot`:
 *
 *  - [parseFrame] — the legacy JSON contract (formerly wasm-bindgen → JSON.parse in src/main.ts),
 *    parsed with org.json. Used by the WASM-style `step() -> String` call and as a fallback.
 *  - [parseFrameBinary] — the compact binary contract written by the JNI `stepInto(ByteBuffer)`
 *    fast path into a direct ByteBuffer (`crates/maimai-engine/src/snapshot_bin.rs`). No JSON, no
 *    intermediate `JSONObject` / boxed values; enum-like strings (`kind`, `judgment`, `fast_late`,
 *    `label`, sound names) are shared constants, so a steady-state frame allocates only the
 *    `FrameSnapshot` / `RenderNote` / `JudgeEffect` value objects themselves (plus two tiny
 *    strings for `rank` / `clear_lamp`).
 *
 * Parsing is deliberately tolerant: missing JSON fields fall back to defaults so a schema
 * addition on the Rust side never crashes the render thread. The binary decoder is strict about
 * its magic/version/length and throws `IllegalArgumentException` on a malformed buffer.
 */
object SnapshotParser {

    // ---- binary protocol constants shared with crates/maimai-engine/src/snapshot_bin.rs ----
    private const val BIN_MAGIC = 0x314E534D // "MSN1"
    private const val BIN_VERSION = 1

    /** `NoteKind` serde names, indexed by the binary `kind` code. */
    private val NOTE_KINDS = arrayOf("Tap", "Hold", "Slide", "Touch", "TouchHold")

    /** `Judgment` serde names, indexed by the binary `judgment` code. */
    private val JUDGMENTS = arrayOf(
        "CriticalPerfect", "PerfectHigh", "PerfectLow", "GreatHigh",
        "GreatMid", "GreatLow", "Good", "Miss",
    )

    /** `JudgeEffect::label` (`Judgment::display_label()`), indexed by the same judgment code. */
    private val LABELS = arrayOf(
        "CRITICAL PERFECT", "PERFECT", "PERFECT", "GREAT", "GREAT", "GREAT", "GOOD", "MISS",
    )

    /** `FastLate` serde names, indexed by the binary `fast_late` code. */
    private val FAST_LATES = arrayOf("Exact", "Fast", "Late")

    /** `SoundEvent` serde names, indexed by the binary sound code. */
    private val SOUND_NAMES = arrayOf(
        "Answer", "Tap", "TapGreat", "TapGood", "Break", "Ex",
        "Touch", "Slide", "SlideBreak", "Firework", "Miss",
    )

    fun parseFrame(json: String): FrameSnapshot {
        if (json.isEmpty()) return FrameSnapshot()
        val root = JSONObject(json)
        val scoreObj = root.optJSONObject("score")
        val notesArr = root.optJSONArray("notes")
        val effectsArr = root.optJSONArray("effects")
        val soundsArr = root.optJSONArray("sounds")

        val notes = ArrayList<RenderNote>(notesArr?.length() ?: 0)
        if (notesArr != null) {
            for (i in 0 until notesArr.length()) {
                val o = notesArr.optJSONObject(i) ?: continue
                notes.add(parseNote(o))
            }
        }
        val effects = ArrayList<JudgeEffect>(effectsArr?.length() ?: 0)
        if (effectsArr != null) {
            for (i in 0 until effectsArr.length()) {
                val o = effectsArr.optJSONObject(i) ?: continue
                effects.add(parseEffect(o))
            }
        }
        val sounds = ArrayList<String>(soundsArr?.length() ?: 0)
        if (soundsArr != null) {
            for (i in 0 until soundsArr.length()) {
                sounds.add(soundsArr.optString(i))
            }
        }

        return FrameSnapshot(
            time = root.optDouble("time", 0.0),
            duration = root.optDouble("duration", 0.0),
            finished = root.optBoolean("finished", false),
            activeSensorMaskLo = root.optLong("active_sensor_mask_lo", 0L) and 0xFFFFFFFFL,
            activeSensorMaskHi = root.optLong("active_sensor_mask_hi", 0L) and 0xFFFFFFFFL,
            activeButtonMask = root.optInt("active_button_mask", 0) and 0xFF,
            score = if (scoreObj != null) parseScore(scoreObj) else ScoreSnapshot(),
            notes = notes,
            effects = effects,
            sounds = sounds,
        )
    }

    private fun parseCounts(o: JSONObject?): CategoryCounts {
        if (o == null) return CategoryCounts()
        return CategoryCounts(
            critical = o.optInt("critical", 0),
            perfect = o.optInt("perfect", 0),
            great = o.optInt("great", 0),
            good = o.optInt("good", 0),
            miss = o.optInt("miss", 0),
        )
    }

    private fun parseScore(o: JSONObject): ScoreSnapshot = ScoreSnapshot(
        achievement = o.optDouble("achievement", 0.0),
        achievementSub101 = o.optDouble("achievement_sub_101", 0.0),
        achievementSub100 = o.optDouble("achievement_sub_100", 0.0),
        basePct = o.optDouble("base_pct", 0.0),
        breakBonusPct = o.optDouble("break_bonus_pct", 0.0),
        rank = o.optString("rank", ""),
        clearLamp = o.optString("clear_lamp", ""),
        combo = o.optInt("combo", 0),
        maxCombo = o.optInt("max_combo", 0),
        dxScore = o.optInt("dx_score", 0),
        maxDxScore = o.optInt("max_dx_score", 0),
        dxStars = o.optInt("dx_stars", 0),
        classicScore = o.optInt("classic_score", 0),
        maxClassicScore = o.optInt("max_classic_score", 0),
        fastCount = o.optInt("fast_count", 0),
        lateCount = o.optInt("late_count", 0),
        totalNotes = o.optInt("total_notes", 0),
        judgedNotes = o.optInt("judged_notes", 0),
        total = parseCounts(o.optJSONObject("total")),
        tap = parseCounts(o.optJSONObject("tap")),
        hold = parseCounts(o.optJSONObject("hold")),
        slide = parseCounts(o.optJSONObject("slide")),
        touch = parseCounts(o.optJSONObject("touch")),
        brk = parseCounts(o.optJSONObject("brk")),
    )

    private fun parseNote(o: JSONObject): RenderNote = RenderNote(
        id = o.optInt("id", 0),
        kind = o.optString("kind", ""),
        time = o.optDouble("time", 0.0),
        button = o.optInt("button", 0),
        x = o.optDouble("x", 0.0).toFloat(),
        y = o.optDouble("y", 0.0).toFloat(),
        progress = o.optDouble("progress", 0.0).toFloat(),
        tailProgress = o.optDouble("tail_progress", 0.0).toFloat(),
        holdRatio = o.optDouble("hold_ratio", 0.0).toFloat(),
        isHolding = o.optBoolean("is_holding", false),
        isBreak = o.optBoolean("is_break", false),
        isEx = o.optBoolean("is_ex", false),
        isEach = o.optBoolean("is_each", false),
        isStar = o.optBoolean("is_star", false),
        hasFireworks = o.optBoolean("has_fireworks", false),
        starAngle = o.optDouble("star_angle", 0.0).toFloat(),
        slideStarU = o.optDouble("slide_star_u", 0.0).toFloat(),
        slideClearedU = o.optDouble("slide_cleared_u", 0.0).toFloat(),
        slideAlpha = o.optDouble("slide_alpha", 0.0).toFloat(),
    )

    private fun parseEffect(o: JSONObject): JudgeEffect = JudgeEffect(
        x = o.optDouble("x", 0.0).toFloat(),
        y = o.optDouble("y", 0.0).toFloat(),
        label = o.optString("label", ""),
        judgment = o.optString("judgment", ""),
        fastLate = o.optString("fast_late", "Exact"),
        isBreak = o.optBoolean("is_break", false),
        breakScore = o.optInt("break_score", 0),
        button = if (o.has("button") && !o.isNull("button")) o.optInt("button") else null,
        hasFireworks = o.optBoolean("has_fireworks", false),
        age = o.optDouble("age", 0.0).toFloat(),
    )

    fun parseSlidePaths(json: String): List<SlidePathExport> {
        if (json.isBlank()) return emptyList()
        val arr = JSONArray(json)
        val out = ArrayList<SlidePathExport>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            out.add(
                SlidePathExport(
                    id = o.optInt("id", 0),
                    points = parseFloatArray(o.optJSONArray("points")),
                    wifiLeft = parseFloatArray(o.optJSONArray("wifi_left")),
                    wifiRight = parseFloatArray(o.optJSONArray("wifi_right")),
                )
            )
        }
        return out
    }

    fun parseSensors(json: String): List<SensorMeta> {
        if (json.isBlank()) return emptyList()
        val arr = JSONArray(json)
        val out = ArrayList<SensorMeta>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            out.add(
                SensorMeta(
                    index = o.optInt("index", 0),
                    name = o.optString("name", ""),
                    x = o.optDouble("x", 0.0).toFloat(),
                    y = o.optDouble("y", 0.0).toFloat(),
                )
            )
        }
        return out
    }

    private fun parseFloatArray(arr: JSONArray?): FloatArray {
        if (arr == null || arr.length() == 0) return FloatArray(0)
        val out = FloatArray(arr.length())
        for (i in 0 until arr.length()) {
            out[i] = arr.optDouble(i, 0.0).toFloat()
        }
        return out
    }

    // ---------------------------------------------------------------------------------------
    // Binary FrameSnapshot decoder (JNI `stepInto(ByteBuffer)` fast path)
    // ---------------------------------------------------------------------------------------

    /**
     * Decodes the first [length] bytes of [buf] (a **little-endian** direct ByteBuffer filled by
     * the native `stepInto`) into a [FrameSnapshot]. The buffer's position/limit are not touched.
     *
     * Layout (version 1) — see `crates/maimai-engine/src/snapshot_bin.rs` for the authoritative
     * description:
     * ```
     * u32 magic, u16 version, u16 reserved, f64 time, f64 duration,
     * u8 finished, u8 pad, u16 pad, u32 sensor_lo, u32 sensor_hi, u32 button_mask
     * score: 5×f64, u8 rank_len + rank, u8 lamp_len + lamp, 5×u32 (combo, max_combo, dx_score,
     *        max_dx_score, dx_stars), 2×u64 (classic, max_classic), 4×u32 (fast, late, total,
     *        judged), 6×5×u32 counts (total, tap, hold, slide, touch, brk)
     * u32 note_count, notes: u32 id, f64 time, 9×f32, u8 kind, u8 button, u8 flags, u8 pad
     * u32 effect_count, effects: 3×f32 (x, y, age), u8 judgment, u8 fast_late, u8 flags,
     *        u8 button, u32 break_score
     * u32 sound_count, sounds: u8 code each
     * ```
     *
     * @throws IllegalArgumentException if the magic/version/length do not match.
     */
    fun parseFrameBinary(buf: ByteBuffer, length: Int): FrameSnapshot {
        if (length < HEADER_MIN_BYTES) {
            throw IllegalArgumentException("binary FrameSnapshot too short: $length bytes")
        }
        val r = BinReader(buf, length)
        val magic = r.i32()
        val version = r.u16()
        if (magic != BIN_MAGIC) {
            throw IllegalArgumentException("binary FrameSnapshot: bad magic 0x${magic.toUInt().toString(16)}")
        }
        if (version != BIN_VERSION) {
            throw IllegalArgumentException("binary FrameSnapshot: unsupported version $version")
        }
        r.skip(2) // reserved
        val time = r.f64()
        val duration = r.f64()
        val finished = r.u8() != 0
        r.skip(3) // reserved byte + u16
        val sensorMaskLo = r.u32AsLong()
        val sensorMaskHi = r.u32AsLong()
        val buttonMask = r.i32() and 0xFF

        // ---- score ----
        val achievement = r.f64()
        val achievementSub101 = r.f64()
        val achievementSub100 = r.f64()
        val basePct = r.f64()
        val breakBonusPct = r.f64()
        val rank = r.shortString()
        val clearLamp = r.shortString()
        val combo = r.i32()
        val maxCombo = r.i32()
        val dxScore = r.i32()
        val maxDxScore = r.i32()
        val dxStars = r.i32()
        val classicScore = r.i64().toInt()
        val maxClassicScore = r.i64().toInt()
        val fastCount = r.i32()
        val lateCount = r.i32()
        val totalNotes = r.i32()
        val judgedNotes = r.i32()
        val total = r.counts()
        val tap = r.counts()
        val hold = r.counts()
        val slide = r.counts()
        val touch = r.counts()
        val brk = r.counts()
        val score = ScoreSnapshot(
            achievement = achievement,
            achievementSub101 = achievementSub101,
            achievementSub100 = achievementSub100,
            basePct = basePct,
            breakBonusPct = breakBonusPct,
            rank = rank,
            clearLamp = clearLamp,
            combo = combo,
            maxCombo = maxCombo,
            dxScore = dxScore,
            maxDxScore = maxDxScore,
            dxStars = dxStars,
            classicScore = classicScore,
            maxClassicScore = maxClassicScore,
            fastCount = fastCount,
            lateCount = lateCount,
            totalNotes = totalNotes,
            judgedNotes = judgedNotes,
            total = total,
            tap = tap,
            hold = hold,
            slide = slide,
            touch = touch,
            brk = brk,
        )

        // ---- notes ----
        val noteCount = r.count()
        val notes = ArrayList<RenderNote>(noteCount)
        for (i in 0 until noteCount) {
            val id = r.i32()
            val nTime = r.f64()
            val x = r.f32()
            val y = r.f32()
            val progress = r.f32()
            val tailProgress = r.f32()
            val holdRatio = r.f32()
            val starAngle = r.f32()
            val slideStarU = r.f32()
            val slideClearedU = r.f32()
            val slideAlpha = r.f32()
            val kind = r.u8()
            val button = r.u8()
            val flags = r.u8()
            r.skip(1)
            notes.add(
                RenderNote(
                    id = id,
                    kind = NOTE_KINDS[kind],
                    time = nTime,
                    button = button,
                    x = x,
                    y = y,
                    progress = progress,
                    tailProgress = tailProgress,
                    holdRatio = holdRatio,
                    isHolding = (flags and 1) != 0,
                    isBreak = (flags and 2) != 0,
                    isEx = (flags and 4) != 0,
                    isEach = (flags and 8) != 0,
                    isStar = (flags and 16) != 0,
                    hasFireworks = (flags and 32) != 0,
                    starAngle = starAngle,
                    slideStarU = slideStarU,
                    slideClearedU = slideClearedU,
                    slideAlpha = slideAlpha,
                )
            )
        }

        // ---- effects ----
        val effectCount = r.count()
        val effects = ArrayList<JudgeEffect>(effectCount)
        for (i in 0 until effectCount) {
            val x = r.f32()
            val y = r.f32()
            val age = r.f32()
            val judgment = r.u8()
            val fastLate = r.u8()
            val flags = r.u8()
            val button = r.u8()
            val breakScore = r.i32()
            effects.add(
                JudgeEffect(
                    x = x,
                    y = y,
                    label = LABELS[judgment],
                    judgment = JUDGMENTS[judgment],
                    fastLate = FAST_LATES[fastLate],
                    isBreak = (flags and 1) != 0,
                    breakScore = breakScore,
                    button = if ((flags and 4) != 0) button else null,
                    hasFireworks = (flags and 2) != 0,
                    age = age,
                )
            )
        }

        // ---- sounds ----
        val soundCount = r.count()
        val sounds = ArrayList<String>(soundCount)
        for (i in 0 until soundCount) {
            sounds.add(SOUND_NAMES[r.u8()])
        }

        if (r.position != length) {
            throw IllegalArgumentException(
                "binary FrameSnapshot: decoded ${r.position} of $length bytes"
            )
        }
        return FrameSnapshot(
            time = time,
            duration = duration,
            finished = finished,
            activeSensorMaskLo = sensorMaskLo,
            activeSensorMaskHi = sensorMaskHi,
            activeButtonMask = buttonMask,
            score = score,
            notes = notes,
            effects = effects,
            sounds = sounds,
        )
    }

    /** Fixed-size header prefix — anything shorter cannot even carry magic + version. */
    private const val HEADER_MIN_BYTES = 40

    /** Allocation-free absolute-index reader over a little-endian [ByteBuffer]. */
    private class BinReader(private val b: ByteBuffer, private val length: Int) {
        var position: Int = 0

        fun skip(n: Int) {
            position += n
        }

        fun u8(): Int {
            val v = b.get(position).toInt() and 0xFF
            position += 1
            return v
        }

        fun u16(): Int {
            val v = b.getShort(position).toInt() and 0xFFFF
            position += 2
            return v
        }

        fun i32(): Int {
            val v = b.getInt(position)
            position += 4
            return v
        }

        /** Unsigned 32-bit sensor mask widened to Long (same value the JSON parser produces). */
        fun u32AsLong(): Long = i32().toLong() and 0xFFFF_FFFFL

        fun i64(): Long {
            val v = b.getLong(position)
            position += 8
            return v
        }

        fun f32(): Float {
            val v = b.getFloat(position)
            position += 4
            return v
        }

        fun f64(): Double {
            val v = b.getDouble(position)
            position += 8
            return v
        }

        /** Element count of a following sequence; rejects negative/huge values early. */
        fun count(): Int {
            val n = i32()
            if (n < 0 || n > length) {
                throw IllegalArgumentException("binary FrameSnapshot: invalid element count $n")
            }
            return n
        }

        /** `u8 len` + UTF-8 bytes (rank / clear_lamp; at most 6 chars today). */
        fun shortString(): String {
            val n = u8()
            if (n == 0) return ""
            val bytes = ByteArray(n)
            for (i in 0 until n) bytes[i] = b.get(position + i)
            position += n
            return String(bytes, Charsets.UTF_8)
        }

        fun counts(): CategoryCounts = CategoryCounts(
            critical = i32(),
            perfect = i32(),
            great = i32(),
            good = i32(),
            miss = i32(),
        )
    }
}
