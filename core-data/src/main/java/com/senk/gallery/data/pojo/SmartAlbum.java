package com.senk.gallery.data.pojo;

import com.senk.gallery.data.entity.MediaSet;

/**
 * 智能分类相册（应用内端侧模型识别结果）。
 *
 * <p>不复制媒体文件，成员由 {@code SmartClassifyStore} 按类别 code 维护；相册行里
 * {@code bucket_id} 复用为类别 code，内容查询走 {@code albums/smart/{category}}。</p>
 */
public class SmartAlbum extends MediaSet {

    private String category = "";

    public String getCategory() {
        return category;
    }

    public void setCategory(String category) {
        this.category = category == null ? "" : category;
    }
}
