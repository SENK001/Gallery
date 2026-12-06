package com.senk.gallery.data.smart

/**
 * 智能分类扫描候选：只含扫描/增量判断需要的字段，避免为大库加载全量媒体字段。
 *
 * @param id MediaStore 媒体 id
 * @param dateTaken 拍摄时间（毫秒；为空时已回退为修改时间）
 * @param dateModified 修改时间（毫秒；用于增量判断，变化即重新识别）
 */
data class ClassifyCandidate(
    val id: Long,
    val dateTaken: Long,
    val dateModified: Long,
)
