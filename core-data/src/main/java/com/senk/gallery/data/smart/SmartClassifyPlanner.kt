package com.senk.gallery.data.smart

/**
 * 增量扫描计划：从全部照片候选中挑出「未识别过 / 修改时间已变化」的条目。
 *
 * 纯函数，便于 JVM 单元测试；不碰 Android / SQLite。
 */
object SmartClassifyPlanner {

    fun pending(
        candidates: List<ClassifyCandidate>,
        knownDateModified: Map<Long, Long>,
    ): List<ClassifyCandidate> =
        candidates.filter { candidate ->
            knownDateModified[candidate.id] != candidate.dateModified
        }
}
