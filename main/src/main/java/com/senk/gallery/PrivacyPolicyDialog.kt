package com.senk.gallery

import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import com.senk.gallery.ui.dialog.GalleryDialog

/**
 * 用户协议与隐私政策弹窗（首启同意页与设置页共用）。
 *
 * 正文很高：内容区固定为屏幕高度的一部分，交给 [GalleryDialog] 内部的 ScrollView 滚动；
 * 标题 / 圆角 / 关闭按钮由统一对话框提供，按钮与隐私页「退出 / 同意」同款胶囊样式。
 */
object PrivacyPolicyDialog {

    /** 政策正文可滚动区域占屏幕高度比例（加上标题/按钮后整体约 80%）。 */
    private const val POLICY_BODY_HEIGHT_RATIO = 0.62f

    fun show(activity: AppCompatActivity) {
        // 用一个临时 FrameLayout 作为 inflate 父容器，避免 InflateParams 告警（布局参数随后覆盖）。
        val content = activity.layoutInflater.inflate(
            R.layout.dialog_privacy_policy,
            FrameLayout(activity),
            false,
        )
        content.layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            (activity.resources.displayMetrics.heightPixels * POLICY_BODY_HEIGHT_RATIO).toInt(),
        )
        GalleryDialog.builder(activity)
            .setTitle(activity.getString(R.string.privacy_policy_title))
            .setContent(content)
            .setPositiveButton(activity.getString(R.string.privacy_close))
            .show()
    }
}
