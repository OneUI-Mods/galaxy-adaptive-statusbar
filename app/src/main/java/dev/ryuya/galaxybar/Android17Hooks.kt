package dev.ryuya.galaxybar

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
        // BZI9 and BZJC use the same reviewed class and member contracts.
        return isCandidate(sdk, manufacturer, model, device) &&
            (display == BUILD || display == BZJC_BUILD)
    }

    fun isCandidate(sdk: Int, manufacturer: String?, model: String?, device: String?): Boolean =
        sdk == 37 && "samsung".equals(manufacturer, ignoreCase = true) &&
            model == "SM-S948Q" && device == "m3q"
}
