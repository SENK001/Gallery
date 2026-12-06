package com.senk.gallery.data.smart

import android.content.Context
import android.graphics.Bitmap
import com.google.mlkit.common.MlKit
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.label.ImageLabeler
import com.google.mlkit.vision.label.ImageLabeling
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * ML Kit 图片标注适配器（bundled 模型，推理完全在设备本地）。
 *
 * - 不依赖 Google Play Services 下载模型；模型随 APK 分发；
 * - 客户端单例复用，首次创建会加载模型，应只在 `Dispatchers.IO` 调用；
 * - `Task` 用 `suspendCancellableCoroutine` 包装，避免额外引入
 *   `kotlinx-coroutines-play-services`。
 */
class MlKitSmartImageLabeler(context: Context) : SmartImageLabeler {

    private val client: ImageLabeler = run {
        // Manifest 移除了 ML Kit 的自动初始化 Provider（避免未同意前初始化三方 SDK），
        // 这里在「隐私同意 + 媒体权限授予后」由扫描器首次创建适配器时手动初始化。
        MlKit.initialize(context.applicationContext)
        ImageLabeling.getClient(
            ImageLabelerOptions.Builder()
                // 与服务端/其他引擎评估口径一致：低于 0.5 的标签不参与类别映射。
                .setConfidenceThreshold(CONFIDENCE_THRESHOLD)
                .build(),
        )
    }

    override val engineId: String = "mlkit-image-labeling-$MODEL_VERSION"

    override suspend fun label(bitmap: Bitmap): List<LabelResult> =
        suspendCancellableCoroutine { continuation ->
            val input = InputImage.fromBitmap(bitmap, 0)
            client.process(input)
                .addOnSuccessListener { labels ->
                    if (continuation.isActive) {
                        continuation.resume(
                            labels.map { LabelResult(text = it.text, confidence = it.confidence) },
                        )
                    }
                }
                .addOnFailureListener { error ->
                    if (continuation.isActive) {
                        continuation.resumeWithException(error)
                    }
                }
        }

    override fun close() {
        client.close()
    }

    private companion object {
        const val CONFIDENCE_THRESHOLD = 0.5f

        /** 与 `libs.versions.toml` 中 `mlkitImageLabeling` 保持一致（仅用于日志标识）。 */
        const val MODEL_VERSION = "17.0.9"
    }
}
