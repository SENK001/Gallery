package com.senk.gallery.data.smart

import android.content.Context

/**
 * 端侧分类引擎选择点。
 *
 * 最终按引擎评估规则只保留一个实现；当前默认 ML Kit bundled 模型。
 * 若评估后改用 TFLite，只需替换本工厂返回的适配器，扫描/存储/映射/UI 不变。
 */
object SmartImageLabelerFactory {

    fun create(context: Context): SmartImageLabeler = MlKitSmartImageLabeler(context)
}
