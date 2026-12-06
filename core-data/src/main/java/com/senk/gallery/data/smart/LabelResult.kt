package com.senk.gallery.data.smart

/**
 * 端侧图像分类引擎输出的原始标签。
 *
 * @param text 引擎返回的标签文本（ML Kit 为英文 Title Case，如 `Person` / `Hot dog`）
 * @param confidence 置信度 0..1
 */
data class LabelResult(
    val text: String,
    val confidence: Float,
)
