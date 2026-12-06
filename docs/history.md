# 开发史与设备适配记录

本文件按时间正序记录**长期有效的实测结论与根因**：每条的「背景 / 根因 / 修法 / 验证数据」都可在后续排查中复用。按日期实录，不用删除线；早期结论后来被推翻的，在该条内以「更正记录」子条目说明结论变化。

「未覆盖」项不在这里展开，统一汇总在 [暂缓项与已知限制](backlog.md)。

---

## 开发期设备适配记录（首轮真机验证前，按主题整理）

早期开发没有逐条记录日期，按主题保留；其中多条在 2026-09-26 真机复测中复核过。

### 数据层

**1. `MediaStore.MediaColumns.XMP` 是 BLOB**

- 根因：MediaProvider 把 XMP 以 BLOB 存储，直接 `Cursor.getString()` 抛 `Unable to convert BLOB to string`，**整条查询失败**。
- 修法：`MediaStoreFetcher.readXmp()` 按列类型读取（BLOB 按 UTF-8 转字符串）。
- 验证：2026-09-26 真机相册计数「动态照片 12 项」正常，证明 `XMP LIKE` 过滤 BLOB 列可用。

**2. 排序表达式的白名单与稳定键**

- 介质：`SORT_DATE_DESC = COALESCE(date_taken, date_modified * 1000) DESC, _id DESC`。
- **更正记录**：曾以为 MediaProvider 的严格校验「只允许列名 + ASC/DESC、不支持表达式」。真机复测（Git 版本对照 `MediaProvider.java:6053-6059` 与 `util/SQLiteTokenizer.java`）确认实际是**逐 token 白名单**：数字、括号、`*` 不产生 token；`COALESCE` 命中允许的函数表即放行；`datetaken` / `date_modified` 属允许列名。真机 `content query` 用 `COALESCE(datetaken, date_modified * 1000) DESC` 通过且顺序正确；把列名写成 Kotlin 常量名（`date_taken`、`no_such_column`）才报 `Invalid token`。
- 稳定次级键 `_id DESC`（防御性加固）：SQLite 对完全并列的排序键不保证返回顺序，配合 limit/offset 分页理论上可能重复/漏项（本库 216 张图片中有 2 组并列）。追加后并列组内顺序确定为「新在前」。**实测去掉该键后连续 4 次查询结果也一致**（本库未复现不稳定），保留属加固。
- 口径澄清：`MediaStore.Files`（`content://media/external/file`）原始行数 1749 **含非媒体文件**；其中 1525 条 `datetaken` 为 NULL 的**全部是这些非媒体文件**。应用展示的媒体条目 223 条（216 图 + 7 视频）的 `datetaken` **全部非 NULL**，即 `COALESCE` 回退在本库不参与排序。

**3. `UriMatcher` 子节点按注册顺序匹配**

- 根因：先注册的 `albums/*` 通配节点会遮挡后注册的 `albums/folder/*`、`albums/app/*`，多段 URI 返回 `NO_MATCH`。
- 修法/约定：注册顺序必须「具体模式在前、通配在后」（`GalleryProvider.kt` 中 `CODE_FOLDER_ITEMS` / `CODE_APP_ITEMS` 先于 `CODE_ALBUM_ITEMS`）。
- 验证：2026-09-26 真机复测，相册详情/目录相册/三方相册均正常取数。

**4. `owner_package_name` 对非 owner 应用不可见**

- 根因：读取为 null，三方应用相册不能按该列过滤。
- 修法：按 bucket 名映射分组后以 `bucket_id IN (…)` 查询；仅在读到的 owner 为空时回退 `owner_package_name = ?`。

### GL 宫格与查看器

**5. 「默认 z-order 被窗口遮挡」的结论更正**

- **更正记录**：早期判定「`SurfaceView` 默认 z-order 会被窗口层遮挡、必须 `setZOrderOnTop(true)`」。真正原因是给 `GLSurfaceView` 本身调了 `setBackgroundColor`——View 背景绘制在**窗口层**，会盖住位于窗口**后方**的 surface。
- 修法：**不给 GL View 设 View 背景**，清屏色走 `glClearColor`。实测去掉背景后默认 z-order 完全可用：
  - 查看器：默认 z-order，标题栏/底栏以 `FrameLayout` 覆盖层叠加，正常显示与接收触摸；
  - 宫格：起初保留 `setZOrderOnTop(true)`；后因底部悬浮胶囊导航要盖在宫格上、缩略图从胶囊下方滚过，**改为默认 z-order**；
  - 视频播放器：同样默认 z-order（半透明覆盖层要能透出视频）。

**6. GL 面遮挡窗口 View → 空态文案进 GL 绘制**

- 根因：GL surface 若位于窗口层之上会遮挡窗口绘制的 View。
- 修法：宫格空态文案改为在 GL 内绘制（`BadgeCache.emptyText` 纹理化文本），不再用 `TextView`；改用默认 z-order 后该约束依然保留（统一走 GL 内绘制）。

**7. 大图翻页「闪烁一下」**

- 根因：早期实现让 `GlImageViewer` 尺寸贴合当前照片（`wrap_content` + `onMeasure`），切到不同尺寸照片时 surface 改变大小——系统在新尺寸下会**先把旧缓冲拉伸合成 1~2 帧**（抓帧实测：settle 后一帧照片被压扁、下一帧才正确）。
- 修法：GL 视图恒定 `match_parent`，整个会话内不改变 surface 尺寸；照片 fit 与留白全部由渲染器绘制。闪烁消失。

**8. 视频「画面颠倒」**

- 根因（用合成测试视频定位，无旋转 / 90° 元数据两种）：
  1. `GlVideoView` 的 UV 映射把 v=0 放在了画面顶部（与 GL 常规相反），所有视频被上下翻转；
  2. MediaPlayer 渲染到 Surface 时**已按容器元数据旋转**，`videoWidth/Height` 是旋转后的显示尺寸；实现里又用 `MediaMetadataRetriever`/`MediaExtractor` 读到的 rotation 手动转了一遍 → 二次旋转。
- 修法：去掉手动旋转与尺寸交换；UV 改为常规约定（左上顶点 `(0,1)`、左下 `(0,0)`）并乘 `getTransformMatrix()`。查看器动态照片叠加（`GlImagePagerRenderer.drawVideoQuad`）曾沿用照片纹理约定（v=0 在顶部）同样颠倒，已同步改为同一约定。

**9. 新拍/动态照片「一直闪烁」**

- 根因：查看器解码最长边原为 `视口最长边 × 2`（本机 5544 → 受 `GL_MAX_TEXTURE_SIZE` 限制实际 4096），单张纹理 2304×4096 ≈ 36MB；工作集（当前页 + 前后各一页）两张就超过 64MB 纹理缓存 → **LRU 每帧互相淘汰**，`drawPage` 发现缺纹理又触发解码上传，形成「解码→上传→淘汰→重解码」死循环（logcat 实测 100ms/轮，画面在两页纹理间逐帧交替）。
- 修法：解码上限改为 `min(GL_MAX_TEXTURE_SIZE, 视口最长边)`（纹理约 17~23MB），缓存提升到 **96MB**，工作集可完整驻留。
- 验证：循环消失，稳定性实测 **0/3120 帧差异**。

### 视频播放器

**10. 覆盖层要「半透明 + 看得见视频」，窗口必须透明**

- 根因：默认 z-order 下 surface 位于窗口**之后**，窗口不透明背景会把半透明栏合成成不透明黑，视频透不过来。
- 修法：窗口（decorView/主题背景）设为透明 + `#99000000` 栏；横屏实测有效。

**11. 「暂停后栏仍会自动隐藏 / 再点播放无效」**

- 根因：`VideoPlayManager.start()/pause()` 均为主线程 post（异步生效），而 `togglePlayback` 同步读 `isPlaying()` 并调用 `scheduleAutoHide()`——暂停瞬间 `isPlaying()` 仍为 true，重新排上 5s 自动隐藏；恢复瞬间仍为 false，计时器又排不上。
- 修法：播放/暂停两个分支都用 `handler.post { scheduleAutoHide() }`，等状态生效后再排计时器。

**12. 封装进 `VideoPlayManager` 后播放器黑屏**

- 根因：`attachTexture`（GL surface 晚于 `setSource` 到达，播放器页正是此顺序）原实现仅当 `mediaPlayer != null` 才调用 `createPlayerIfPossible()` → 播放器永不创建。
- 修法：`attachTexture` 中**总是**调用 `createPlayerIfPossible()`（先释放已有播放器）；`setSource` 同样尝试，两边幂等。两种到达顺序（播放器页 surface 先 / 查看器 source 先）都成立。

### 地图

**13. 百度地图 SDK 初始化收敛为唯一入口**

- 初版在 `GalleryApp.onCreate` 直接 `SDKInitializer.setAgreePrivacy(true) + initialize()`，两个问题：① 在用户看到隐私提示前就代替用户「同意」，合规风险；② `initialize` 一旦完成，`SDKInitializer.isInitialized()` 为 true，之后 `LocationAddressResolver` 里的 `setCoordType(BD09LL)` **永远不会执行**——SDK 退回默认 GCJ-02 却接收 BD09LL 坐标，地图与逆地理编码整体偏移。
- 修法：唯一初始化点 `BaiduMapSdk.ensureInitialized(context)`（幂等；先校验 `PrivacyPrefs.isAgreed`；内部 `setAgreePrivacy` + `setCoordType(BD09LL)` + `initialize`；失败只记日志不抛异常）。调用方：`ViewerActivity.ensureSheetMap()`、`PhotoMapActivity.onCreate()`、`LocationAddressResolver`；媒体权限授予后由 `MainActivity.updatePermissionState()` **预热**（鉴权异步，提前初始化避免首次逆地理编码返回 `PERMISSION_UNFINISHED`）。
- 崩溃记录：`TextureMapView` 在 SDK 未初始化时构造会在 `JNIInitializer$InitOptions` 上抛 `NullPointerException`（详情面板地图卡片默认走到该路径，真机栈：`TextureMapView.<init> → BaiduMap.<init> → BaseMapInner.<init> → JNIInitializer.isUserTest`）。收敛到 `BaiduMapSdk` 后复测通过；查看器在 AK 不可用时隐藏地图卡片而不崩溃。

**14. MIUI 跨应用跳转确认**

- 首次经 scheme 拉起高德等三方应用，系统弹出「相册 想要打开 高德地图，是否允许？」（`com.miui.securitycenter` 的 `ConfirmStartActivity`），点「始终允许」后不再出现。属系统安全行为，应用侧不绕过。

---

## 2026-09-26 首轮真机完整验证（Android 16）

**设备与数据**：Android 16 / SDK 36 真机，arm64-v8a only；媒体 223 条（216 图 + 7 视频，`datetaken` 全部非 NULL）。

**构建/静态数据**：

- `gradlew clean` + `--no-build-cache` + 杀 daemon 后 `:main:assembleDebug` **91/91 任务真实执行 53s**，BUILD SUCCESSFUL；`:main:assembleRelease` SUCCESSFUL，产出 **35.90MB**（当时未签名）。
- `ndk.abiFilters 'arm64-v8a'` 生效后 debug APK **90.53MB → 39.96MB**、release **87.69MB → 35.90MB**（原生库 69.78MB → 18.10MB）。
- `:main:lintDebug` 0 error / **7 warning**；`lintVitalRelease` = No issues found。
- 单元测试 16 全绿（`XmpParserTest` 8 + `CoordConverterTest` 4 + 4 个模块模板）。

**手测清单（全部正常、无崩溃）**：照片 Tab / 相册 Tab / 相册详情 / 查看器 / 沉浸模式 / 上划详情面板 / EXIF / 地图卡片 / 逆地理编码 / 视频播放（控制栏、横屏）/ 动态照片长按播放 / 收藏写回。

**收藏写回链路**：点击收藏弹出系统授权「要允许相册修改这张照片吗？」（`RecoverableSecurityException`），点「允许」后 `is_favorite` 由 0 → 1；再点可复原为 0（同一 URI 授权后不再弹窗），全程无崩溃。

**相册计数**：动态照片 12 / 全部 223 / 相机 195 / 视频 7 / 截屏 11 / 微信 8 / QQ 3 —— 证明 `XMP LIKE` 过滤 BLOB 列在真机可用。

**隐私政策同意页**（`pm clear` 模拟首启）：

- 首启显示同意页（`PrivacyActivity` 为焦点，非 `MainActivity`）；「退出」/返回键都直接退出且**不写入**同意状态，再次启动仍显示同意页；
- 点「用户协议与隐私政策」链接弹出可滚动政策正文；
- 点「同意」写入 `gallery_privacy.xml`（`privacy_agreed=true`）→ 进入系统媒体权限弹窗 → 进入主界面；第二次启动不再显示（`am start` 与桌面图标两种方式均验证）；
- 未同意时直接 `am start MainActivity` 不会初始化百度 SDK（logcat 无 `LBSAuthManager`/`authtoken` 活动），也不崩溃；同意后 SDK 正常初始化。

**本轮顺带改动**：`DateFormats` 的 `SimpleDateFormat` 改为 `ThreadLocal`（进程级单例会被主线程与解码线程并发调用）；`AlbumResolver.addAlbumRow` 显式 `Array<Any?>` 消除 Kotlin 交叉类型警告；`main-ui` 移除未使用的 `viewpager2`（由 `main` 显式声明，避免依赖 material 传递）。

**归档**：本机 `verification-reports/`（`2026-09-26-device-verification.md` + 11 张真机截图；目录不进版本库）。

---

## 2026-09-28 百度地图 SDK 改为 Maven 引入（Android 16 复测）

**背景**：本地集成把 `BaiduLBS_Android.aar` + 16 个 so（4 ABI × 4 文件）放进版本库，共 **75.5MB**，拖慢 clone 且二进制归属复杂。改用 Maven Central（`com.baidu.lbsyun`）后**仓库自有代码仅 456KB**。

**产物一致性（逐字节核对）**：Maven `BaiduMapSDK_Map:8.2.0` + `base:8.2.0` 的 16 个 so 与原 `libs/baidumap/**` 的 SHA-256 **全部一致**；`Map-8.2.0.aar` 的 sha256 `bbdd358d…b690` 与 Maven Central 元数据一致。

**三个 Artifact 缺一不可**（实测编译错误数）：仅 `Map` → 20 处未解析；`Map + Search` → 仍 3 处（`CoordinateConverter`）；`Map + Search + Util` → 0 处。原因：`Map` 只覆盖渲染，`GeoCoder` 在 `Search`，`CoordinateConverter` 在 `Util`。

**曾担忧的风险（已排除）**：Maven 各 Artifact 的 class 总数 1266 vs 本地单体 AAR 1803，**743 个 class 仅本地存在**（安全与鉴权包等），其中 9 个被 Maven 侧字节码引用却未随包发布，理论上可能 `NoClassDefFoundError`。真机实测不成立：地图与逆地理编码正常，logcat 无相关报错。唯一真实但非致命的差异：Maven `Map` 缺「BmSDK」视图类，SDK 初始化时走一次失败的类查找并降级（`W` 级，SDK 内部捕获）：

```
W System.err: java.lang.ClassNotFoundException:
  Didn't find class "com.baidu.platform.comapi.bmsdk.view.BmBaseView" / "BmImageView"
```

之后引擎照常加载，功能不受影响；若日后用到「地图内嵌大图/街景」等 BmSDK 能力需重新评估（见 [backlog](backlog.md)）。

**许可声明**：Maven Central 上 `Map`/`base`/`common` 的 POM 均声明 Apache-2.0，这是**发行方元数据声明**，不等同于与百度签订的《开发者服务条款》；再分发前需自行核对服务条款。`.gitignore` 保留 `/libs/baidumap/` 作回退保险。

**构建与验证数据**：冷编译全量门禁（`:main:assembleDebug :main:assembleRelease :core-data:testDebugUnitTest :common-util:testDebugUnitTest :main:lintDebug`）**327/327 任务真实执行，BUILD SUCCESSFUL（3m27s）**；debug APK 38.67MB / release 35.81MB（与本地 AAR 路线 38.77MB 基本一致）；APK 内 arm64 的 4 个 so 齐全；单元测试 14 全绿（`:core-data` + `:common-util` 两个任务口径；全仓含 `main`/`main-ui` 模板共 16）。

**真机端到端**：照片宫格 → 查看器 → 详情面板：地图卡片瓦片（`百度地图 V20`）、蓝点标记、缩放/比例尺控件按设计隐藏、**逆地理编码返回地址正确**（与 EXIF 原始 GPS 一致，证明 WGS-84→BD09LL 转换与坐标系设置生效）；点击卡片进入 `PhotoMapActivity` 正常；`logcat -b crash` 为空。

---

## 2026-10-01 三连改：动态 ABI / APK 改名 / 首页宫格铺满

### 1. 打包 ABI 改为按连接设备动态决定

**动机**：`ndk.abiFilters 'arm64-v8a'` 硬编码 → arm64 包装不进 x86_64 模拟器（原生库加载失败），而模拟器是日常调试主力。

**实现**（根 `build.gradle` 的 `galleryAbiFilters()` + 辅助闭包）：`adb devices` 只认状态列 `device`（忽略 `offline`/`unauthorized`）→ 多设备时**真机优先于模拟器** → `adb -s <serial> shell getprop ro.product.cpu.abilist` → 按 `arm64-v8a / armeabi-v7a / x86 / x86_64` 白名单归一化去重。adb 路径优先 `-Pgallery.adb`，其次由 `sdk.dir` 推导 `platform-tools/adb[.exe]`，再次 `ANDROID_SDK_ROOT`/`ANDROID_HOME`，最后 PATH。

**失败一律降级不报错**：adb 不存在、`adb devices` 非 0、无设备、设备无 `abilist`、ABI 全不在白名单 —— 五种情况都退回 `arm64-v8a` 并打 `[abi]` 日志。

**覆盖项**：`-Pgallery.abiFilters=a,b`（显式指定）、`=none`（关闭过滤）、`-Pgallery.abiAuto=false`、`-Pgallery.abiDeviceSerial=<serial>`、`-Pgallery.adb=<path>`、`-Pgallery.androidSdk=<path>`。

**configuration cache 安全性**：探测在**配置阶段**执行，结果随 configuration cache 记录，插拔设备**会使缓存失效并重新探测**（这正是必须放配置阶段的原因）；解析结果记忆化在 `rootProject.ext` 上（脚本局部变量不承载状态——Gradle 每次调用闭包都会重新委托，实测会退化成每次调用都探测一遍）；一次配置只起一轮 adb 进程。

**Gradle 9 适配**：最初用 `Project.exec {}`，经 `rootProject.galleryAbiFilters()` 从子项目调用时闭包 delegate 不再是 `Project`（`Could not find method exec()`）；改用官方推荐、对 configuration cache 友好的 `providers.exec {}`。

**验证**（本机 x86_64 模拟器 / Android 16 / SDK 37 / density 480）：

| 场景 | 期望 ABI | 实测 APK 内 `lib/` | APK 体积 |
|---|---|---|---|
| 接入 x86_64 模拟器，无覆盖 | `x86_64` + `arm64-v8a` | 两个 ABI 各 4 个 so | 58.44MB |
| **断开设备**，无覆盖 | `arm64-v8a` | 仅 arm64 4 个 so | **38.67MB**（与改动前同规格） |
| `-Pgallery.abiFilters=arm64-v8a`（设备在线） | 覆盖生效 | 仅 arm64 | 38.67MB |

- **分支覆盖（stub adb，8 种）**：单模拟器、单真机、模拟器+真机（取真机）、`offline`、空列表、`adb devices` 返回 1、设备 ABI 全不在白名单、`abilist` 为空——全部按预期解析或降级；`-Pgallery.abiFilters` / `-Pgallery.abiAuto=false` 两路径经计数器确认**完全不调用 adb**。
- **端到端（x86_64 模拟器）**：`adb install` → 首启隐私页 → 主界面 → 推入带 GPS EXIF 的测试 JPEG 并触发媒体扫描 → 宫格 → 查看器 → 详情面板。关键证据：logcat 出现 `nativeloader: Load .../lib/x86_64/libBaiduMapSDK_map_v8_2_0.so ... ok`、`[BD]buildtime: map-engine libapp_BaiduMapApplib.so`，地图卡片正常渲染（水印 + 蓝点），EXIF 中文标签显示；无崩溃。`ClassNotFoundException: BmBaseView/BmImageView` 在 x86_64 上同样出现且同样被 SDK 内部降级（非本次引入）。
- 未覆盖项见 [backlog](backlog.md)。

**更正记录（2026-10-17）**：本节机制已**整体删除**，ABI 改为 flavor 维度、由构建变体选择（见文末 2026-10-17 条目）。原因：它把「构建目标」绑在「当前插着的设备」上——多设备、无设备（CI）与 Studio 图形流程的结果都不确定，且产物名不带 ABI、分不清包里装的是哪套 so。全部 `-Pgallery.*` 覆盖项随之删除。

### 2. APK 产物改名（`SenkGallery-Debug.apk` / `SenkGallery-Release.apk`）

**需求**：产物名从 AGP 默认的 `main-*.apk` 改为 `SenkGallery-*.apk`。

**最终做法**：用 AGP **公开**的 Variant API 直接改产物名——`VariantOutput.outputFileName` 是 `Property<String>`（源码注释 *"It is safe to modify it once you need custom artifact name"*）：

```groovy
def apkDisplayNames = [ debug: 'SenkGallery-Debug.apk', release: 'SenkGallery-Release.apk' ]
androidComponents { onVariants(selector().all()) { variant ->
    variant.outputs.forEach { it.outputFileName.set(apkDisplayNames[variant.name]) }
} }
```

产物直接是 `outputs/apk/<variant>/SenkGallery-<Variant>.apk`，AGP 把新名贯彻到 `output-metadata.json` 的 `outputFile` 与 `baselineProfiles/*/SenkGallery-Release.dm`；Studio Run/Debug 与 `installDebug`/`installRelease` 照常工作，磁盘上不再有 `main-*.apk`。

**更正记录（保留过程）**：第一版实现走「打包完再复制副本到 `outputs/renamed/`」，理由是「新 API 里 `BuiltArtifact.outputFile` 是只读 `String`，没有公开写法能改文件名」。**这个结论错了**：把「产物收集结构 `BuiltArtifact`（只读）」误当成「变体输出配置 `VariantOutput`（可写）」。经外部提示后实测 `VariantOutput.outputFileName.set(...)` 在 AGP 9.2.1 完全可用，遂改为上述写法并删除复制方案。网上常见的 `(output as VariantOutputImpl).outputFileName` 强转**不需要**——内部类只是对公开属性的 override，三条路径等价。

**踩坑记录（对后续仍有效）**：

1. `variant.artifacts.get(SingleArtifact.APK)` 在 Groovy 脚本里不可用（泛型擦除 + Groovy 派发，报 `Cannot cast java.lang.Class ...`）；要拿 APK 输出目录用约定路径 `layout.buildDirectory.dir("outputs/apk/<variant>")`。
2. `tasks.named("package<Variant>")` 在 `onVariants` 回调里报 `Task not found`（任务尚未注册）；须 `tasks.matching{}.configureEach{}` 延迟绑定。且 `assemble<Variant>` 实际依赖 `package<Variant>`，**不是** `package<Variant>Bundle`。
3. 复制方案下副本若放进 `outputs/apk/<variant>/share/` 会嵌在 `@InputDirectory` 里成为输入 → 每次构建判定过期重跑；必须与输入目录平级。

**ABI 拆分守卫**：固定文件名在 ABI 拆分（一个变体多个 output）时会互相覆盖；已在 `onVariants` 中仅当 `android.splits.abi.isEnable()` 且 `outputs.size() > 1` 时报错（不能对所有多 output 变体报错，否则误伤密度拆分；且 ABI 拆分与 `ndk.abiFilters` 本就互斥，该守卫在当前配置下不可达，属防御性代码）。新增变体时记得在 `apkDisplayNames` 补一行。

**验证**：`clean` + `assembleDebug assembleRelease` 产物名正确、无 `main-*.apk`、`output-metadata.json` 同步；`apksigner verify` release V3.0 签名有效且证书 SHA-1 与本地 release 密钥一致；`installDebug` 与直接 `adb install` 改名后的 release 包均成功；**未配置签名的分支**（临时移走 4 项 `RELEASE_*`）仍产出 `SenkGallery-Release.apk`（内容为未签名包）且 `outputFile` 一致，恢复签名后正常；配置缓存正常复用；门禁 BUILD SUCCESSFUL、单测 16/16、lint 0 error / 7 warning（较基线少 2 条，无新增）；产物名在连续构建与 clean 重建下稳定。

**更正记录（2026-10-17）**：`apkDisplayNames` 变体名查表已被 flavor 感知的通用命名取代（见文末条目）：产物名现为 `SenkGallery-<BuildType>-<ABI>.apk`，不再需要「新增变体时补一行」；改名机制（公开 Variant API、`outputFileName`、ABI 拆分守卫）本身不变。

### 3. 首页改版：照片页宫格铺满 + 滚动渐变标题栏

**需求**：① 宫格缩略图铺满整屏（含系统导航栏区域）；② 静止时标题栏正常显示（不透明白底 + 标题），**第一行位于标题栏下方**；③ 上划到缩略图来到标题栏下方时，标题栏变成**半透明黑色线性渐变遮罩**（上深下透明）并露出缩略图；④ 相册页保持原样。

**最终结构**（`activity_main.xml`）：根 `FrameLayout` → 内层 `FrameLayout`（pager 铺满）→ 覆盖层 `status_bar_bg`（高=状态栏 inset）→ `toolbar_scrim`（高=状态栏+标题栏）→ `toolbar`（`?attr/actionBarSize`，`marginTop` 让开状态栏，**背景透明**）→ `bottom_nav`。**`toolbar_scrim` 与 `toolbar` 的前后顺序于 2026-10-10 修正**（遮罩必须在前，见该条）。

**顶部底色的分层**：标题栏自身透明，**它透出的是依次几层**——页面背景（`fragment_photos` / `fragment_albums`）→ 再往下是宫格 GL surface 的**清屏色**。要让顶部随主题变色，这三层必须一起改（根布局 `gallery_surface_chrome` + `GlThumbnailGridView.setSurfaceBackgroundColor`），只改 toolbar 不够。

**实现要点**：

- `MainActivity.applyOverlayInsets()`：根布局不吃 inset，inset 只分给覆盖层（`status_bar_bg` 高度、`toolbar` 的 `marginTop`/左右、`scrim` 高度、`bottom_nav` 的 `marginBottom`，改 `layoutParams` 后**必须重新赋值**触发 `requestLayout`）。
- 标题栏背景**始终透明**；`applyChrome` / `applyToolbarAppearance` 只切文字/图标颜色与遮罩显隐。
- 滚动切换：`onGridScrolled(scrollY)` 在 **40px 死区**后切换，切页时重置滚动态。
- 渐变遮罩 `ToolbarScrimDrawable`（main-ui，代码绘制 `LinearGradient`，**单段：顶部约 55% 黑 → 全透明**，不用资源 shape，高度依赖设备状态栏），首页与相册详情页共用。
- `AlbumDetailActivity` 同步改版：`FrameLayout` 覆盖层结构；`grid.setTopInset(状态栏 + 标题栏)` 同一套算法；标题/返回键颜色随状态切换（`navigationIcon?.setTint()`）；**无底部胶囊导航**，底部预留只有系统导航栏。
- `GridGeometry` 三个纵向量分清：`topInset`（内容固定下移、不参与滚动，`cellY()` 含它）、`bottomInset`（撑长内容总高）、`bottomPadding`（滚到底时最后一行与屏幕底边的空白，由 `maxScroll` 保证）。`rowsHeight` 不含 `topInset`，`contentHeight` 含。
  正确关系：`maxScroll = rowsHeight + topInset − viewportHeight + bottomPadding`（由 `topInset + rowsHeight − maxScroll = 屏高 − bottomPadding` 推出）。
- 底部预留要「实测值 + 另加 inset」：照片页 = 胶囊占位 72dp（实测卡片 182px + 下边距 52px = 234px）+ 系统导航栏；相册详情页 = 仅系统导航栏。
- 滚动回调链：`GlGridRenderer.onScrollChanged`（GL 线程）→ `GlThumbnailGridView` post 主线程 → `PhotosFragment.onGridScroll` → `MainActivity.onGridScrolled`。

**踩过的坑（真机实测，按发现顺序）**：

1. **`toolbar` 的 `paddingTop` 会把控件撑高**：314? 实测从 208px 变成 360px，标题居中后落到状态栏与内容交界处，看着像被截断。必须用 `marginTop` 让开状态栏，不能动 padding。
2. **`wrap_content` 的 toolbar 会塌缩**成标题文字高度（123px vs 预留的 actionBarSize 208px）；必须显式 `layout_height="?attr/actionBarSize"`。
3. **`getRootWindowInsets()` 在 `onViewCreated` 时为 null**（视图未 attach），inset 全按 0 处理、顶部预留失效；必须 `ViewCompat.setOnApplyWindowInsetsListener` + `requestApplyInsets`。
4. **改 `layoutParams` 不重新赋值不生效**（遮罩高度实测踩到）。
5. **ViewPager2 的 Fragment 是懒创建的**：`setAdapter` 后立刻遍历拿不到照片页，`onGridScroll` 一直是 null、滚动从未生效；需首帧后 `pager.post {}` 补挂并在 `onPageSelected` 兜底。
6. **`GlGridRenderer` 用整除反推可视行会漏一行**（「第一行不显示」的真正根因）：`topInset` 不是 `rowStride` 整数倍时停在顶部会算出 `firstRow = 1`，第 0 行永不绘制，其槽位又被标题栏盖住。**改为逐行用 `cellRect` 的真实 y 与视口求交**。定位方法是先加日志打几何量（`vp/cell/topInset/rows/first/last`）——此前几轮靠调数值猜测都无效，先加日志才是正确第一步。
7. **库资源要用库的 R**：标题栏配色在 `main-ui`，`MainActivity`（`main`）里必须 `import com.senk.gallery.ui.R as UiR`。
8. **渐变遮罩两版都不对，最后靠「降不透明度 + 拉长衰减」解决**：① 单段但标题处已衰减到近乎透明，深色标题被浅色缩略图吞掉；② 顶部 80% 黑太生硬像黑带；最终 55%（`0x8C`）→ 整块线性渐隐。
9. **「顶部像留白」的诊断绕了远路（反面教材）**：曾把现象归因为「顶部最深的 55% 把缩略图压成均匀灰带」，改成「顶部透明 → 状态栏下沿最深」；后续实测确认顶部最深时缩略图同样能正常显示在状态栏区域（`y=2` 取样有照片色差），**顶部最深才是最终观感**，已改回单段。绕远路的原因：**用像素采样代替了看图**——采样到灰色就认为「被压暗」，没先确认按需求该不该压暗。保留此条提醒：遮罩观感以真机截图为准，数值只用来验证「是否与预期一致」。
10. **「回退」要精确到范围**：曾把「遮罩分两段」整体 revert，连静止态的边距/白底判断也被牵连。
11. **验证含渐变的改动，先临时屏蔽渐变**（硬性约定）：把 `START_ALPHA` 改 `0x00` 重建——顶部仍纯白 ⇒ 布局问题（查 `topInset`）；能看到缩略图 ⇒ 布局正确、只是观感。顺序：屏蔽验证布局 → 恢复调观感 → 移除临时代码。辅助判据：同一高度取**多个 x**、取值互不相同才算有内容透出。
12. **「相册」页一度被误伤**：把根布局 inset 整体去掉后相册页内容也顶到状态栏下。**照片页要「铺满」、相册页要「避让」，需求相反**——由 `AlbumsFragment` 自己加 `paddingTop`（状态栏 + 标题栏）还原。
13. **同一套改版要覆盖两处宫格页**：首轮只改了首页，相册详情页仍是旧布局，被指出后补齐；抽公共件 `ToolbarScrimDrawable` 供两页共用，避免参数漂移。
14. **补相册详情页时又把「静止态」做错了一次**：第一版给了「透明标题栏 + 缩略图从 y=0 铺满」的静止态，而照片页既定行为是「不透明白底标题栏 + 第一行在下方」。**改第二处时应逐条对照第一处的已验证行为**。
15. **`bottomInset` 不能用来做「底部留白」**：它会撑长内容，但滚动范围受 `maxScroll` 控制，余量不足一行时最后一行仍贴屏幕底边（实测比目标低 65px）；**`bottomPadding` 才是**正确工具。
16. **`maxScroll` 公式与 `cellY()` 不自洽的教训**：`cellY` 含 `topInset` 而公式没算 → 滚到底时最后一行多溢出 360px（正好一个 `topInset`）。由「`topInset + rowsHeight − maxScroll = 屏高 − bottomPadding`」推出公式后自洽。

**验证（真机 Redmi / Android 16 / 手势导航 / 1280×2772）**：

- 冷启动静止：`y=10` 为 `255,255,255`；标题 bounds `[52,207][196,304]`（完整落在标题栏内）；首行缩略图从 `y≈360` 开始（`GLDBG` 显示 `topInset=360 rows=50 count=200`）。
- 上划后：遮罩自顶部最深向下递减（实测 `y=120:162 → y=152:174 → y=320:240`）；`y=2` 处 `x200/x640/x1100` 取值互不相同（缩略图已到状态栏区域）。
- 相册页：顶部全 `255`（白底标题栏，行为不变）。
- 相册详情页：静止 `y=0..355` 全 `255`、标题区最暗像素 `min=33`（深色标题可见）、首行 `y≈400`；上划 `y=2` 非白、标题/返回键转白。
- 滚到底：照片页 `lastRowBottom=2486`（= 2772 − 286：胶囊 234 + 系统导航栏 52）、相册详情页 `2720`（= 2772 − 52），实测留白正确。
- 深色模式（`cmd uimode night yes`）：两页 `y=2..355` 整条 `(28,27,31)`，上划缩略图正常透出。
- 门禁：BUILD SUCCESSFUL、单测 16/16、lint 0 error / 7 warning（与基线一致，无新增）。

---

## 2026-10-06 颜色与主题规范化（全项目）

**需求**：① XML 统一用 style 设色，不在控件上写颜色；② 每个颜色都有浅色 + 深色两份；③ Kotlin/Java 取色一律走主题工具类。

**改前审计基线**（`276edbc`）：颜色定义 16 个、**缺 night 版本 15 个**（`main` 模块 9 色**全部**没有 night，`main/values-night/` 连 `colors.xml` 都不存在）；XML 硬编码字面量 **97 处**、`@android:color/*` 28 处、`@color/` 直接引用 54 处（其中 48 处指向无 night 的颜色）；KT/JAVA 取色设色 **42 处**；`?attr/color*` 使用 0 处；style 只有 4 个。

**做了什么**：

- 重写色板为语义命名 `gallery_<类别>_<用途>`：main-ui 23 色 + main 4 色 + 2 个 ColorStateList，**全部成对**；
- 新增 `main-ui/.../ui/theme/ThemeUtils.kt` 作为**代码取色唯一入口**（含 `isNightMode` 与 `applySystemBarAppearance`）；
- 新增两模块的 `values/styles.xml`，把颜色从布局搬进 style；
- `values-night/themes.xml` 父类 `Theme.Material3.Light` → **`Theme.Material3.Dark`**；
- 新增 `scripts/check-color-pairs.py` 做配对与悬空引用校验。

**踩过的坑**：

1. **点号样式名缺中间命名空间**：`Widget.Gallery.Toolbar` 隐含继承 `Widget.Gallery`，而框架没有 `Widget`，AAPT 报 `resource style/Widget not found`。用 `parent=""` 显式补齐 `Widget.Gallery` / `TextAppearance.Gallery` / `ShapeAppearance.Gallery`。
2. **同一元素不能有两个 `style=`**：批量替换颜色时与 `?attr/borderlessButtonStyle` 占位冲突，XML 解析失败（`AttributeNotUnique`）；颜色要并进同一个 style 或用 `app:tint` 之类属性。
3. **改名必须一次收尾**：`gallery_chrome_surface` 改名 `gallery_surface_chrome` 后漏掉 4 处引用，工作区一度不可编译；现已由脚本的「悬空引用」检查兜住。
4. **「深色下标题看不见」是真缺陷**：静止态文字取 `gallery_text_primary`（`#DE000000`，原无 night），深色底 `#1C1B1F` → 近黑压近黑。**底色有了 night、前景色没有**，是「必须成对」最典型的受害者。
5. **同一个占位色写了三遍**：`0xFFEEEEEE` 出现在 `GlImagePagerRenderer`、`GlGridRenderer`（写成 `Color.rgb(238,238,238)`）、`ImageViewThumbLoader`；已收进色板并由宿主注入。
6. **不要把「透明工具条」当通用做法**：查看器、地图页的工具栏与查看器底部栏原本不透明，被误设为透明后会透出下面 GL 画面。拆出 `Widget.Gallery.Toolbar.Surface`，并写明判据：**这页的内容会不会画到标题栏下面？会 → 透明；不会 → 不透明。**

**验证（真机 Redmi / Android 16 / 1280×2772）**：

- `scripts/check-color-pairs.py`：**29 个颜色全部成对、无悬空引用**；
- 浅色：照片页/相册页顶部 `y=2/120/300` 全 `255`；隐私首启页背景 `255`；
- 深色（`cmd uimode night yes`）：两页顶部全 `(28,27,31)`；相册页标题、分组标题、相册名/数量、胶囊导航全部可读（截图确认，无白块）；
- 门禁：BUILD SUCCESSFUL、单测 16/16、lint **0 error / 5 warning**（由 7 降为 5，样式化顺带消掉 2 条）。

---

## 2026-10-10 标题栏文字改为绘制在渐变遮罩之上（照片页 / 相册详情页）

**现象**：上划进入渐变遮罩态后，标题栏文字与背景**颜色相同、分不清**（照片页的「相册」、相册详情页的「全部」与返回键；下方是亮色缩略图时最明显）。

**根因（是 z-order，不是配色）**：两页的遮罩 View 在 `FrameLayout` 里**声明在 `toolbar` 之后**，因此绘制在标题文字**之上**。数值上正好解释「同色」：标题是白字（255），遮罩顶部约 55% 黑，标题条处最大亮度被压到 `255 × (1 − α(y))`——真机实测**标题框内最大值 226**（y≈207）、**同 y 背景区最大值 233**（y≈304），两者被同一层渐变乘成**同一个上限**；白底 + 白字时更精确相等（同为 115）。所以不是「对比度偏低」，而是**逐像素同色**——加深遮罩、改文字颜色、加文字阴影都治不了本。

**修法**：把遮罩声明挪到 `toolbar` **之前**（`activity_main.xml`、`activity_album_detail.xml` 两处），标题与返回键即绘制在渐变之上；同时修正两处已失效的注释（曾引用不存在的 `bg_toolbar_scrim` 与 `applyChromeForPage()`）。

**判定依据（改动前必读）**：`Widget.Gallery.Toolbar` 里的 `elevation` 是 **Material 属性**（给 AppBarLayout 读），**不是** `android:elevation`；继承链也不设 background/elevation ⇒ `toolbar` 与遮罩的 View elevation **同为 0**，`FrameLayout` **完全按声明顺序绘制**。（`bottom_nav` 的 `cardElevation 10dp` 仍在遮罩之上，未受影响。）

**踩过的坑**：

1. **「标题栏背景透明」≠「标题在遮罩之上」**：透明的是背景，文字仍受声明顺序支配。这类缺陷在 `colors.xml` / `styles.xml` 里查不出来，必须看布局子 View 顺序。
2. **验证判据必须能区分「文字」与「透出的内容」**：修复前标题框内**纯白像素 = 0**（最大值与同 y 背景区一致）；修复后同一框内 **2894** 个纯白字形像素（最大值 255），背景区仍是 **0**。只看最大值/均值会被亮色缩略图骗过（内容本身也能到 233）。
3. **截图不能写 `/sdcard`**：`screencap -p /sdcard/…` 会让 MediaStore 变化 → 照片页 `ContentObserver` → `loadPage(reset=true)` → `scrollToTop()`，**每截一张图就把宫格弹回顶部**（实测滑动后 2s 与滑动前逐像素差 0.00，一度被误判为「应用自己回弹」）。截图与 `uiautomator dump` 一律走 `/data/local/tmp`。
4. **`toolbar_scrim` 不出现在 `uiautomator dump` 里**（纯 View、无 contentDescription，被无障碍树过滤），不能用 dump 判断是否已上划；改用「与静止截图对比标题条亮度」。
5. **`monkey` 只把已有任务带到前台**：先 `am force-stop` 再拉起，否则会抓到上次遗留的查看器画面。

**验证（真机 / Android 16 / 手势导航 / 1280×2772）**：

- 上划态（浅色）：照片页标题框 max 255、纯白像素 **2894**（20.72%），同 y 背景 max 233、纯白 0 → PASS；相册详情页纯白 **2426**（17.37%）→ PASS；
- 上划态（深色）：照片页纯白 2454、相册详情页 2263，背景均 0 → PASS；
- 静止态无回归（浅色/深色 × 两页）：标题条主题底色占比 **98.2%–98.4%**，首行缩略图起始 **y=360**，与改前逐项一致；
- 「相册」Tab 上划后标题条白色占比 98.4%（不出现遮罩，行为未变）；
- 门禁：`:main:assembleDebug` BUILD SUCCESSFUL；单测 16/16；lint 0 error / 5 warning（与基线一致）；`check-color-pairs.py` 29 色全部成对；
- 本轮证据与工具（本机 `verification-reports/`）：`capture.sh`（可复现截图流程）、`analyze_title.py`（纯白字形像素计数）、`check_static.py`（静止态回归判据）及 before/after/dark 三组截图。

---

## 2026-10-17 ABI 选择改为构建变体（删除动态探测）

**背景**：2026-10-01 起 ABI 由「当前连接的设备」在配置阶段动态探测（根 `build.gradle` 的 `galleryAbiFilters()` + 6 个 `-Pgallery.*` 覆盖项，见该条目及其更正记录）。它把构建目标绑在设备连接状态上：多设备/无设备/Studio 图形流程结果不确定，且产物名不带 ABI。改为把 ABI 做成 flavor 维度，由**构建变体**显式选择，产物名带上 ABI。

**实现**（`main/build.gradle`；根 `build.gradle` 的动态探测模块整体删除）：

- `flavorDimensions.add('abi')` + `productFlavors`；flavor 名 -> `ndk.abiFilters` 的单一事实来源是顶部 `abiFlavorFilters` 映射：

| flavor | ABIs | debug 实测 | release 实测 |
|---|---|---|---|
| `arm64` | `arm64-v8a` | 38.69MB | 35.94MB |
| `armv7` | `armeabi-v7a` | 33.13MB | 30.38MB |
| `x86` | `x86` | 40.01MB | 37.25MB |
| `x86_64` | `x86_64` | 40.32MB | 37.57MB |
| `universal` | 不过滤（4 个全打包） | 90.49MB | 87.74MB |

- 共 10 个变体，变体名 = `<flavor><BuildType>`（`arm64Debug` … `universalRelease`）；聚合任务 `assembleDebug` / `assembleRelease` 构建全部 5 个 flavor；
- 产物改名规则改为 `SenkGallery-<BuildType>-<ABI>.apk`（如 `SenkGallery-Debug-x86_64.apk`、`SenkGallery-Release-universal.apk`），路径 `outputs/apk/<flavor>/<buildType>/`；baseline profile `.dm` 与 `output-metadata.json` 自动跟随；
- `-Pgallery.abiFilters / .abiAuto / .adb / .abiDeviceSerial / .androidSdk` 与 `gallerySdkDir / galleryAdb / galleryExec / galleryDetectDeviceAbis` 全部删除。

**Gradle/AGP 适配（对后续有效）**：

1. AGP 9 公开 DSL 里 `flavorDimensions` 是 `MutableList`，用 `.add('abi')`；`ProductFlavor.dimension` 是属性，用 `dimension = 'abi'` 赋值（方法调用写法不可靠）；
2. `ndk { abiFilters.addAll(...) }` 可正常用于 Groovy：与既有的 `compileSdk { }` 一样走「属性 + Kotlin 函数类型参数」的 DSL 调用；
3. `variant.productFlavors` 是 `List<Pair<dimension, flavorName>>`（`ComponentIdentity` 提供），改名逻辑据此取 flavor 名，不再依赖变体名查表；
4. flavor 名 `x86_64` 带下划线**合法**，变体/任务名原样保留（`assembleX86_64Debug`、`installX86_64Debug`）；
5. 容器元素创建用惰性 `register(name) { ... }`、不用 `create(...)`：`create` 在新版 Gradle API 的检查中标记 `@Deprecated`；实测 AGP 枚举变体时会把惰性注册的 flavor 全部实例化（10 变体、ABI 过滤、产物改名、baseline profile 均正常）。

**验证**（本机 Windows 命令行 / `--offline`；`clean` 后实测）：

- 10 个变体全部构建成功（`assembleDebug` + `assembleRelease`）；逐 APK 核对产物名、`outputs/apk/<flavor>/<buildType>/` 路径与 `lib/` 内容：单 ABI flavor 各含对应 ABI 的 4 个 so，`universal` 含 4 ABI × 4 = 16 个 so；体积见上表；
- `output-metadata.json` 的 `outputFile` 与 `baselineProfiles/*/SenkGallery-Release-<ABI>.dm` 同步改名；
- 配置缓存复用正常（`Reusing configuration cache`，91 tasks up-to-date）；
- 门禁：`:main:lintArm64Debug` 0 error / 5 warning（与基线一致）；`:core-data:testDebugUnitTest :common-util:testDebugUnitTest` 全绿；
- **未做**：安装验证（改动时无设备/模拟器连接）、Studio Build Variants 图形流程复验；见 [backlog](backlog.md)。

---

## 2026-10-19 宫格改 View + 多选/选图/自建相册/外部调用

**背景**：产品需求要求「宫格每格用 View 以适配无障碍」、新增多选模式、选图页（单选/多选/分类选）、自建相册与「添加到」、外部调用（选图/大图）。原架构中宫格是 `GLSurfaceView` 自绘：`uiautomator` 看不到格子、TalkBack 无法逐格聚焦；查看器/视频两处 GL 保持不变。模块上新增 `external-api`（纯契约 Android library），其余在原有 `main → main-ui → core-data` 内按包拆分（`ui/grid`、`ui/selection`、`ui/picker`、`ui/addto`）。

**做了什么**：

- **宫格 View 化**：`MediaGridView`（RecyclerView 子类）+ `MediaGridAdapter` + `item_media_cell.xml` + `GridCellLayout`（`onMeasure` 强制正方形）；缩略图 `ImageViewThumbLoader` 加 LRU Bitmap 缓存与 tag 防复用；视频时长/动态照片角标/选择框都是普通 View；删除 `GlThumbnailGridView` / `GlGridRenderer` / `GridGeometry` / grid 用 `ThumbnailLoader`。铺满式布局改为 `RecyclerView padding + clipToPadding=false`。照片页/相册详情页/选图页共用 `GridPageController`（分页 + ContentObserver 回顶 + 提交列表）与缩略图链路。
- **多选**：`SelectionState`（只存 id、保留点选顺序、maxCount、监听器）为与 View 无关的状态机；`SelectionActionBar`/`SelectionActions` 提供分享/收藏/添加到/删除；照片页与相册详情页共用。标题栏「多选」/全选、关闭、返回键先退多选、隐藏胶囊导航。
- **选图页** `ImagePickerActivity`：Toolbar + TabLayout（照片/相册）+ 共享宫格；相册 tab 复用 `AlbumListAdapter`，点相册进入内容二级视图；单选/多选/分类选；结果回传原始 URI + id。
- **自建相册**：设计为**应用内逻辑集合**（`CustomAlbumStore`，SharedPreferences + 版本化 JSON，线程安全），不复制媒体文件；相册页新增「我的相册」分区（新建/删除）；`AddToAlbumActivity` 支持逻辑加入自建相册、物理复制到相机/文件夹相册（`MediaWriter`，`IS_PENDING` + 64KB 流复制 + 重名去重 + 取消清理）。
- **外部调用**：`external-api` 定义 action/extras；`main.ExternalEntryActivity`（唯一 exported 入口，透明窗口）校验隐私/权限后路由选图页/查看器；选图结果转成 `ExternalMediaProvider` 的代理 URI 并对调用方逐个临时授权；`ViewerActivity` 增加外部大图模式（合成负 id `MediaItem`，不查本库）。`src/debug` 增加 `ExternalClientDebugActivity` 测试壳（release 不含）。
- **相册页标题栏**：给「相册」页 toolbar 铺一层不透明 `gallery_surface_chrome`（照片页仍透明以透出渐变/宫格），修复上划时列表内容从透明标题栏下透出的问题。

**真机验证中发现并修复的坑（后续排查先读）**：

1. **外部 VIEW_IMAGE 的 intent-filter 只写 scheme 不匹配**：带 `content://` data 的隐式 Intent 在真机上 `ActivityNotFoundException`（`ActivityStarterImpl: aInfo is null`），但 `pm resolve-activity` 却能解析。根因是 data 匹配还要求 `host` 与（content URI 可推断出的）MIME 类型匹配；`scheme`-only 的 filter 对带 authority 的 content URI 不成立。修法：`VIEW_IMAGE` 用独立 filter 并声明 `scheme=content + host="*" + mimeType="*/*"`（外加 file scheme）；`PICK_IMAGE` 没有 data，必须留在**不带 data** 的另一个 filter 里。**不要合并这两个 filter。**
2. **`MediaStore.createTrashRequest` / `createFavoriteRequest` 只接受 MediaStore 真实 URI**：传本应用 Provider URI（`content://com.senk.gallery.data.provider/media/{id}`）抛 `IllegalArgumentException: All requested items must be referenced by specific ID`。修法：批量删除/收藏授权请求改用 `MediaItem.uri`（`content://media/external/images|video/media/{id}`）；收藏的普通写回仍走 Provider。
3. **ViewPager2 切页后照片页回调丢失**：从相册页切回照片页，`onPageSelected` 触发时 Fragment 视图可能尚未重建，`supportFragmentManager.fragments` 里拿不到目标实例，导致上划宫格标题栏不再切换到渐变遮罩（真机复现）。修法：`registerFragmentLifecycleCallbacks` 在 `onFragmentViewCreated`/`onFragmentResumed` 时绑定 `onGridScroll` / `onSelectionStateChanged`，再保留 `onPageSelected` 与首帧 `post` 兜底。
4. **新增页面必须处理 system bars insets**：targetSdk 36 强制 edge-to-edge，「添加到」页最初没加 `setOnApplyWindowInsetsListener`，标题栏直接画在状态栏下面。修法：根布局 padding = `Type.systemBars()`。
5. **外部选图代理 URI 读取自测**：app 内测试壳验证 `query` 元数据 + `openInputStream` 读 64KB 成功（name/mime/size 正确），多选 2 张均通过；VIEW_IMAGE 隐式启动查看器成功。
6. **切页返回后标题栏与宫格滚动状态不一致（交付后用户反馈，已修复）**：照片页上划到渐变遮罩态 → 切到相册页 → 再切回照片页，标题变回黑字、渐变遮罩消失、状态栏不再是透明背景；而宫格（RecyclerView）仍保持原来滚动位置。根因：`MainActivity.applyChrome` 在切页时把 `gridScrolledPast` 重置为 false（旧假设是「切页会回顶」），但 ViewPager2 会保留 Fragment 与 RecyclerView 的滚动位置，切回来时也不会产生滚动事件，宿主缓存的「是否已上划」与实际永远不符。修法：`MediaGridView.currentScrollY()` 改为公开 API；`PhotosFragment.syncGridScrollState()` 用真实滚动位置回调宿主；MainActivity 在 `onPageSelected`（回到照片页）与 `onFragmentResumed` 时主动 sync 一次，标题栏三态即与实际位置一致（顶部返回＝静止态，滚动位置返回＝上划态）。真机复测：上划→切页→返回＝白字+遮罩+状态栏透出；顶部→切页→返回＝黑字+无遮罩+不透明状态栏；查看器返回同样正确。

**验证（真机 / Android 16 / 1280×2772）**：

- 构建：`:main:assembleArm64Debug` / `:main:assembleArm64Release` BUILD SUCCESSFUL；`:main-ui:testDebugUnitTest`（新增 `SelectionStateTest` 7 例）+ core-data/common-util 单测全绿（共 23）；lint 0 error / 3 warning（均为历史遗留）；`check-color-pairs.py` 29 色成对；release APK 已确认不含 debug 测试壳（`ExternalClientDebugActivity` 0 处），外部入口正常打包；
- 照片页/相册详情页：View 宫格渲染、滚动、标题栏渐变、点击进查看器；多选进入/勾选/全选/退出、动作栏、分享/收藏/添加到/删除；
- 选图页：外部 PICK_IMAGE 进入，单选取图回传 1 张、多选 2 张回传并读出代理 URI；相册 tab 分类进出正常；
- 自建相册：新建后立即加入 1 张，相册页「我的相册」显示；长按删除相册（照片保留）；复制 1 张到 `Pictures/douyin/comment/` 成功，删除该复制文件后恢复；
- 深色模式抽查：照片页/多选/相册页/选图页/添加到底色与文字正常（截图见本机 `verification-reports/`）；
- 无障碍：`uiautomator dump` 中每格含 `content-desc`（照片/视频+时间+选中态），多选态 `checkable=true`、选中格 `checked=true`；
- 崩溃：`adb logcat -d -b crash` 无 `com.senk.gallery`。

---

## 2026-10-19 收藏改为应用内自建库（不再修改系统媒体库）

**背景（用户反馈）**：多选模式下点「收藏」提示「收藏失败」。原实现把 `is_favorite` 写回系统媒体库：Android 12+ 需要用户逐次通过系统弹窗授权（`RecoverableSecurityException` + `MediaStore.createFavoriteRequest`），批量收藏时体验差，部分 ROM/媒体库状态下会直接失败；且本应用此前已把「删除」改为系统授权路径，收藏是最后一个依赖系统写权限的动作。产品决定：**收藏改用自建库，不再修改媒体库**。

**实现**：

- 新增 `core-data/album/FavoriteStore`（SharedPreferences `gallery_favorites` + 版本化 JSON）：只保存媒体 id，应用私有、不复制文件；单锁 + 内存缓存；坏 JSON 回退空集合。
- `GalleryProvider`：
  - 查询：每次媒体查询取一次 `FavoriteStore.ids()` 快照，经 `MediaStoreFetcher.readItem(cursor, favoriteIds)` **覆盖** `is_favorite` 列（覆盖点只有这一处，`/media`、`/media/{id}`、各相册内容查询统一生效）。
  - 写入：`update(media/{id}, is_favorite)` 写 `FavoriteStore`（不再 `resolver.update(MediaStore…IS_FAVORITE)`），变化时 `notifyChange`。
- `AlbumResolver`：「收藏」常用相册的计数/封面/内容改由 `FavoriteStore` 计算（收藏内容按拍摄时间倒序分页；id 数量 ≤900 直接 `_id IN` 查询，超出则全量取回内存分页）；其它相册内容查询把 `favoriteIds` 透传给 `MediaStoreFetcher` 以正确显示爱心状态。
- UI：`SelectionActions.favorite` 改为逐条 `update` 本地 Provider（无系统授权回调）；`ViewerActivity` 删除 `RecoverableSecurityException`/`REQUEST_FAVORITE`/`onActivityResult` 授权链路，直接写本地；照片页/相册详情页移除收藏授权 `ActivityResultLauncher`。
- 文档：data-layer 新增 §6.2、ui-guide 12.4、architecture/backlog/verification 同步；「收藏不同步系统媒体库、旧系统收藏标记不导入」列入 backlog「明确不做」。

**真机验证（Redmi / Android 16）**：

- 多选 1 张 → 收藏：无系统授权弹窗，Toast「已收藏 1 项」，自动退出多选；相册页出现「收藏 1 项」→ 打开只有该张；查看器爱心为实心 → 点按取消收藏（同样无弹窗）→ 返回相册页「收藏」相册消失；
- 收藏状态由 Provider 覆盖后，照片页/相册页/查看器三处一致；
- 崩溃：`adb logcat -d -b crash` 无记录；门禁：构建 + 单测 23/23 + lint 0 error/3 warning + 颜色校验通过。

**遗留（有意/已记录）**：收藏仅应用内可见（系统相册不显示）；旧版本写入 MediaStore 的收藏标记不做迁移；收藏库随应用数据清除而丢失（见 [backlog](backlog.md)）。

---

## 2026-10-19 收藏存储由 SharedPreferences 改为 SQLite

**背景（用户要求）**：上一条把收藏改成了应用内自建库，但存储用的是 SharedPreferences + JSON；用户明确要求「收藏使用 sqlite 存储」，并明确**不需要兼容旧数据**（开发期换方案）。自建相册（`CustomAlbumStore`）保持 SharedPreferences 不变，**本次只改收藏**。

**实现**：

- 新增 `core-data/db/FavoriteDb`（`SQLiteOpenHelper`）：数据库 `gallery_favorites.db`，表 `favorites(media_id INTEGER PRIMARY KEY, created_at INTEGER)`；`onCreate` 只建表，`onUpgrade` 仅日志（v1 初始版本，后续只允许 ALTER，不 DROP）。
- `FavoriteStore` 对外 API 完全不变（`ids/isFavorite/count/setFavorite`），底层改为 SQLite：
  - 查询：`ORDER BY created_at ASC, media_id ASC` 保证稳定顺序；`isFavorite`/`count` 用 `COUNT(*)`；
  - 写入：`INSERT OR IGNORE`（已收藏时返回 false，不重复刷新）/ `DELETE`；批量写入使用单事务。
  - 进程内单例 + SQLite 自身并发串行化，去掉原先的内存缓存与 JSON 解析。
- **不做旧数据兼容**：不读取/不迁移旧 SharedPreferences；旧版本收藏数据直接丢弃。
- 文档：data-layer §6.2 更新为 SQLite schema/不兼容说明，architecture/ui-guide/verification 同步。

**真机验证（Redmi / Android 16）**：

- 收藏 1 张 → 再收藏 1 张 → 重启进程（`am force-stop` + 重新拉起）后「收藏」仍为 2 项（SQLite 持久化）；
- `run-as` 导出数据库检查：表结构 `favorites(media_id INTEGER PRIMARY KEY NOT NULL, created_at INTEGER NOT NULL)`，行为 `[(1000011473, …), (1000011511, …)]`；
- 自建相册 `sqlite_migration`（SharedPreferences 存储）仍正常显示 1 项，确认未受影响；
- 清理测试数据后 `favorites` 表为空、「收藏」相册隐藏；无崩溃；门禁构建/单测/lint/颜色校验通过。

---

## 2026-10-19 相册页新建相册后跳转选图（选择照片和视频）

**背景（用户反馈）**：相册页「新建相册」创建成功后只回到相册列表，用户还要再走「多选 → 添加到」才能放照片；期望创建后直接进入选图页挑照片/视频。

**实现**：

- `AlbumsFragment` 增加 `registerForActivityResult(StartActivityForResult)`：名称对话框创建成功后构造新相册的 `AlbumInfo`（`bucketId` = 自建相册 UUID），立即启动 `ImagePickerActivity`（多选、`MAX_COUNT_UNLIMITED`、标题「选择照片和视频」）。
- 选图结果：读 `ImagePickerActivity.EXTRA_SELECTED_IDS`（所选媒体 id）+ `GalleryExternal.EXTRA_SELECTED_URIS`（首项作封面），`CustomAlbumStore.addItems` 加入新相册 → `notifyChange` → 刷新列表 → Toast「已添加 N 项到相册」→ 直接打开 `AlbumDetailActivity` 让用户看到结果。
- 取消选图：保留刚创建的空相册并刷新列表（可之后再加/长按删除）。
- `ImagePickerActivity` 新增内部常量 `MAX_COUNT_UNLIMITED = Int.MAX_VALUE`（外部调用契约不变：≤0 仍表示默认 9）；选图页本身同时展示图片与视频，相册 tab 也可按分类选。
- 文档：ui-guide §7（新建相册流程）/§9（内部调用方式）、verification 手测项、README 功能概览。

**真机验证（Redmi / Android 16）**：

- 相册页「新建相册」输入 `pick_test_album` → 自动打开选图页（标题「选择照片和视频」、底部「已选择 0 项」）；
- 经「相册 tab → 视频」选 1 个视频、切「照片 tab」选 1 张图片（跨 tab 选择保留）→ 完成：进入 `AlbumDetailActivity`（标题 pick_test_album，2 格），相册页计数 2；`gallery_custom_albums` 记录 `item_ids=[videoId, imageId]`；
- 再新建 `pick_cancel_album` → 选图页直接返回（取消）：回到相册页，该相册显示「0 项」；
- 清理测试相册后列表恢复、无崩溃；门禁构建/单测/lint/颜色校验通过。

---

## 2026-10-19 新增「最近删除」页（回收站）

**背景**：`MediaSet.TYPE_RECENTLY_DELETED` 早已预留但 UI 入口隐藏（见 backlog）。本次补齐：相册页入口、回收站宫格、恢复 / 彻底删除 / 清空。

**实现**：

- 数据层：
  - `MediaStoreFetcher` 新增 `TRASH_SELECTION`（`media_type IN (image,video)` AND `is_trashed=1` AND `is_pending=0`）与 `queryArgs(trashedOnly)` —— **仅 SQL 条件不够**：MediaProvider 默认过滤 trashed，查询 Bundle 必须带 `MediaStore.QUERY_ARG_MATCH_TRASHED = MediaStore.MATCH_ONLY`；`count/latestItem/queryItems/queryItemsCursor` 增加 `trashedOnly` 参数。
  - `AlbumResolver.COMMON_SPECS` 追加 `recently_deleted`（名称「最近删除」，空回收站自动隐藏）；相册内容查询的 else 分支按 type 传 `trashedOnly`。
  - **坑**：`albumOf(TYPE_RECENTLY_DELETED)` 原先落到 `AllItemAlbum`（albumType 默认 `all`），导致相册页点击「最近删除」被路由进普通相册详情并显示全部媒体；修法 `else -> AllItemAlbum().apply { albumType = type }`。
- UI：新增 `RecentlyDeletedActivity` + `activity_recently_deleted.xml`：不透明标题栏 + `MediaGridView` + `GridPageController` + 多选动作栏（恢复 / 彻底删除）；标题栏代码建菜单（多选/全选/清空）；恢复 = `createTrashRequest(uris, false)`、彻底删除 = `createDeleteRequest(uris)`、清空 = 二次确认后 `createDeleteRequest(全部)`；三者都由系统弹确认框。
- 相册页：`AlbumListAdapter.onAlbumClick` 对 `TYPE_RECENTLY_DELETED` 路由到新页（不走 `AlbumDetailActivity`）。
- 选图页：相册 tab 过滤「最近删除」（回收站不是选图来源）。
- 新增图标 `ic_restore` / `ic_delete_forever`（THIRD_PARTY_NOTICES 27→29）。

**真机验证（Redmi / Android 16）**：

- 复制 1 张照片到文件夹相册 → 从照片页「删除」→ 系统「移到最近删除」允许：相册页「常用」出现「最近删除 3 项」（含历史遗留项）；
- 打开最近删除页：3 格缩略图正常显示；进入多选 → 全选（已选择 3 项）→ 「恢复」→ 系统弹「要允许相册将 3 张照片从回收站中移除吗？」→ 允许：页面清空（显示「最近删除是空的」）、返回相册页入口消失、媒体计数恢复；
- 再复制 1 张并删除：最近删除 1 项 → 彻底删除 → 系统「要允许相册删除这 1 张照片吗？」允许 → 页面空、入口隐藏；
- 再复制 1 张并删除：溢出菜单「清空」→ 二次确认（「确定彻底删除「最近删除」中的 1 项吗？此操作不可恢复。」）→ 系统删除确认允许 → 页面空、入口隐藏；
- 全程无崩溃；门禁：构建通过、单测 23/23、lint 0 error/3 warning、颜色校验 29 色成对。

**已知限制**：系统 30 天自动清理由 MediaStore 负责、未等待验证；大量条目分页性能未压测；查看器里对回收站条目仍显示收藏/详情入口（可正常浏览，收藏写应用内库，不修改媒体库）。

---

## 2026-10-19 最近删除入口移至相册页底部 + 收藏库增加删除标记

**背景（用户反馈）**：

1. 「最近删除」入口应放在相册页**最底部、更多相册之后**，且**不显示封面**（之前混在「常用」分组里是带封面的宫格卡）。
2. 收藏一张照片再删除：收藏相册封面变灰仍显示，点进去空白——收藏行没感知媒体已删除，需要给收藏数据库加**删除标记字段**。

**实现**：

- 最近删除入口位置：
  - `AlbumResolver` 把 `recently_deleted` 从 `COMMON_SPECS` 移出，改为独立 `TRASH_SPEC`；
    `GalleryContract` 新增 `CATEGORY_RECENTLY_DELETED`，`queryAlbums` 单独返回 0/1 行
    （`cover_uri = null`，不查封面），`commonSpec(TYPE_RECENTLY_DELETED)` 仍供内容查询使用。
  - `AlbumListAdapter` 新增 `Row.Trash(count)` + `item_album_trash.xml`：图标 + 名称 + 条数、
    **无封面**；`AlbumsFragment` 在「更多」行之后追加该入口，点击进 `RecentlyDeletedActivity`。
- 收藏删除标记：
  - `FavoriteDb` schema v2：`favorites` 新增 `is_trashed INTEGER NOT NULL DEFAULT 0`，
    `onUpgrade` 用 `ALTER TABLE ADD COLUMN` 保留既有收藏；v1 设备真机升级验证通过。
  - `FavoriteStore`：`ids()/count()/isFavorite()` 只统计 `is_trashed = 0`；新增
    `trashedIds() / markTrashed(ids, trashed) / removeIds(ids)`；重新收藏已标记行时清除标记。
  - 标记时机：本应用删除授权通过（`SelectionActions.onTrashConsentResult` → `markTrashed(true)`）；
    最近删除恢复 → `markTrashed(false)`；彻底删除/清空 → `removeIds`；
    其它应用/系统删除 → `AlbumResolver.reconcileFavoriteFlags`（相册页刷新时对比媒体可见性校正）。
  - 效果：收藏媒体全部删除后「收藏」相册直接隐藏（不再灰封面）；恢复后收藏相册/计数自动回来。
- 文档同步：ui-guide §7/§9（入口位置与无封面）、data-layer §5.1 注记/§5.4/§6.2（v2 schema 与标记语义）、
  verification、backlog、README。

**真机验证（Redmi / Android 16）**：

- v1→v2 升级：安装新 APK 后 `pragma table_info(favorites)` 出现 `is_trashed` 列，旧收藏行保留；
- 入口：复制照片→删除后，相册页滚动到底部，在「更多」（微信/QQ/comment）之后出现
  「最近删除 2 项」行（图标 + 名称 + 条数，无封面），位置/形态与要求一致；
- 收藏删除场景：收藏 2 张 → 从「收藏」相册多选删除（系统移到最近删除）→ 相册页「收藏」消失
  （无灰封面）；`favorites` 两行 `is_trashed = 1`；删除后相册详情显示空态；
- 恢复：最近删除页全选恢复（系统允许）→ 返回相册页「收藏 2 项」重新出现、DB 标记回 0；
- 彻底删除：再次删除其中 1 张后从最近删除「彻底删除」→ DB 该行被移除，收藏相册计数变 1；
- 外部删除校正：收藏 1 张后 `adb shell content delete` 模拟其它应用删除 → 相册页刷新后
  「收藏」自动隐藏、DB 行 `is_trashed = 1`；
- 清理：取消剩余收藏后 DB 为空、回收站为空、媒体计数回到测试前（249/220/7/12/12）；
  全程无崩溃。

---

## 2026-10-20 自建相册详情页标题栏「添加」（选图页预选已有成员）

**背景（用户要求）**：自建相册应在标题栏有「添加」按钮，点击跳转选图页；**跳转过去要自动勾选已经添加到这个相册的图**。

**实现**：

- 选图页（`ImagePickerActivity`）：
  - 新增内部 `INTENT` extra `EXTRA_PRESELECTED_ALBUM_URI` 与 `intent(..., preselectedAlbumUri)`：
    打开时按该相册 URI 一次取回全部成员（不分页），把实例放进 `selectedItems`、
    id 通过新增的 `SelectionState.selectIds(ids)` 一次性勾选（未滚动到的成员也计入结果）。
  - `SelectionState.selectIds` 批量按 id 预选、受 `maxCount` 约束、只通知一次（JVM 单测覆盖）。
- 相册详情页（`AlbumDetailActivity`）：
  - `start()` 额外传 `EXTRA_ALBUM_TYPE` / `EXTRA_ALBUM_ID`；仅 `custom` 相册在标题栏最左
    增加 `[添加 +]`（`ic_add`，随上划 chrome 变色；多选态隐藏）。
  - 点击 → 选图页（多选、不限数量、标题「选择照片和视频」、预选当前相册成员）。
  - 结果语义：**最终成员 = 选图页返回的 id 集合**（diff 增删）——新勾选加入、
    取消勾选移除；`CustomAlbumStore.addItems/removeItems` 写入并 `notifyChange`、重载宫格；
    Toast「已更新相册（新增 X，移除 Y）」，无变化提示「没有变化」。
  - 封面：`CustomAlbumStore` 新增 `setCover(albumId, coverUri)`；若被移除的恰好是封面条目，
    清空封面由成员最新一条兜底（避免相册卡灰封面）。
- 图标 `ic_add`（THIRD_PARTY_NOTICES 29→30）；文案 `album_add_action` / `album_update_*`；
  文档同步 ui-guide §8/§10、data-layer §6.1、verification、backlog、README。

**真机验证（Redmi / Android 16）**：

- 新建自建相册 `edit_test_album`（选图页选 2 张）→ 详情页标题栏出现 `[+]` 与多选按钮；
- 点 `[+]`：选图页标题「选择照片和视频」、底部「已选择 2 项」、两格缩略图均为勾选态（预选生效）；
- 取消勾选第 1 张 + 勾选第 3 张 →「已选择 2 项」→ 完成：返回相册详情仍 2 格，
  `gallery_custom_albums` 的 `item_ids` 更新为原第 2 张 + 新第 3 张；被移除的正是封面 →
  `cover_uri` 清空，相册页封面由剩余成员兜底（无灰块）；相册页计数 2；
- 非自建相册（相机）详情页无 `[+]` 按钮；取消选图页返回相册不变；
- 清理测试相册后列表恢复（用户已有自建相册 `ddd` 未受影响），无崩溃。

---

## 2026-10-20 多选按钮图标改为线性无填充

**背景（用户要求）**：「多选按钮图标换成线性的无填充的」——原图标是 Material `check_box`（填充方框+白勾）。

**实现**：

- `main-ui/.../drawable/ic_multi_select.xml`：由填充路径改为**自绘描边**图标——圆角方框（stroke 1.8dp、内部透明）+ 两段折线对勾（圆头线帽）；不用 fill，保证「线性 / 无填充」。
- 仍可被 Toolbar 的 `iconTintList` 整体着色：照片页上划 chrome 的图标明暗切换、相册详情页/最近删除页的菜单图标配色都不变。
- `THIRD_PARTY_NOTICES.md`：该图标从「上游复制」清单移除（数量 30→29），加入「非上游素材（本项目原创，Apache-2.0）」并注明由 Material `check_box` 替换为自绘描边。

**验证**：Debug/Release 构建通过、单测 23/23、lint 0 error/3 warning、颜色校验 29 色成对；真机截图确认照片页标题栏多选按钮为线性圆角方框 + 对勾、内部无填充；无崩溃。

---

## 2026-10-20 修复：沉浸模式下详情面板不可见却可点击（地图误触）

**背景（用户反馈）**：大图在沉浸模式时，上划会展开详情面板；虽然看不见，但地图能被点击到。

**复现（真机）**：

- 查看器单击进入沉浸 → 上划：`uiautomator` 显示 `details_sheet` 已展开（bounds `[0,1331][1280,2772]`），但截图里该区域仍是 GL 画面（面板不参与窗口合成）；
- 在「看不见」的面板区域点击不会穿透到查看器，说明面板可见性判定/触摸派发与绘制不一致，
  面板里的地图卡片（`sheet_map_overlay`）仍能接住点击并跳地图——即用户描述的问题。

**修复**（选择「沉浸态不直接展开面板」的稳妥路径）：

- `GlImageViewer` 新增 `sheetTouchEnabled`（默认 true）与 `onSheetUnavailableSwipeUp`：
  - 面板不可展开时，垂直上划不再进入 sheet 拖拽，而是每次手势最多回调一次上划事件；
- `ViewerActivity`：
  - 沉浸期间 `viewer.sheetTouchEnabled = false`；`onSheetUnavailableSwipeUp` → `openSheet()`，
    而 `openSheet()` 在沉浸态会**先 `toggleImmersive()` 退出沉浸**再展开面板 → 面板可见才可交互；
  - 进入沉浸前若面板仍开着，`closeSheetImmediately()`（无动画复位 `sheetProgress = 0` + `INVISIBLE`）避免残留；
  - 地图点击双保险：`sheet_map_overlay` 仅当 `!immersive && sheetProgress > 0.01f` 才响应；
  - `onSheetDragStart` 增加沉浸态守卫。
- 文档：ui-guide §12.3/§12.5、verification 手测项、backlog 记录该平台合成异常与规避方案。

**真机验证（Redmi / Android 16）**：

- 非沉浸上划：面板正常展开（回归通过）；
- 沉浸态上划：先退出沉浸，再展开**可见**的详情面板（截图与 uiautomator 一致，面板占据下半屏）；
- 沉浸态单击：仍按原逻辑切回非沉浸；
- 地图卡片点击：守卫条件已在代码中核对（`!immersive && sheetProgress > 0.01`），本机媒体库当前没有带定位的媒体，未做「跳转 PhotoMapActivity」的真机复测；
- 无崩溃；门禁构建/单测/lint/颜色校验通过。

---

## 2026-10-21 GitHub Actions CI：推送自动编译

**背景（用户要求）**：编写 GitHub Actions CI，推送到 GitHub 时自动触发编译。

**实现**：

- 新增 `.github/workflows/ci.yml`（workflow 名 `CI`）：
  - 触发：`push`（任意分支/标签）+ `workflow_dispatch` 手动；同一 ref 新推送用 `concurrency` 取消旧任务；
  - 环境：`ubuntu-latest`、Temurin **JDK 21**（`actions/setup-java@v5`）、Gradle wrapper **9.4.1**
    （`gradle/actions/setup-gradle` 缓存）、Android SDK **直接使用 runner 预装版本**
    （`ANDROID_HOME=/usr/local/lib/android/sdk`，含 `platforms;android-37.2` 与 `build-tools;37.0.0`；
    流水线只做存在性检查，缺失时打印实际列表并失败）；
  - 门禁：`gradle/actions/wrapper-validation` → `:main:assembleArm64Debug` → 单测
    （`main:testArm64DebugUnitTest` + `main-ui/core-data/common-util:testDebugUnitTest`）→
    `python3 scripts/check-color-pairs.py`；
  - 产物：artifact `SenkGallery-Debug-arm64`（arm64/debug 下的 APK），保留 7 天；
  - 不需要 `local.properties`：CI 用 runner 的 `ANDROID_HOME`，AK 空串、release 跳过签名（不影响 Debug）。
- 仓库工程性修正：`gradlew` 在 git index 中置为可执行（`100755`，原为 `100644`，Linux 上 checkout 后无法直接执行）；
  新增 `.gitattributes` 固定 `gradlew`/`*.sh` 为 LF、`*.bat` 为 CRLF，避免 CI 上脚本换行符问题。
- 文档：build-and-release 新增 §9（CI），README 快速开始与文档索引同步，本条目记录。

**首次实跑与修正（2026-10-21）**：

- push `ff208dc` 触发第 1 次 run `39468660054`：在「安装 Android SDK 命令行工具」步骤失败
  —— `android-actions/setup-android@v3` 在 `ubuntu-latest`（已迁移 Ubuntu 26）上安装 cmdline-tools 失败；
- 查 `actions/runner-images` 的 `Ubuntu2604-Readme.md`：镜像已预装 Android cmdline-tools 20.0、
  `platforms;android-37.2`（rev1）、`build-tools;37.0.0`、`ANDROID_HOME=/usr/local/lib/android/sdk`；
- 修正（commit `0ca5f09`）：移除 setup-android 与 sdkmanager 安装，改为「检查 Android SDK（runner 预装）」；
  同时升级 `actions/checkout@v5`、`actions/setup-java@v5` 消除 Node 20 弃用警告。

**验证**：

- 远端实测：push `0ca5f09` 触发 run **39469039506**（CI #2）**成功**，11 个业务步骤全绿
  （SDK 检查 → 编译 → 单测 → 色板校验 → 上传 APK），artifact `SenkGallery-Debug-arm64` 约 **18.9MB** 可下载；
- 工作流 YAML 经 PyYAML 解析通过；`git ls-files -s gradlew` 为 `100755`；
- 本地模拟 CI 构建条件：临时移走 `local.properties`、改用 `ANDROID_HOME/ANDROID_SDK_ROOT` 指向 SDK →
  `:main:assembleArm64Debug` 构建成功（AK 空串、无 release 签名同样可编译）；
- 色板校验脚本与 cwd 无关（从仓库外目录执行同样通过）；
- 本地门禁：Debug/Release 构建、单测 23/23、lint 0 error/3 warning、颜色校验 29 色成对。

---

## 2026-10-21 封装应用统一自定义对话框 `GalleryDialog`（按钮对齐隐私页）

**背景（用户要求）**：封装自定义 dialog，使对话框风格符合当前应用风格，按钮参考隐私页样式。

**现状问题**：各页面用 `MaterialAlertDialogBuilder` / `AlertDialog`，按钮是 Material 默认文字按钮；
隐私页却是 56dp 圆角胶囊（「退出」中性 tonal、「同意」品牌主色实心），弹窗与页面观感割裂。

**实现**：

- 新增 `main-ui/.../ui/dialog/GalleryDialog`（`Dialog` 子类 + Builder）与资源：
  - `values/styles_dialog.xml`：`Theme.Gallery.Dialog`（透明窗口、`Theme.Material3.DayNight.Dialog` +
    品牌色映射）、`TextAppearance.Gallery.DialogTitle/DialogBody/DialogListItem`、
    `Widget.Gallery.DialogButton(.Primary/.Secondary)`（48dp 高、24dp 圆角胶囊；
    取消 = 中性色 tonal、确认 = 品牌主色实心）、`Widget.Gallery.DialogInput`（16dp 圆角输入框）；
  - `layout/dialog_gallery.xml`（28dp 圆角卡片 + 标题/正文/内容区/按钮行）、
    `dialog_gallery_input.xml`、`dialog_gallery_list_item.xml`、`drawable/bg_gallery_dialog.xml`；
  - 支持五种形态：标题/正文确认、输入（`validate` 返回错误时显示在输入框下且不关闭）、
    自定义内容（尊重视图自身宽高，用于隐私政策正文）、列表、无按钮（复制进度，`setCancelable(false)`）；
  - 输入弹窗 show 后自动聚焦 + 延迟 120ms 请求 IME；宽度 88% 屏宽（上限 560dp）。
- 新增危险色 `gallery_brand_danger` / `gallery_brand_on_danger`（浅色深红底白字、深色浅红底深红字），
  相册删除、最近删除「清空」确认按钮使用；`ThemeUtils` 增加 `brandDanger/brandOnDanger`。
- 迁移全部系统弹窗到统一组件：
  - `AlbumNameDialog`（相册新建/重命名，删除 `dialog_album_name.xml`，校验逻辑改为 `setInput(validate)`）；
  - `AlbumsFragment` 相册删除确认（destructive）；
  - `RecentlyDeletedActivity` 清空确认（destructive）；
  - `PhotoMapActivity` 导航应用列表（`setItems`）；
  - `AddToAlbumActivity` 复制进度（自定义内容 + 无按钮，不再叠加 24dp 内边距）；
  - `PrivacyActivity` 隐私政策正文（内容区固定屏高 62% 由 ScrollView 滚动，标题/关闭按钮由组件提供）。
- 文档：ui-guide §2/§15/§16（新增「统一对话框」小节）、theme.md（色板 + 对话框样式组）、
  verification 手测项与颜色基线（29→31）、backlog 验证盲区、本条目。

**真机验证（Redmi / Android 16）**：

- 相册「新建相册」：28dp 圆角卡片 + 标题 19sp 加粗 + 16dp 圆角输入框；取消/确定为 24dp 圆角胶囊
  （中性灰 / 品牌蓝），打开即弹出键盘；输入重名 `dlg_test` 点确定 → 输入框下方显示「已存在同名相册」，
  弹窗保持打开；改名成功 → 创建并进入选图页（取消返回后相册 0 项保留）；布局 dump 按钮边界正确；
- 相册长按删除：正文 + 红色 danger 胶囊「删除」/ 中性「取消」，点击「删除」后相册被移除；
- 隐私政策：`pm clear` 后进入首启页点链接 → 弹窗为圆角卡片 + 标题 + 可滚动正文 + 全宽品牌蓝「关闭」胶囊；
  点击关闭返回首启页（内容区高度正确，按钮不再被长正文挤出屏幕）；
- 深色模式（`cmd uimode night yes`）：卡片深色 surface、标题/正文浅色、危险/中性/主色按钮均成对适配；
- 添加到（相机）复制流程：统一弹窗路径跑通、复制成功；文件过小进度弹窗瞬间完成（未截到中间态）；
- 无 `com.senk.gallery` 崩溃（`logcat -b crash`）；门禁：Debug/Release 构建、单测 23/23、
  lint 0 error/3 warning、颜色校验 31 色成对。

**未覆盖**：地图导航应用列表弹窗（本机媒体库无带定位媒体，入口不可达；与列表变体同一代码路径）。

---

## 2026-10-21 查看器：底栏删除、详情移到标题栏、标题/副标题改版

**背景（用户要求）**：大图加入删除按钮；详情按钮放到标题栏；大标题只显示日期；副标题显示时间和定位（一级/二级行政区划）。

**实现**：

- 顶栏（`ViewerActivity.bindPage`）：
  - 大标题 `DateFormats.formatDate`（只日期，如「2026年10月19日」）；
  - 副标题 `DateFormats.formatTime`（HH:mm）+ 有定位时拼接行政区划：`08:49 · 重庆市 渝北区`
    （新增 `gallery_viewer_subtitle_time_location`、`gallery_viewer_region_format`；`DateFormats` 增加
    `TIME_PATTERN`/`formatTime`）；
  - 标题栏右侧新增代码创建的「详情」菜单（`ic_info`，`MENU_INFO`），点击 `openSheet()`；外部模式隐藏。
- 定位解析：
  - 新增 `queryItemLocation(id)` 轻量查 Provider 的 EXIF（`has_location/latitude/longitude` 三列）；
  - `LocationAddressResolver` 扩展 `Address(formatted/province/city/district)` + `resolveAddress(...)`：
    取百度 `addressDetail` 的省/市/区；同一坐标并发回调合并、只发一次 SDK 请求；旧 `resolve()` 保留给详情地图卡片；
  - `formatRegion`：省/市/区去重后取前两段（直辖市 province=city 去重 →「重庆市 渝北区」；普通省份 →「四川省 成都市」），组件全空退回完整地址；
  - 结果按 media id 缓存（`regionCache`），`subtitleToken` + `currentItem.id` 丢弃翻页过期结果。
- 底栏：详情换为**删除**（`ic_delete`、`gallery_delete`）；删除复用多选删除的系统授权
  `MediaStore.createTrashRequest(uris, true)`（`ActivityResultContracts.StartIntentSenderForResult`）；
  确认成功后从内存列表移除该条并 `viewer.setItems(...)`（触发标题/副标题/详情刷新）停留下一张，
  删空则 `finish()`；同时 `FavoriteStore.markTrashed(id, true)` 让「收藏」相册同步剔除。
- 外部大图模式：标题/副标题维持调用方 title 与「位置/总数」，收藏/详情/删除全部隐藏，仅分享。
- 文档：ui-guide §12.2 重写 + 新增 §12.6 删除、verification 手测项、backlog 未覆盖项、README 查看器描述。

**真机验证（Redmi / Android 16）**：

- 复制一张照片（可删除的测试副本）后打开查看器：标题「2026年10月21日」、副标题「02:34」；
  右侧「详情」菜单打开详情面板（EXIF 内容正常）；底栏为 分享 / 收藏 / 删除；
- 点删除 → 系统「要允许相册将此照片移到最近删除吗？」→ 允许：查看器停留到下一张
  （标题变「2026年10月20日」、副标题「22:34」），无崩溃；
- 最近删除页确认该副本进入回收站，随后「彻底删除」清理，回收站入口消失；
- 外部大图模式（debug 客户端 VIEW_IMAGE）：标题/副标题为文件名与「1 / 1」，底栏只剩全宽分享，
  无详情/删除入口；
- 未覆盖：副标题行政区划（本机媒体库无 GPS 媒体、开发机未配置百度 AK，只验证了无定位时仅显示时间的降级）；
- 门禁：Debug/Release 构建、单测 23/23、lint 0 error/3 warning、颜色校验 31 色成对。

---

## 2026-10-22 修正多选图标比例（15×17 → 正方形 15×15）

**背景（用户反馈）**：多选图标不是正方形（有一点窄），看起来不好看。

**原因**：2026-10-20 自绘线性图标时，圆角方框路径为 `M6,3.5 H18 … V19 …`，
在 24 视口内实际是 **15 宽 × 17 高**，视觉上偏窄高。

**修法**：外框改为 **15×15 正方形**（`4.5 → 19.5`，路径 `M6,4.5 … V18 …`），
对勾位置（`8,12.2 → 10.8,15 → 16,9.4`）不变；仍是描边无填充。

**验证**：真机截图裁右上角多选按钮，深色像素包围盒 **54×54 px（宽高比 1.000）**；
修复前理论比例 54×61≈0.885。Debug 构建通过，无代码/资源告警新增。

---

## 2026-10-23 多选滑动选择（刷选）并区分滚动

**背景（用户要求）**：多选模式可以滑动选择图片——按下手指从缩略图上划过时选中或取消；
要区分「滑动缩略图（滚动）」与「滑动选择（刷选）」。

**实现**（`MediaGridView`）：

- 仅 `selection.isActive`（多选态）生效；在 `onInterceptTouchEvent` 里用**首个超过 `touchSlop` 的位移方向**
  锁定手势类型：
  - 横向占优 → 刷选：立即拦截事件（`requestDisallowInterceptTouchEvent(true)`），后续 MOVE 自己处理；
  - 纵向占优 → 滚动：本次手势交回 RecyclerView，不再可能进入刷选；
- 刷选语义：由**起点格子**是否已选决定整段动作（未选 → 批量选中；已选 → 批量取消），
  取消起点后若宿主自动退出多选则放弃本次刷选；
- 沿手指轨迹按半格步长插值采样命中格子（快速滑动不漏格），对命中的格子调用
  `SelectionState.select/deselect`（幂等，局部刷新只变变化的格子）；
- 手指进入上下边缘 48dp 内时每次 MOVE 自动滚动 24px，便于连续刷选长列表；
- 选择上限与点击一致：刷选最多提示一次「已达最大选择数」；两指按下结束刷选；
- 退出多选/抬起手指/取消时复位手势状态。

**真机验证（Redmi / Android 16）**：

- 长按首格进入多选（1 项）→ 从第 2 格横向拖到第 4 格：底部计数变「已选择 4 项」、4 格出现蓝色勾选；
- 从已选中的第 2 格横向拖到第 4 格：3 格取消，剩余首格→「已选择 1 项」；
- 斜向跨两行拖动（1 格已选起点外）：新增 6 格 →「已选择 7 项」，无漏格；
- 多选态纵向拖动：列表正常滚动（首屏日期变化），已选计数保持 1 不变；
- 非多选态横向拖动不影响滚动/点击（原逻辑未变）；退出多选、无崩溃；
- 截图见 `verification-reports/screenshots/brush-select-2to4.png`、`brush-diagonal.png`。

**边界**：刷选只处理当前已加载条目（分页未加载需先滚动）；刷选与 ViewPager2 左右切页在照片页不冲突
（宫格横向拖动已优先进入刷选）；自动化测试仅真机手势验证，无单元测试覆盖触摸分派。

---

## 2026-10-23 修复：长按进入多选后不松手无法继续刷选

**背景（用户反馈）**：长按进入选择模式不松手无法滑动选择。

**原因**：

- `ACTION_DOWN` 时多选还未激活，`onInterceptTouchEvent` 直接走父类、**没有记录按下坐标/起点格子**；
- 长按触发（宿主在 `onItemLongClick` 里 `selection.enter(item)`）后多选已激活，但后续 MOVE 进来时
  `paintStartPosition = NO_POSITION`，刷选无法开始，手势被当作滚动；
- 另外按住拖动时被拦截的那一次 MOVE 不会进入 `onTouchEvent`，且两点插值用 `toInt()` 会少采中间格，
  快速拖动会漏掉手指经过的第一格。

**修法**（`MediaGridView`）：

- `ACTION_DOWN` 无论多选是否激活都记录 `downX/downY` 与起点格子（`paintStartPosition`）；
- `handleCellLongClick`：从「未激活」进入多选时置 `paintArmedByLongPress = true` 并记录起点；
- `onInterceptTouchEvent` 的 MOVE：若 `paintArmedByLongPress`，**跳过横/纵方向判定**直接进入刷选，
  并用 `beginPaint(forceSelect = true)` 固定为「批量选中」（起点已由长按选中，避免误判为取消刷选）；
  进入刷选时补画当前手指下的格子；
- `paintAlong` 的步数改为 `ceil(distance / 半格)`，修正跨 1–2 格漏格；
- 抬手/取消/退出多选时清理武装标记。

**真机验证（Redmi / Android 16）**：

- `DOWN → 1.3s 长按 → MOVE 400/700/1100 → UP`（全程不抬手）：选中 4 格（修复前只选中 3 格，
  漏掉手指经过的第一格），标题「已选择 4 项」；
- 长按后**向下**拖动（`DOWN → 长按 → MOVE 700/900 → UP`）：方向不限直接刷选，选中 2 格；
- 回归：松手后普通横向刷选仍为 4 格；多选态纵向拖动仍正常滚动且已选计数不变；无崩溃。

---

## 2026-10-23 多选菜单改为悬浮胶囊（进入时由圆展开）

**背景（用户要求）**：多选模式菜单改为悬浮胶囊形；进入多选时菜单从中间由一个圆展开成胶囊。

**实现**：

- 外观：新增 `bg_selection_capsule`（surface 底 + 32dp 圆角 = 高度 64dp 的一半）与
  `Widget.Gallery.SelectionCapsule`（12dp elevation、clipToOutline、左右 8dp 内边距）；
  照片页/相册详情页的 `SelectionActionBar` 改为 `layout_width=wrap_content`、
  `layout_gravity=bottom|center_horizontal`，底部外边距 = 系统导航栏 + 16dp，**不再占满整行**。
- 动作项：`view_selection_action_bar.xml` 由 4 个 `0dp + weight=1` 改为固定 **72dp**，
  胶囊最终宽度 = 8 + 4×72 + 8 = **304dp**（与 `SelectionActionBar` 动画常量一致）。
- 动画（`SelectionActionBar`）：
  - `showAnimated()`：先显示 64dp×64dp 圆（宽度=高度 → 圆角 32dp 即正圆），
    下一帧开始宽度 64→304dp（260ms `DecelerateInterpolator`），动作项 alpha 延迟 80ms 从 0→1；
  - `hideAnimated()`：宽度收缩回 64dp（160ms）后 GONE，动作项同步淡出；
  - 幂等、可被快速切换打断（取消动画），detach 时取消动画。
- 宿主：`PhotosFragment` / `AlbumDetailActivity` 的可见性从 `isVisible = active` 改为
  `showAnimated()/hideAnimated()`；insets 从 `setPadding(bottom)` 改为 `setBottomInset(bars.bottom)`
  （胶囊改用外边距，避免内容被垫在胶囊内部）。宫格底部预留仍为 64dp + 导航栏，滚动到底时最后一行不被胶囊遮挡。
- 「最近删除」页的两动作栏（`trash_action_bar`）保持不变，仍用整行 `Widget.Gallery.SelectionActionBar`。
- 文档：ui-guide §5.1、theme.md 样式分组、verification 手测项、README、history。

**真机验证（Redmi / Android 16）**：

- 照片页点「多选」：动作栏最终 bounds `[146,2460][1134,2668]`（宽 988px = 304dp、高 208px = 64dp、
  水平居中、底部距屏底 104px = 32dp = 导航栏 16dp + 外边距 16dp），截图确认是悬浮胶囊；
- 进入动画：进入后约 80ms 截图可见胶囊处于**半展开**状态、动作项尚未完全淡入（宽度动画生效），
  约 500ms 后为完整 304dp 胶囊（4 个动作 图标+文字齐全）；
- 动作点击：选中 1 张后点胶囊「添加到」→ 正常进入 `AddToAlbumActivity`；
- 退出多选：点关闭图标后动作栏收缩并隐藏（`uiautomator` 中 `selection_action_bar` 消失）；
- 相册详情页（相机相册）点「多选」：胶囊 bounds 与照片页一致 `[146,2460][1134,2668]`；
- 无崩溃。

---

## 2026-10-23 照片页进入多选：导航胶囊先下滑隐藏，再展开多选菜单

**背景（用户要求）**：照片页进入多选时，tab 导航胶囊先下滑隐藏再播放多选菜单进入动画。

**实现**：

- `MainActivity` 新增底部导航胶囊的滑出/滑入动画：
  - `hideBottomNavAnimated(onHidden)`：`translationY` 从当前值滑到「自身高度 + 底部 margin + 8dp」，
    同时 alpha → 0（180ms `DecelerateInterpolator`），结束后 `GONE` 并回调；
  - `showBottomNavAnimated()`：从屏幕下方滑回原位，alpha → 1；
  - 从当前 `translationY` 起算，快速切换时可中途衔接；`updatePermissionState`/`onDestroy` 会取消动画并落到最终态。
- 照片页多选状态改为**宿主编排**：
  - `PhotosFragment.handleSelectionChanged` 不再直接播放菜单动画；新增
    `showSelectionActionBarAnimated()` / `hideSelectionActionBarAnimated(onEnd)`；
  - 进入：`onSelectionStateChanged(active=true)` → 隐藏导航 → 回调里
    `photosFragment().showSelectionActionBarAnimated()` → 菜单「圆 → 胶囊」展开；
  - 退出：`hideSelectionActionBarAnimated { if (!selectionActive) showBottomNavAnimated() }`
    → 菜单先收缩，再滑入导航；
  - `SelectionActionBar.hideAnimated(onEnd)` 增加结束回调（未显示时立即回调）。
- 文档：ui-guide §5.1 / §6（胶囊导航）、verification 手测项、history。

**真机验证（Redmi / Android 16）**：

- 进入：点「多选」后约 50–100ms 截图已能看到**导航胶囊消失、多选菜单尚未出现**的中间帧，
  下一帧菜单为完整胶囊（顺序正确，不同时播放）；最终 `uiautomator`：`bottom_nav` 不存在、
  `selection_action_bar` 存在、标题「已选择 0 项」；
- 退出：点关闭后先截到菜单**收缩中**（半透明且宽度变小的中间帧），最终 `bottom_nav` 恢复、
  `selection_action_bar` 消失；
- 快速回到正常态后重复进出一次无残留；无崩溃。

---

## 2026-10-23 修复：全选按钮再次点击无法取消全选

**背景（用户反馈）**：全选按钮被再次点击时无法取消全选。

**原因**：全选只有「选中全部」单向逻辑（`SelectionState.selectAll` / `GridPageController.selectAll`），
再次点击只会重复全选；且 hosts 的「选到 0 项自动退出多选」逻辑会让清空操作直接退出多选，
无法实现「取消全选但保持多选态」。

**修法**：

- `SelectionState` 新增 `clear()`（清空已选、保持 `isActive`，一次通知）与
  `isAllSelected(items)`（空列表返回 false）；
- `GridPageController` 新增 `toggleSelectAll()` / `isAllSelected()`：已全选 → `clear()`，
  否则 `selectAll()`；
- 三个多选宿主统一改为切换语义：
  - 照片页：`PhotosFragment.toggleSelectAll()`（MainActivity 菜单点击），
    `suppressAutoExitOnZero` 抑制「取消全选」触发的自动退出；菜单文案随 `isAllSelected()`
    在「全选 / 取消全选」之间切换（新增 `grid_deselect_all`）；
  - 相册详情页 / 最近删除页：`selectAllItem` 点击改 `toggleSelectAll()`，同样抑制自动退出，
    并同步菜单文案；
- 单元测试：`SelectionStateTest` 新增 `clear keeps active`、`isAllSelected` 两个用例。

**真机验证（Redmi / Android 16）**：

- 照片页：进多选（0 项）→ 点全选：标题「已选择 200 项」（已加载一页）、按钮变「取消全选」→
  再点一次：标题「已选择 0 项」、全部勾选清空、**多选态与底部胶囊仍在**、按钮变回「全选」；
- 回归：取消全选后点某个格子选中 1 项、再点同一格 → 仍自动退出多选（胶囊消失、导航恢复）；
- 相册详情页（相机相册，12 项）：全选 →「已选择 12 项」/「取消全选」→ 再点 →「已选择 0 项」保持多选态；
- 最近删除页（先制造 1 条可删副本）：全选 → 1 项、按钮「取消全选」→ 再点 → 0 项、保持多选态；
  测试后已「彻底删除」该副本，回收站清空、相册页入口消失；
- 单测通过（新增 2 个用例）；无崩溃。

---

## 2026-10-23 多选未选择任何项时禁用底部菜单

**背景（用户要求）**：多选模式下未选择任何项时，禁用菜单，点击不弹提示。

**实现**：

- `SelectionActionBar`：
  - 新增 `setActionsEnabled(enabled)`：4 个动作项 `isEnabled = enabled`，
    禁用时透明度按 `contentAlpha × 0.38` 计算（与展开/收起动画叠乘，不互相覆盖）；
  - **保持 `clickable = true`**：禁用态仍消费触摸，避免点击置灰按钮时穿透到下方宫格造成误选；
  - 新增 `applyChildrenAlpha()` 统一处理「动画透明度 × 禁用透明度」。
- 宿主接线（均在 `onSelectionChanged` 里传 `state.isActive && state.count > 0`）：
  - `PhotosFragment`（照片页悬浮胶囊）；
  - `AlbumDetailActivity`（相册详情页胶囊）；
  - `RecentlyDeletedActivity`：`trash_action_restore` / `trash_action_delete` 置灰禁用
    （`setTrashActionsEnabled`，同样 0.38 透明度、保留 clickable）。
- 这样 0 项时点分享不会再弹 `selection_share_empty` Toast，点删除也不会弹系统确认框。
- 文档：ui-guide §5.1/§12、verification 手测项、history。

**真机验证（Redmi / Android 16）**：

- 照片页：进入多选（0 项）→ `uiautomator` 中 4 个动作均 `enabled=false`、截图可见置灰；
  点分享 / 删除均**无任何反应**（无 Toast、无分享选择器、无系统「最近删除」确认框，仍停留 MainActivity）；
  选中 1 项后 4 个动作恢复 `enabled=true`，点「添加到」正常进入 `AddToAlbumActivity`；
- 相册详情页（相机相册）：0 项时 4 个动作 `enabled=false`，选中 1 项后全部恢复；
- 最近删除页（临时制造 1 条可删副本）：多选 0 项时「恢复 / 彻底删除」`enabled=false`，
  点「恢复」无反应（无系统确认框）；选中 1 项后恢复可点，随后「彻底删除」走系统确认，
  测试后回收站清空、相册页入口消失；
- 无崩溃。

---

## 2026-10-23 修复：冷启动未滑动时全选只选中首屏 200 项

**背景（用户反馈）**：冷启动且未滑动时全选只能选中 200 项（总共 248 项）。

**原因**：宫格按 `PAGE_SIZE=200` 分页加载，旧 `GridPageController.toggleSelectAll()` 只对
`pager.items()`（当时已加载的一页）调用 `selectAll`，所以未滑动的冷启动最多只选 200 项。

**修法**：

- `GridPageController.toggleSelectAll()` 改为协程异步：
  - 若**所有分页已加载且全选中**（新的 `isAllSelected()` = `pager.endReached()` 且已加载条目全选）→ `clear()`；
  - 否则先 `loadAllPages()` 循环补加载剩余页（`pager.load(false)`，追加到宫格、保持滚动位置，
    另一路径正在加载时 50ms 重试，最多 500 轮防死循环），完成后对完整列表 `selection.selectAll(...)`；
  - `selectAllInProgress` 防止加载期间重复点击菜单；
- 全选完成后 `pager.endReached() == true`，`selectedItems()` 也能覆盖全部条目，分享/删除等动作不会漏项；
- 全选变成异步后，选择状态更新会照常触发宿主的标题/菜单/角标刷新（「取消全选」文案依旧正确）。

**真机验证（Redmi / Android 16）**：

- 冷启动后**不滑动**，进多选点「全选」：标题显示「已选择 **248** 项」（修复前 200 项），
  菜单变「取消全选」；再点一次 →「已选择 0 项」、保持多选态、菜单变回「全选」；
- 相册详情页（动态照片相册，12 项）全选同样按数据源全量选中；
- 无崩溃。

---

## 2026-10-23 查看器沉浸切换：标题栏上滑收起、底部菜单下滑收起

**背景（用户要求）**：大图隐藏标题栏和底部菜单栏时，标题栏向上收起、底部菜单栏向下收起。

**实现**（`ViewerActivity`）：

- 新增 `chromeAnimator` 与 `animateChromeHidden(hidden)`：
  - 进入沉浸：`toolbar.translationY` 0 → `-toolbar.height`（向上滑出）、
    `bottomBar.translationY` 0 → `+bottomBar.height`（向下滑出），同时 alpha → 0，
    200ms `Decelerate`；动画结束后两栏才置 `GONE`；
  - 退出沉浸：从屏幕外位置滑回 0 并淡入（若已完全隐藏则先恢复可见并摆到屏幕外再动画）；
  - 动画中断（快速连点）时从当前位移/透明度继续，不跳变；
  - 栏未完成测量时用 80dp 兜底高度，保证方向/距离可用。
- `toggleImmersive()` 用 `animateChromeHidden(...)` 替换原来的 `isVisible = false/true`（系统栏、背景切换顺序不变）。
- 面板手势接管两栏时（`setSheetProgress` 且非沉浸）取消本动画并复位 `translationY`，避免与面板淡入淡出叠加错位。
- `onDestroy` 取消未完成的动画。

**真机验证（Redmi / Android 16）**：

- 用 `screenrecord` 录屏后逐帧（20fps）检查：
  - 中间帧可见**标题栏标题文字已被顶出屏幕上半部**（滑动中）、底部菜单已下移只剩底边一条；
  - 结束后 `uiautomator` 中 `toolbar` / `bottom_bar` 节点均不存在（GONE），画面为媒体 scrim 全屏；
- 再次单击退出沉浸：两栏从屏幕外滑回，`uiautomator` 中标题栏/底栏节点恢复；
- 录制过程中意外产生双击缩放（测试脚本问题，非本功能）不影响动画判定；动画结束/中途均无崩溃；
- 附带确认：带 GPS 的照片副标题正常显示「18:23 · 重庆市 南岸区」。

---

## 2026-10-23 修复：退出沉浸后标题栏/底部菜单不显示

**背景（用户反馈）**：退出沉浸模式时，标题栏和菜单栏不显示。

**现象与定位**：

- `uiautomator` 里 `toolbar` / `bottom_bar` 节点都存在、`isVisible=true`、alpha=1、translationY=0、
  width/height 正常，但截图只有两栏的白色背景与 GL 画面的白边，**标题文字与底部图标没有绘制**；
- 打开/收起详情面板或左右翻页后，两栏会突然正常出现 —— 说明是**窗口内容没有重新合成**，不是属性错；
- 根因：`GlImageViewer` 是使用独立 Surface 的 `GLSurfaceView`。进入沉浸把两栏设为 `GONE` 后，
  退出时仅靠 ValueAnimator 把 alpha/translation 调回正常值，窗口内容在该区域没有重新合成。

**修法**（`ViewerActivity.animateChromeHidden` 的显示分支）：

- 退出动画结束时先置 `toolbar/bottomBar = INVISIBLE`，下一帧（`rootView.post`）再置 `VISIBLE`
  （并检查 `!immersive`），用一次可见性切换强制窗口内容重新合成；
- 进入沉浸（隐藏分支）仍为动画结束置 `GONE`，行为不变；
- 清掉为定位问题临时加的 `dumpBarState` 日志。

**真机验证（Redmi / Android 16）**：

- 进入沉浸：两栏滑出，`uiautomator` 中两节点消失；
- 退出沉浸（等动画结束）：截图标题「2026年10月16日 / 18:23 · 重庆市 南岸区」与底部
  分享/收藏/删除图标均正常显示（修复前为空白白条）；
- 快速 120ms 内进出一次：退出后两栏同样正常显示；
- 无崩溃。

---

## 2026-10-25 缩略图去掉与屏幕边缘的间隙

**背景（用户要求）**：去掉缩略图与屏幕边缘的间隙。

**原因**：`GridGapDecoration` 给每格四周都加半格 offset（左侧 `gap/2`、右侧 `gap-gap/2`、上下同理），
合并后内部行列间距正确，但**首列/末列/首行/末行也各留了半格外边距**，缩略图离屏幕边缘约 2px。

**修法**（`MediaGridView.GridGapDecoration`）：

- 按 adapter position 与 `GridLayoutManager.spanCount` 计算列号、是否首行/末行；
- 贴边一侧 offset 置 0：`column == 0` 左边距 0、`column == spanCount-1` 右边距 0、
  首行上边距 0、末行（`position >= ((itemCount-1)/spanCount)*spanCount`）下边距 0；
- 内部行/列间距保持原分配（相邻格各分一半，合计 `CELL_GAP_DP = 1.5dp`）；
- 空态占位行与 `NO_POSITION`（回收中）仍走原逻辑。

**真机验证（Redmi / Android 16）**：

- 照片页 `uiautomator` 格子 bounds：首列 `[0,360][318,678]`、末列 `[962,…][1280,…]`——
  **左/右边缘各为 0 与屏宽 1280**（修复前首列 x=2、末列右 1278）；
- 内部间隙保持：列 1 右 318 → 列 2 左 322（4px）、行间 678 → 682（4px）；
- 相册页宫格同样贴边（首列 x=0、末列右 1280）；截图目视无白边；无崩溃。

---

## 2026-10-27 缩略图 ⇄ 大图 共享元素式转场

**背景（用户要求）**：实现图片从缩略图展开到大图，退出时图片缩小回到缩略图。

**为什么不用系统 SharedElementTransition**：查看器由 `GlImageViewer`（独立 Surface 的 `GLSurfaceView`）绘制，
系统共享元素动画无法直接作用于 SurfaceView。改为**普通 View 覆盖层 + Bitmap 动画**：

- 新增 `ViewerTransition`（同进程静态）：宿主点击时 `remember(itemId, cellView)` 记录缩略图屏幕矩形
  与 Bitmap 拷贝；查看器 `takePending()` 取一次（旋转不重播），退出时用矩形作为收拢目标。
- `MediaGridView` 新增 `onItemClickWithView(item, cellView)`；照片页 / 相册详情页 / 最近删除页的
  `openViewer` 改走它并 `overridePendingTransition(0,0)` 关掉系统窗口动画。
- 进入：`ViewerActivity` onCreate 在 GL/两栏之上加白色全屏 cover + 缩略图 ImageView（缩略图屏幕矩形处），
  GL 在下面提前解码；首帧数据就绪后 280ms 动画到「按 MediaItem 宽高 + EXIF 旋转换算的 contain 矩形」，
  结束后覆盖层/白底淡出、两栏淡入。
- 退出：`GlImageViewer.captureCurrentFrame()` 在 GL 线程 `glReadPixels` 截当前画面（并取图片实际绘制矩形，
  含缩放/平移），裁出图片区域；先让覆盖层与 GL 画面重合（避免白屏闪帧），下一帧隐藏 GL/两栏，
  260ms 缩回缩略图矩形后 `finish()`。
- 退化：外部大图模式、无缩略图信息、进入动画未完成即退出、已翻页到其它图片 → 直接 finish 不做转场。

**过程中修复的问题**：

- 退出时过渡 Bitmap 立即 `recycle()` 触发真机崩溃
  `Canvas: trying to use a recycled bitmap`（RenderThread 仍引用上一帧 display list），
  改为不主动回收、交给 GC；
- 退出先隐藏 GL 再放覆盖层会产生一帧白屏，改为「先放覆盖层（与 GL 重合）→ 下一帧隐藏 GL → 开始缩小」。

**真机验证（Redmi / Android 16）**：

- 打开：缩略图从格子位置放大至全屏图片区域，过程中两栏透明、结束后标题/副标题/底栏淡入，有中间帧可复现；
- 退出：图片从全屏位置缩小回缩略图位置后回到宫格，最终截图/`uiautomator` 确认已回到宫格；
- 翻页到下一张再返回：直接回宫格（不做错误位置的缩回）；再次点其它格子可正常重新播放；
- 相册详情页进入/退出正常；外部 VIEW_IMAGE 模式无转场且正常；快速点开立刻返回、连续进出均无崩溃、无残留覆盖层。

---

## 2026-10-28 修复：退出查看器仍会叠系统窗口动画

**背景（用户反馈）**：缩略图转场实现后，退出时还是有系统动画。

**原因**：查看器沿用 `Theme.Gallery`，主题自带 Activity 窗口进入/退出动画；只在
`finish()` 前调 `overridePendingTransition(0, 0)` 在 Android 14+（targetSdk 36）不可靠
（该 API 已废弃，系统优先使用 Activity Transition），所以覆盖层缩回缩略图后，窗口又播了一遍
默认的淡出/缩放；录屏逐帧可见「宫格与查看器叠加」的系统转场帧。

**修法**：

- 新增主题 `Theme.Gallery.Viewer`（`android:windowAnimationStyle = @null`，继承 `Theme.Gallery`
  以保留浅色/深色），并在 `main-ui/AndroidManifest.xml` 给 `ViewerActivity` 指定该主题；
- 代码补充 API 34+ 的 `overrideActivityTransition(...)`：
  - 查看器退出动画结束后 `overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)` + finish；
  - 三个宿主打开查看器后 `overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)`；
  - 仍保留 `overridePendingTransition(0, 0)` 兜底。

**真机验证（Redmi / Android 16）**：

- `screenrecord` 逐帧检查：退出时覆盖层（图片）缩小到缩略图位置后，下一帧直接是宫格，
  不再出现「宫格和查看器同时叠加」的系统淡出帧；
- 打开/进入转场、翻页后返回、外部模式、快速进出均正常、无崩溃。

---

## 2026-10-28 申请 MANAGE_MEDIA：删除改应用自定义弹窗（无权限时回退系统确认）

**背景（用户要求）**：申请 MANAGE_MEDIA 权限，删除不再弹系统确认框，改为应用自定义弹窗。

**权限事实（真机验证）**：

- 新增 `<uses-permission android:name="android.permission.MANAGE_MEDIA">`，`MainActivity` 启动时尝试 runtime 申请一次；
- 该权限为 signature/privileged，普通安装：
  - `adb shell pm grant com.senk.gallery android.permission.MANAGE_MEDIA` → **失败**
    （"not a changeable permission type"）；
  - `adb shell cmd appops set com.senk.gallery MANAGE_MEDIA allow` → 成功；此时 MediaProvider 的
    `createTrashRequest/createDeleteRequest` 系统确认界面会**直接放行**（不再可见）；
  - 但 appop 单独 allow 时应用直接 `update(is_trashed)` / `delete` 仍抛
    `RecoverableSecurityException`（MediaProvider 校验真实权限），因此直接操作必须带失败回退。

**实现**：

- `MediaManageAccess`：能力判断 = 真实 MANAGE_MEDIA 权限 **或** MANAGE_MEDIA appop allow；
  提供 `moveToTrash` / `restoreFromTrash` / `deletePermanently`（直接 ContentResolver 操作，
  `IS_TRASHED + DATE_EXPIRES=30天`）。
- `DeleteDialogs`：应用内危险确认弹窗（移到最近删除 / 彻底删除两种文案），复用 `GalleryDialog`。
- 三条删除链路支持“能力判断 → 应用自定义确认 → 直接操作 → **失败回退系统 request**”：
  - 多选删除（`SelectionActions`，照片页/相册详情页注入 `confirmDeleteWithoutConsent`）；
  - 查看器底栏删除（`ViewerActivity.deleteCurrent`）；
  - 最近删除页恢复/彻底删除/清空（`RecentlyDeletedActivity`）。
- 无能力（普通安装）时不显示任何新弹窗，静默沿用系统确认框，普通用户无感。
- 文档：ui-guide §5.1/§12.6（含能力矩阵）、verification 手测项、README、history。

**真机验证（Redmi / Android 16）**：

- appop allow：
  - 多选删除：点删除 → **应用自定义“删除/确定将 1 项移到最近删除吗”**（无系统框）→ 确认后
    静默成功、Toast「已移到最近删除」；
  - 查看器删除：同样应用自定义弹窗 → 确认后当前图消失、停留下一张、无系统框；
  - 最近删除：恢复直接成功无弹窗；彻底删除先弹应用危险确认，确认后静默删除；清空（3 项）
    同样应用确认后静默完成，回收站清空、相册页入口消失；
- appop default（模拟普通安装）：删除重新出现系统「要允许相册将此照片移到最近删除吗」确认框，
  应用自定义弹窗不出现（回退正确）；
- 结束测试后已把 appops 恢复为 default、测试副本全部彻底删除、回收站清空；无崩溃。
- 门禁：Debug/Release 构建、单测 25/25、lint 0 error/3 warning（ProtectedPermissions 已忽略）、颜色校验 31 色成对。

---

## 2026-11-01 缩略图宫格与相册页滑动越界回弹

**背景（用户要求）**：缩略图和相册页面实现滑动越界回弹。

**实现**：

- 新增 `BounceRecyclerView`（RecyclerView 子类）：
  - 关闭系统 overscroll（`OVER_SCROLL_NEVER`），避免自带 glow/stretch 与自定义回弹叠加；
  - 顶部继续下拉、底部继续上拉且累计位移超过 touchSlop 时进入回弹：
    内容跟手位移 = 手指位移 × 0.42，最大 88dp；
  - 松手 `ValueAnimator` 回 0，`OvershootInterpolator(1.35)` 产生轻微回弹；动画中再次按下会停止动画、
    从当前位置继续跟手；
  - 只位移 RecyclerView 自身 `translationY`，不改变真实滚动位置；空列表不触发。
- 接入范围：
  - `MediaGridView` 改为继承 `BounceRecyclerView` → 照片页/相册详情/选图/最近删除宫格全部生效；
  - 相册页 `fragment_albums.xml`、添加到相册 `activity_add_to_album.xml`、
    选图页相册 tab `activity_image_picker.xml` 的 RecyclerView 换成 `BounceRecyclerView`。
- 过程中问题：首版只在 `onInterceptTouchEvent` 判断边界，但宫格格子在部分场景不消费 DOWN，
  事件直接走 `onTouchEvent`，导致回弹不触发；补上 `onTouchEvent` 内的同一套判定后生效。

**真机验证（Redmi / Android 16）**：

- 照片宫格顶部下拉（MOVE 分段、按住截图）：首行 cells bounds 由 `y=360` 变为 `y=483`（跟手下移 123px），
  松手后回到 `y=360`；
- 照片宫格滚到底后继续上拉：首行可见 bounds 由 232 变 44（内容上移），松手复位；
- 相册页顶部下拉：`album_list` bounds `[0,0]` → `[0,123]`，松手回 `[0,0]`；
- 回归：相册页正常上滑滚动（封面位置变化）、照片点击打开查看器、长按多选后横向刷选（选中 4 格）
  均正常；无系统 glow/stretch、无崩溃。

---

## 2026-11-01 调整越界回弹：最大位移一屏、越拉阻力越大

**背景（用户要求）**：最大位移一屏，越拉阻力越大。

**实现**：

- 位移上限从固定 88dp 改为 **RecyclerView 自身高度（一屏）**；
- 跟手映射从「固定 0.42 系数线性累加」改为**指数阻尼**：
  `offset = max × (1 − e^(−1.1 × raw / max))`（raw = 越过边界后的累计手指位移）；
  斜率随 raw 增大而减小（越拉越沉），且 `offset` 恒 < max，一屏封顶；
- 方向支持顶部下拉（+）/底部上拉（−）；反向拖动会减少累计 raw；
- 关键修正：手指位移改用 **`MotionEvent.rawY`** 计算。首版用 `e.y`，而回弹本身在改
  RecyclerView 的 `translationY`，ViewGroup 坐标转换会让后续 `e.y` 的增量变小，
  形成“越拉越拉不动”的异常自阻尼（实测注入 1000px 只累计 ~525px）；改 rawY 后与公式一致。

**真机验证（Redmi / Android 16，照片宫格，首行格子 y=360）**：

- raw ≈ 974px：位移 ≈ 889px（首行 y=1249），松手回 360；
- raw ≈ 2174px：位移 ≈ 1602px（首行 y=1962），松手回 360；
- 位移/手指比例从 ≈0.91 降到 ≈0.74（同样增量下越拉位移增幅越小 → 阻力递增）；
- 位移最大 1602px < 一屏 2772px（公式上限为一屏）；
- 相册页、正常滚动/点击/多选刷选回归正常；无崩溃。
- 门禁：Debug/Release 构建、单测 25/25、lint 0 error/3 warning、颜色校验 31 色成对。

---

## 2026-12-07 新增设置页（主题 / 宫格列数 / 隐私 / 关于）

**背景（用户要求）**：开发一个设置页。确认范围为「显示 + 隐私 + 关于」，入口放在主界面标题栏「⋯」溢出菜单。

**实现**：

- 新增 `main-ui` 的 `GallerySettings`：SharedPreferences 文件 `gallery_settings`，键 `theme_mode`（`system` / `light` / `dark`）与 `grid_columns`（3 / 4 / 5）；缺省 / 非法值分别回退「跟随系统」与 4 列，旧版本无该文件、默认值即改动前行为，无需迁移；
- 新增 `main` 的 `SettingsActivity`：普通 toolbar + 滚动三组卡片；主题选择经 `AppCompatDelegate.setDefaultNightMode` 生效（会重建 Activity），冷启动由 `GalleryApp.onCreate()` 应用；宫格列数由 `PhotosFragment.onResume`、`AlbumDetailActivity`、`RecentlyDeletedActivity`、`ImagePickerActivity` 读取；
- `menu_main.xml` 新增 `action_settings`（`showAsAction=never`），多选态隐藏；溢出图标改为自绘 `ic_more_vert`，由 `MainActivity.applyMenuIconTint()` 随标题栏三态重新着色（否则照片页上划后深色图标压进深色遮罩看不见）；
- 隐私政策弹窗逻辑从 `PrivacyActivity` 抽成 `PrivacyPolicyDialog`，首启页与设置页共用；
- 顺带修正 `PrivacyActivity` / `RecentlyDeletedActivity` 的系统栏图标：改为按实际底色 `ThemeUtils.applySystemBarAppearance`，不再固定「浅底深图标」（应用内深色模式暴露了该问题）。

**真机验证（Redmi 25053RT47C / Android 17 / SDK 37 / 1280×2772）**：

- 照片页与相册页普通态「⋯」→「设置」均可进入；多选态溢出入口消失；
- 设置页三组显示正确：主题「跟随系统」、宫格「4 列」、版本「1.0.0.0」；
- 主题切「深色」：设置页与主界面 chrome 取色 `(28,27,31)`，状态栏/导航栏图标转浅色；切回「浅色」正常；`am force-stop` 后冷启动仍为深色；
- 宫格列数切 3：返回照片页首行格子变为 3 个（bounds 宽约 425px，`0/429/855` 起始），冷启动仍保持 3 列；已恢复为 4 列；
- 隐私政策弹窗从设置页打开正常（标题 + 可滚动正文 + 关闭按钮）；权限管理跳转 MIUI 应用信息页（`com.miui.securitycenter`）；
- 照片页上划后溢出图标为白色可见；`logcat -b crash` 无 `com.senk.gallery`；
- `run-as` 读取 `shared_prefs/gallery_settings.xml` 为 `theme_mode=system`、`grid_columns=4`（验证后已恢复默认）。

**门禁**：`:main:assembleArm64Debug` BUILD SUCCESSFUL；单元测试 **50/50**（设置页新增 `GallerySettingsTest` 5 个；同时包含主线智能分类的 20 个测试）；lint **0 error / 3 warning**（与基线同）；颜色校验 31 色成对、无悬空引用。

## 2026-12-07 智能分类（端侧 AI）

**背景（用户要求）**：相册页新增「智能分类」组，有分类结果时显示；使用端侧 AI 模型。

**实现**：

- 数据层 `core-data` 新增 `smart/*`：`SmartClassifyDb`（SQLite `gallery_smart_classify.db`）、`SmartClassifyStore`、`SmartClassifyManager`、`SmartCategory`（8 类精确标签映射）、`SmartClassifyPlanner`（纯函数增量计划）、`SmartImageLabeler` + `MlKitSmartImageLabeler`。
- Provider 新增 `category=smart` 与 `albums/smart/{category}`；`AlbumResolver` 用分类库组装类别行/内容，内容查询与收藏共用「>900 条内存分页」路径；`MediaSet.TYPE_SMART` + `SmartAlbum`。
- 扫描只在 `MainActivity` 前台且媒体权限已授予时进行（`onStart`/`onStop`），只处理照片；`loadThumbnail(320×320)` → ML Kit → 最高置信度标签精确映射；`date_modified` 增量、每轮 `pruneNotIn` 清理已删除、每 20 条事务落盘、30ms 节流；进度用进程内 `SharedFlow`，**不 notify 根 URI**，照片页不回顶。
- UI：`AlbumsFragment` 在「常用」之后、「我的相册」之前插入「智能分类」分区（仅非空类别）；卡片复用三列宫格卡；分类变化只重查 `CATEGORY_SMART`（避免「更多」分区全量 bucket 扫描），`refresh()` 增加 `refreshPending`/`smartRefreshPending` 防丢最后一批；`AlbumDetailActivity` 新增 smart 路由；分类库排除在自动备份/设备迁移外。
- 隐私/许可：ML Kit 只在隐私同意后的 `MainActivity` 初始化；模型 bundled、推理本地；**移除 ML Kit 自带的 `MlKitInitProvider`**（否则进程启动即初始化三方 SDK），改为首次扫描手动 `MlKit.initialize()`；隐私政策与 `THIRD_PARTY_NOTICES.md` 增加端侧分类说明与 ML Kit 匿名指标披露。顺手修正隐私政策中「收藏写回系统媒体库」的过期表述（实际是应用内自建 SQLite 库）。

**端侧引擎评估（ML Kit vs TFLite）**：

| 项 | ML Kit `image-labeling:17.0.9` | TFLite / LiteRT |
|---|---|---|
| 模型方式 | bundled（AAR 2,487,304B + 内置模型 3,042,638B） | 需自备 `.tflite` + 标签；TF Hub MobileNetV3-Small float 模型 10,221,882B、内嵌 `labels.txt` 10,484B |
| 运行时 | AAR 内含 `libmlkitcommonpipeline.so` 10,989,136B（arm64） | `org.tensorflow:tensorflow-lite:2.17.0` 是 relocation POM（指向 `com.google.ai.edge.litert:litert`）；可用 `2.16.1` AAR 6,230,530B 或 LiteRT 1.0.1 AAR 6,487,444B |
| APK 增量 | arm64 Debug clean build 41,107,944 → 57,703,414B，**+16,595,470B（约 16.6MB）** | 运行时 + float 模型估算约 +16MB（与 ML Kit 相近）；量化模型可更小，但本次未取得/验证 |
| 标签覆盖 | 内置 400 标签直接覆盖 8 类（`Person` / `Hot dog` / `Screenshot` 等） | ImageNet 1001 标签需另建精确映射与预处理 |
| 隐私/许可 | Google 专有，会发送匿名性能/使用指标（不含照片） | Apache-2.0 运行时、无指标；模型许可需核验 |
| 准确率 | 基础链路已真机验证；准确率未测（无标注样本集） | 未测（无设备） |

**选择**：按方案既定回退规则选 **ML Kit**。原因：TFLite 在可用模型下体积与 ML Kit 相近、没有准确率证据、需要额外预处理/标签映射；ML Kit 内置标签表与本项目 8 类直接对应且已构建通过。TFLite 不再作为本次交付依赖；`SmartImageLabeler` 抽象保留，后续若采用量化模型并在真机通过准确率/体积门槛，可替换适配器。

**门禁与验证**：

- `:main:assembleArm64Debug` 通过；`core-data:testDebugUnitTest` 新增 `SmartCategoryTest` 15 + `SmartClassifyPlannerTest` 5，全量 **45/45** 通过；
- `:main:lintArm64Debug` 0 error / 3 warning（离线；在线时另有版本检查类告警，按文件位置排除），无本次改动新增项；
- `scripts/check-color-pairs.py`：31 色成对，无悬空引用；
- **真机验证（25053RT47C / Android 17 / SDK 37）**：安装 arm64 Debug 后启动正常；扫描 `candidates=250`、`labeled=250`、`failed=0`（库内 250 张图片、7 个视频，分类结果 250/250 均为图片、0 个视频）。分类库计数：风景 55、建筑 45、动物 42、文档 39、人物 22、植物 16、车辆 16、美食 5、未命中 10。相册页实测分区顺序「常用 → 智能分类 → 我的相册 → 更多」，8 个类别名与计数和分类库一致；点「人物」进入详情，标题「人物」、22 个格子。重启后 `pending=0`（不重复识别）；删除分类库后重新扫描 `pending=250`。照片页滚动到中部（首个可见格 2026-10-01 19:36）后保持分类扫描，前后首格日期与 bounds 完全不变——分类通知未触发照片页回顶。`logcat -b crash` 无本应用记录；移除 `MlKitInitProvider` 后手动 `MlKit.initialize()` 的实际扫描链路正常。
- **仍未验证**：分类准确率（无标注样本集，DB 内可见个别标签误判，如 `Dress`→建筑、`Glasses`→人物）、无 GMS/其它 ROM/ABI、空库时隐藏分区的运行时表现（代码路径 `counts.isEmpty()` 已保证）、首次同意前不初始化（Manifest 已静态复核 Provider 0 处）、功耗/温度。列入 [backlog](backlog.md) 待验证，不写成已通过。

**已知限制**：只对照片、只在前台扫描；首次大库需数分钟；类别计数在下一轮 prune 前可能短暂偏大；无手动纠正/反馈；选图页/添加到页不把智能类别作为来源；ML Kit 会发送匿名指标。


---

## 2026-12-07 同步主线（智能分类）并增加智能分类开关

**背景（用户要求）**：同步主线代码，并给智能分类增加开关。

**同步**：主线 `7da3134 feat(core-data): 相册页智能分类（端侧 ML Kit）` 已包含完整端侧分类链路与相册页分区。本地设置页分支（`feat(ui): 设置页…`）rebase 到该提交上；冲突集中在 `docs/backlog.md` / `docs/history.md` / `docs/ui-guide.md` / `docs/verification.md`，按「两份内容都保留 + 测试/颜色计数取合并后值」解决：设置页分区与智能分类分区并列，单测 45 → 51，颜色 31 → 33（新增两个开关 ColorStateList）。

**实现**：

- `GallerySettings` 新增 `smart_classify_enabled`（缺省 **true**，保持主线行为）与 `shouldRunSmartClassify(enabled, hasMediaPermission)` 纯函数，统一「开关 + 媒体权限」门控；
- 设置页「显示」组新增 `MaterialSwitch`：标题「智能分类」+ 说明「在相册页按照片内容自动分类（设备本地处理）」；整行可点，开关切换即写入 prefs。轨道/拇指用 `settings_switch_track` / `settings_switch_thumb` 两个 ColorStateList（品牌主色 + 分隔线色 + 主色内容色），深浅色自动适配；
- `MainActivity`：`onStart` 与权限授予回调改用 `shouldRunSmartClassify` 门控；`onResume` 检测开关变化——关闭时 `SmartClassifyManager.pause()`、开启时按权限重启扫描，并刷新相册页分区；
- `AlbumsFragment`：开关关闭时完整刷新不查询 `CATEGORY_SMART`、分类批次通知只清空分区（不重查）；重新打开后按最近一次分类结果恢复显示；
- 隐私政策在「照片与视频」段落补充「可在设置页的『智能分类』开关中随时关闭」。

**真机验证（Redmi 25053RT47C / Android 17 / SDK 37 / 1280×2772）**：

- 默认开关打开：相册页「智能分类」分区与 8 个类别正常显示；设置页开关为选中态（截图确认蓝色轨道 + 白色拇指）；
- 关闭：`gallery_settings.xml` 写入 `smart_classify_enabled=false`；返回相册页后「智能分类」标题与卡片消失；`logcat -s SmartClassify` 不再出现新的 `scan start`；
- 关闭状态 `am force-stop` 冷启动：相册页仍无智能分类分区，`SmartClassify` 日志为空（未初始化/未扫描）；
- 重新打开：分类分区立即恢复（复用已有分类库），日志出现 `scan start: candidates=250, pending=0`（不重复识别）；
- `adb logcat -d -b crash | grep senk` 无本应用记录。

**门禁**：`:main:assembleArm64Debug` BUILD SUCCESSFUL；单元测试 **51/51**（新增 `GallerySettingsTest` 的门控用例，设置页测试共 6 个）；lint **0 error / 3 warning**；颜色校验 **33 色成对**、无悬空引用。
