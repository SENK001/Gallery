package com.senk.gallery.data.smart

import android.content.Context
import android.os.SystemClock
import android.util.Log
import android.util.Size
import com.senk.gallery.data.provider.MediaStoreFetcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.channels.BufferOverflow

/**
 * 智能分类扫描调度器。
 *
 * 生命周期：`MainActivity.onStart`（媒体权限已授予时）→ `start()`；
 * `MainActivity.onStop` → `pause()`。只在应用前台扫描，结果持久化，下次继续。
 *
 * 关键约束：
 * - 单协程顺序推理（ML Kit/TFLite 单实例），每张 `delay(THROTTLE_MS)` 让出 CPU；
 * - 每 [BATCH_SIZE] 条事务落盘；取消时用 `NonCancellable` 落盘最后一批；
 * - 进度通过 [changes] 热流通知 UI，**不 notify Provider 根 URI**，避免照片页回顶重载；
 * - 未命中类别的照片也写 `category = NULL`，用 `date_modified` 标记已处理，避免重复推理。
 */
object SmartClassifyManager {

    private const val TAG = "SmartClassify"

    private const val BATCH_SIZE = 20
    private const val THROTTLE_MS = 30L
    private const val NOTIFY_INTERVAL_MS = 2_000L
    private val THUMBNAIL_SIZE = Size(320, 320)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private val scanLock = Mutex()
    private val engineLock = Mutex()

    private var job: Job? = null

    private val _changes = MutableSharedFlow<Unit>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /** 分类结果变化（批次落盘/扫描结束）时发射；UI 收集后刷新相册页。 */
    val changes: SharedFlow<Unit> = _changes.asSharedFlow()

    @Volatile
    private var lastEmitAt = 0L

    @Volatile
    private var labeler: SmartImageLabeler? = null

    /** 开始/继续扫描；重复调用幂等，已有活动任务时直接返回。 */
    fun start(context: Context) {
        synchronized(lock) {
            if (job?.isActive == true) {
                return
            }
            val appContext = context.applicationContext
            job = scope.launch {
                try {
                    // 单次扫描串行：onStop→onStart 快速切换时，新任务等旧任务落盘完成再开始。
                    scanLock.withLock { scan(appContext) }
                } catch (e: CancellationException) {
                    // pause() 主动取消：不是失败，不记错误日志。
                    throw e
                } catch (e: Exception) {
                    // 扫描是后台增强能力，任何异常都不能影响相册主流程。
                    Log.e(TAG, "smart classify scan failed", e)
                }
            }
        }
    }

    /** 暂停扫描（应用退到后台/进入其它 Activity）；已识别批次会被落盘。 */
    fun pause() {
        synchronized(lock) {
            job?.cancel()
            job = null
        }
    }

    private suspend fun scan(context: Context) {
        val resolver = context.contentResolver
        val store = SmartClassifyStore.get(context)

        val candidates = try {
            MediaStoreFetcher.classifyCandidates(resolver)
        } catch (e: Exception) {
            Log.e(TAG, "classifyCandidates failed", e)
            return
        }
        val candidateIds = HashSet<Long>(candidates.size)
        candidates.forEach { candidateIds.add(it.id) }

        val pruned = try {
            store.pruneNotIn(candidateIds)
        } catch (e: Exception) {
            Log.e(TAG, "prune failed", e)
            0
        }
        if (pruned > 0) {
            emitChanges(force = true)
        }
        if (candidates.isEmpty()) {
            // 空媒体库也要 prune：否则全部照片被删后仍会残留旧的分类行。
            return
        }

        val known = try {
            store.knownDateModified()
        } catch (e: Exception) {
            Log.e(TAG, "knownDateModified failed", e)
            emptyMap()
        }
        val pending = SmartClassifyPlanner.pending(candidates, known)
        Log.i(
            TAG,
            "scan start: candidates=${candidates.size}, pending=${pending.size}, pruned=$pruned",
        )
        if (pending.isEmpty()) {
            emitChanges(force = true)
            return
        }

        val engine = engine(context)
        val batch = ArrayList<SmartClassifyStore.Classification>(BATCH_SIZE)
        var labeled = 0
        var failed = 0
        try {
            pending.forEach { candidate ->
                currentCoroutineContext().ensureActive()

                val bitmap = try {
                    resolver.loadThumbnail(
                        MediaStoreFetcher.imageUri(candidate.id),
                        THUMBNAIL_SIZE,
                        null,
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failed++
                    Log.w(TAG, "loadThumbnail failed: id=${candidate.id}", e)
                    return@forEach
                }

                val labels = try {
                    engine.label(bitmap)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failed++
                    Log.w(TAG, "label failed: id=${candidate.id}", e)
                    return@forEach
                }

                val category = SmartCategory.resolve(labels)
                val top = labels.maxByOrNull { it.confidence }
                batch.add(
                    SmartClassifyStore.Classification(
                        mediaId = candidate.id,
                        category = category?.code,
                        confidence = top?.confidence ?: 0f,
                        labels = diagnosticLabels(labels),
                        mediaDate = candidate.dateTaken,
                        dateModified = candidate.dateModified,
                    ),
                )
                labeled++

                if (batch.size >= BATCH_SIZE) {
                    store.upsertBatch(batch)
                    batch.clear()
                    emitChanges()
                }
                delay(THROTTLE_MS)
            }
        } finally {
            withContext(NonCancellable) {
                if (batch.isNotEmpty()) {
                    runCatching { store.upsertBatch(batch) }
                }
            }
            emitChanges(force = true)
            Log.i(TAG, "scan done: labeled=$labeled, failed=$failed")
        }
    }

    /** 懒加载并复用引擎；`engineLock` 防止并发创建多个模型实例。 */
    private suspend fun engine(context: Context): SmartImageLabeler = engineLock.withLock {
        labeler ?: SmartImageLabelerFactory.create(context).also { labeler = it }
    }

    private fun diagnosticLabels(labels: List<LabelResult>): String? {
        if (labels.isEmpty()) {
            return null
        }
        return labels
            .sortedByDescending { it.confidence }
            .take(3)
            .joinToString(", ") { "${it.text}:${it.confidence}" }
    }

    /** 节流发射：最多每 [NOTIFY_INTERVAL_MS] 一次；扫描结束/清理后强制一次。 */
    private fun emitChanges(force: Boolean = false) {
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastEmitAt < NOTIFY_INTERVAL_MS) {
            return
        }
        lastEmitAt = now
        _changes.tryEmit(Unit)
    }
}
