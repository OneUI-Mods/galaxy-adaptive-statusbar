package net.ryuya_dev.galaxybar

import kotlin.jvm.JvmStatic

/* Frozen Android 16 admission rules; hook sources are recorded in docs/compatibility. */
object Android16Hooks {
    const val LAUNCHER_VERSION: Long = 1750305027L
    const val TASK_SCENE_VIEW: String = "com.honeyspace.ui.common.taskScene.TaskSceneView"
    const val TASK_SCENE_DATA: String = "com.honeyspace.ui.common.taskScene.TaskSceneData"
    const val BUILD: String = "BP4A.251205.006.S948QOPS1AZHL"

    @JvmStatic
    fun supports(
        sdk: Int,
        manufacturer: String?,
        model: String?,
        device: String?,
        display: String?,
    ): Boolean {
        // メーカー名・機種名・ビルド番号縛りは廃止し、対象 SDK と各機能のクラス・ライブラリ契約検証で判定する。
        return sdk == 36
    }
}
