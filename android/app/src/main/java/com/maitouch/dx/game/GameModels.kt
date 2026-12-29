package com.maitouch.dx.game

/**
 * Kotlin mirrors of the engine's JSON data model (see src/types.ts + crates/maimai-engine/src/engine.rs).
 * Field names in the JSON stay snake_case; Kotlin uses camelCase and SnapshotParser maps them.
 *
 * Original web source: https://github.com/MiaM1ku/online-maimai (MaiTouch DX).
 */

data class CategoryCounts(
    val critical: Int = 0,
    val perfect: Int = 0,
    val great: Int = 0,
    val good: Int = 0,
    val miss: Int = 0,
)

data class ScoreSnapshot(
    val achievement: Double = 0.0,
    val achievementSub101: Double = 0.0,
    val achievementSub100: Double = 0.0,
    val basePct: Double = 0.0,
    val breakBonusPct: Double = 0.0,
    val rank: String = "",
    val clearLamp: String = "",
    val combo: Int = 0,
    val maxCombo: Int = 0,
    val dxScore: Int = 0,
    val maxDxScore: Int = 0,
    val dxStars: Int = 0,
    val classicScore: Int = 0,
    val maxClassicScore: Int = 0,
    val fastCount: Int = 0,
    val lateCount: Int = 0,
    val totalNotes: Int = 0,
    val judgedNotes: Int = 0,
    val total: CategoryCounts = CategoryCounts(),
    val tap: CategoryCounts = CategoryCounts(),
    val hold: CategoryCounts = CategoryCounts(),
    val slide: CategoryCounts = CategoryCounts(),
    val touch: CategoryCounts = CategoryCounts(),
    val brk: CategoryCounts = CategoryCounts(),
)

data class RenderNote(
    val id: Int = 0,
    val kind: String = "",
    val time: Double = 0.0,
    val button: Int = 0,
    val x: Float = 0f,
    val y: Float = 0f,
    val progress: Float = 0f,
    val tailProgress: Float = 0f,
    val holdRatio: Float = 0f,
    val isHolding: Boolean = false,
    val isBreak: Boolean = false,
    val isEx: Boolean = false,
    val isEach: Boolean = false,
    val isStar: Boolean = false,
    val hasFireworks: Boolean = false,
    val starAngle: Float = 0f,
    val slideStarU: Float = 0f,
    val slideClearedU: Float = 0f,
    val slideAlpha: Float = 0f,
)

data class JudgeEffect(
    val x: Float = 0f,
    val y: Float = 0f,
    val label: String = "",
    val judgment: String = "",
    val fastLate: String = "Exact",
    val isBreak: Boolean = false,
    val breakScore: Int = 0,
    val button: Int? = null,
    val hasFireworks: Boolean = false,
    val age: Float = 0f,
)

data class SlidePathExport(
    val id: Int,
    val points: FloatArray,
    val wifiLeft: FloatArray,
    val wifiRight: FloatArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SlidePathExport) return false
        return id == other.id && points.contentEquals(other.points) &&
            wifiLeft.contentEquals(other.wifiLeft) && wifiRight.contentEquals(other.wifiRight)
    }

    override fun hashCode(): Int {
        var result = id
        result = 31 * result + points.contentHashCode()
        result = 31 * result + wifiLeft.contentHashCode()
        result = 31 * result + wifiRight.contentHashCode()
        return result
    }
}

data class SensorMeta(
    val index: Int,
    val name: String,
    val x: Float,
    val y: Float,
)

data class FrameSnapshot(
    val time: Double = 0.0,
    val duration: Double = 0.0,
    val finished: Boolean = false,
    /** Engine u32 sensor masks are widened to Long so all 32 bits survive JSON parsing. */
    val activeSensorMaskLo: Long = 0L,
    val activeSensorMaskHi: Long = 0L,
    val activeButtonMask: Int = 0,
    val score: ScoreSnapshot = ScoreSnapshot(),
    val notes: List<RenderNote> = emptyList(),
    val effects: List<JudgeEffect> = emptyList(),
    val sounds: List<String> = emptyList(),
)

// NOTE: PlayerSettings and CenterDisplayMode live in `com.maitouch.dx.data.PlayerSettings`
// (android-app's application layer) and are shared by GameLoop / MaiRenderer — no duplicate
// definition here. GameModels only contains the engine's JSON data model.
