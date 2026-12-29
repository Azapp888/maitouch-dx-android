package com.maitouch.dx.game

import org.json.JSONArray
import org.json.JSONObject

/**
 * Parses the JSON strings returned by the Rust engine (formerly wasm-bindgen → JSON.parse in
 * src/main.ts) into the Kotlin models. Uses org.json (bundled with Android, zero extra deps).
 *
 * Parsing is deliberately tolerant: missing fields fall back to defaults so a schema addition
 * on the Rust side never crashes the render thread.
 */
object SnapshotParser {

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
}
