package net.ryuya_dev.galaxybar

import kotlin.jvm.JvmStatic

/* Android 17 is reviewed independently; never fall back to Android 16 on a mismatch. */
object Android17Hooks {
    const val LAUNCHER_VERSION: Long = 1800705053L
    const val TASK_SCENE_VIEW: String = "com.honeyspace.common.taskscene.TaskSceneView"
    const val TASK_SCENE_DATA: String = "com.honeyspace.common.taskscene.TaskSceneData"
    const val BUILD: String = "CP2A.260605.016.S948QOPU1BZI9"
    const val BZJC_BUILD: String = "CP2A.260605.016.S948QOPU1BZJC"
    const val CANDIDATE_FIRMWARE: String = "S948QOPU1BZI9"

    @JvmStatic
    fun supports(
        sdk: Int,
        manufacturer: String?,
        model: String?,
        device: String?,
        display: String?,
    ): Boolean {
        // 機種名・ビルド番号縛りは廃止し、Samsung 製 Android 17+ 端末と各機能の契約検証で判定する。
        return isCandidate(sdk, manufacturer)
    }

    fun isCandidate(sdk: Int, manufacturer: String?): Boolean =
        sdk >= 37 && "samsung".equals(manufacturer, ignoreCase = true)
}
