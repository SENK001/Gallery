package com.senk.gallery.data.smart

import android.graphics.Bitmap

/**
 * 端侧图像分类引擎抽象。
 *
 * 扫描管线（`SmartClassifyManager`）只依赖本接口与 [LabelResult]；具体引擎
 * （ML Kit bundled / TFLite + 自备模型）由 [SmartImageLabelerFactory] 选择。
 * 这样引擎评估/替换不会扩散到存储、映射、Provider 与 UI。
 */
interface SmartImageLabeler {

    /** 引擎标识（日志/评估记录用，如 `mlkit-image-labeling-17.0.9`）。 */
    val engineId: String

    /**
     * 对一张缩略图做标注。
     *
     * 实现需保证：单协程顺序调用；失败抛异常由上层跳过该张。
     * Bitmap 的生命周期由调用方管理，实现不要在返回后继续持有。
     */
    suspend fun label(bitmap: Bitmap): List<LabelResult>

    /** 释放底层模型/解释器（进程退出或引擎切换时调用）。 */
    fun close()
}
