# 验证方法与判据

本文件规定「改完怎么验」：门禁组合、静态检查、真机流程、GL/宫格专项判据，以及本机基线数据。长期结论与根因记录在 [开发史](history.md)；证据文件放在本机 `verification-reports/`（已在 `.gitignore` 中排除，不进版本库）。

## 1. 最小门禁（每次改动）

```bash
./gradlew :main:assembleArm64Debug --offline       # 编译通过（真机默认目标；全变体用 :main:assembleDebug）
./gradlew :main:testDebugUnitTest \
          :main-ui:testDebugUnitTest \
          :core-data:testDebugUnitTest \
          :common-util:testDebugUnitTest --offline # 单元测试
./gradlew :main:lintArm64Debug --offline           # lint
python scripts/check-color-pairs.py                # 颜色成对 + 悬空引用
```

发布前再加 `:main:assembleRelease`（含签名）与冷编译（`--stop` + `clean` + `--no-build-cache`）。

CI（推送 GitHub 自动运行，见 [构建与发布 §9](build-and-release.md)）执行的是本节的子集：wrapper 校验 → `:main:assembleArm64Debug` → 单元测试 → 颜色校验 → 上传 APK；**lint / Release / 冷编译 / 真机手测仍按本地门禁执行**，CI 绿灯不等于全部通过。

**通过线**（2026-10-19 基线；数值可随环境漂移，判断时看「规则 + 位置」而非总数）：

| 项 | 通过线 |
|---|---|
| 构建 | BUILD SUCCESSFUL，冷编译任务真实执行 |
| 单元测试 | **51/51** 全绿（2026-12-07 基线；见 §2） |
| lint | **0 error** / 3 warning（2026-10-19 基线：`UnusedResources` ×1、`UselessParent` ×2，均为历史遗留）；无「与本次改动相关」的新条目 |
| 颜色校验 | `OK —— 33 个颜色全部成对定义，且无悬空引用。`（新增颜色/状态列表时总数会变，以脚本输出为准） |
| 崩溃 | `adb logcat -d -b crash` 中无 `com.senk.gallery` |

lint 的版本检查类告警（`GradleDependency` / `NewerVersionAvailable`）会随联网查 Maven 新版而漂移，凡出现在 `libs.versions.toml` 的此类条目与代码改动无因果关系，按「文件位置」排除。

## 2. 单元测试清单

| 测试 | 模块 | 数量 | 覆盖 |
|---|---|---|---|
| `XmpParserTest` | core-data | 8 | 动态照片标记（`GCamera:MotionPhoto` / `MicroVideo`）、非动态照片反例、`Container:Item` 的 `Item:Length` 提取、旧格式 `MicroVideoOffset`、缺标记返回 0、`GPano` 全景、尺寸兜底 `isPanoramaBySize` |
| `SmartCategoryTest` | core-data | 15 | 8 类标签映射、`Hot dog` 不误归动物、大小写、低置信度忽略、最高置信度胜出、未知/空标签返回 null、code 查表 |
| `SmartClassifyPlannerTest` | core-data | 5 | 未知 id 待识别、未变化跳过、`date_modified` 变化重新识别、候选顺序保持、空候选 |
| `CoordConverterTest` | common-util | 4 | 上海/深圳/北京 WGS-84→GCJ-02 数值（1e-6 容差）、境外坐标保持不变 |
| `SelectionStateTest` | main-ui | 9 | 多选状态机：进入/退出、点击切换与点选顺序、`maxCount` 上限、全选、按 id 过滤旧条目、监听器通知与异常隔离 |
| `GallerySettingsTest` | main-ui | 6 | 设置读取校验：宫格列数默认 / 合法 / 非法回退，主题字符串解析与未知值回退「跟随系统」，智能分类门控（开关 + 权限） |
| `ExampleUnitTest` × 4 | 4 模块 | 4 | 模板占位（工程脚手架，无业务断言） |

共 **51** 个 `@Test`。当前 **没有连接仪器（instrumentation）测试与 UI 自动化测试**；UI 行为靠 §4 真机手测 + §5/§6 判据。

## 3. 静态检查：颜色成对（`scripts/check-color-pairs.py`）

- 逐模块（`main`、`main-ui`）比对 `values/colors.xml` 与 `values-night/colors.xml` 名字集合：缺 night → 报错；night 多出 → 报错（拼写错误）。
- 扫描 `res/` + `java/` 的 `.xml/.kt/.java`，`@color/xxx` 引用必须都有定义（改名未收尾的兜底）。
- `res/color/` 的 ColorStateList 不需要 night 版（内部状态色各自成对即可）。
- 通过输出行见 §1 通过线；规范细节见 [主题与颜色规范](theme.md)。

## 4. 真机端到端流程

```bash
ADB=/d/Programs/Android/Sdk/platform-tools/adb.exe   # 本机；其它机器按 SDK 位置调整
cd /d/Documents/Programming/src/Android/Gallery

# 安装（产物名见 build-and-release.md；真机 arm64 / 模拟器 x86_64）
$ADB install -r main/build/outputs/apk/arm64/debug/SenkGallery-Debug-arm64-v8a.apk

# 模拟首启（清空同意状态与权限）
$ADB shell pm clear com.senk.gallery
$ADB shell am start -n com.senk.gallery/.PrivacyActivity

# 深色模式切换（观察主题适配）
$ADB shell cmd uimode night yes     # / no

# 崩溃检查
$ADB logcat -d -b crash | grep senk
```

**截图铁律：不要用 `/sdcard` 中转。** `adb shell screencap -p /sdcard/xxx.png` 会写入 MediaStore → 触发照片页 `ContentObserver` → `loadPage(reset = true)` → `scrollToTop()`，**每截一张图就把宫格弹回顶部**。截图与 `uiautomator dump` 一律走 `/data/local/tmp`（不进媒体库）：

```bash
$ADB shell screencap -p /data/local/tmp/_s.png
$ADB pull /data/local/tmp/_s.png ./screenshots/xxx.png
$ADB shell rm /data/local/tmp/_s.png
```

**界面状态检查**：

- `uiautomator dump` 可取 View 的真实 bounds。**宫格已改为 View**：每格 `resource-id=…/media_cell_root`、`content-desc=「照片/视频，时间，已选/未选」`、多选态 `checkable=true`；`photo_grid`/`album_grid` 是 `RecyclerView`。
- 仍不在 dump 里的：渐变遮罩（纯 `View`、无 contentDescription）、**查看器/视频的 GL 画面**。判定「照片页是否已上划」用「与静止截图对比标题条亮度」；查看器/视频布局用截图逐像素判断（见 §5）。
- `monkey` 拉起应用前先 `am force-stop`：否则会把上次遗留的查看器带到前台。

**外部调用验证（debug APK 内置测试壳）**：

```bash
# 选图（多选）：本应用内模拟“第三方调用方”走真实路由，随后在 UI 里选 2 张并点「完成」
$ADB shell am start -n com.senk.gallery/.debug.ExternalClientDebugActivity \
  --es mode pick --ez allow_multiple true
$ADB logcat -d -s ExternalClientDebug -s GalleryExternal   # 期望：picker result ids=N proxies=N；uri[i] query ok/openInputStream ok

# 外部大图：用本应用媒体库第一张图走 VIEW_IMAGE
$ADB shell am start -n com.senk.gallery/.debug.ExternalClientDebugActivity --es mode view

# 纯外部入口（不需要测试壳，验证 exported 路由）
$ADB shell am start -a com.senk.gallery.action.PICK_IMAGE --ez com.senk.gallery.extra.ALLOW_MULTIPLE true
$ADB shell am start -a com.senk.gallery.action.VIEW_IMAGE \
  -d content://media/external/images/media/<id> --grant-read-uri-permission
```

> 注意：**VIEW_IMAGE 的 intent-filter 必须带 `scheme + host + mimeType`**（`main` Manifest 已配置）。只写 `scheme` 时带 data 的隐式 Intent 无法匹配（真机实测 `ActivityNotFoundException`）；PICK_IMAGE 没有 data，必须留在**不带 data** 的独立 filter 里。

**手测清单**（当前版本应全部正常、无崩溃）：

- 隐私首启页（退出、链接、同意、二次启动不再显示）
- 照片 Tab：View 宫格、滚动流畅、标题栏渐变、点击进查看器、空态
- **标题栏三态回归**：上划照片页 → 切到相册页 → 切回照片页，应为「上划态」（白字 + 渐变遮罩 + 状态栏透出）；在顶部时同样切页往返，应为「静止态」（主题色字 + 无遮罩 + 不透明状态栏）；从查看器返回同样按实际滚动位置恢复
- 相册 Tab：常用 / 我的相册（新建、长按删除）/ 更多；相册详情页宫格 + 上划 chrome
- 自建相册「添加」：进入自建相册详情 → 标题栏出现 `[添加 +]`（系统/目录/三方相册无此按钮）→ 点添加进选图页：底部应为「已选择 N 项」（N = 相册现有成员数）、对应缩略图已勾选；取消勾选 1 张 + 新勾选 1 张 → 完成后相册计数不变但成员已替换；只取消勾选 → 成员减少；被移除的是封面时相册页封面改为成员兜底（不显示灰块）；无变化时提示「没有变化」；取消选图页返回 → 相册不变
- 新建相册 → 选图：相册页「新建相册」输入名称后应打开选图页（标题「选择照片和视频」、多选、无数量上限），可选图片与视频；完成后面板回到该相册详情且计数正确；在选图页取消时保留空相册（0 项）并回到相册页
- 多选：标题栏「多选」/长按进入、选择框、标题计数、全选、返回退出、胶囊导航隐藏、四个动作（分享/收藏/添加到/删除）；删除走系统"最近删除"确认，**收藏不弹系统授权**（写入应用内自建库）
- 全选切换（2026-10-23 修复）：照片页/相册详情页/最近删除页点多选 → 点「全选」→ 当前已加载条目全部勾选、标题「已选择 N 项」、菜单文案变「取消全选」→ **再次点击应清空全部勾选并保持多选态**（标题「已选择 0 项」、底部胶囊/动作栏仍在、不再显示「取消全选」）；取消全选后点单个格子再点一次，仍按原逻辑自动退出多选
- 冷启动全选全部（2026-10-23 修复）：**冷启动后不滑动**，进入多选直接点「全选」→ 应自动加载剩余分页并显示「已选择 <总数> 项」（如 248 项，而非首屏 200 项），按钮变「取消全选」；再次点击清空；相册详情页/最近删除页同样按数据源全量选中
- 未选择任何项时菜单禁用（2026-10-23）：进入多选但 0 项时，底部动作菜单置灰（`enabled=false`）、点分享/收藏/添加到/删除**无任何反应且不弹 Toast、不弹系统授权框**；选择 1 项后动作恢复可点击；照片页 / 相册详情页 / 最近删除页（恢复/彻底删除）三处一致；点击置灰按钮不会穿透到宫格导致误选
- 多选滑动选择（刷选）：多选态下横向从第 1 格拖到第 4 格 → 4 格选中；起点已选时横向拖动 → 划过的格子取消；斜向跨行拖动可跨多行；**纵向拖动仍应滚动列表且不改变已选**；快速滑动不漏格；手指到上下边缘自动滚动；非多选态横向拖动不影响滚动/点击
- 缩略图贴屏幕边缘（2026-10-25）：照片页/相册详情页/选图页/相册页宫格的首列格子左边应贴屏幕左边缘（bounds x=0）、末列右边贴右边缘（x=屏宽），首行上边、末行下边同样无外边距；**行与行、列与列之间仍保留约 1.5dp 间隙**；空态占位不受影响；滚动到底时最后一行不被多余外边距顶起
- 越界回弹（2026-11-01）：照片宫格/相册详情/选图/最近删除宫格与相册页、添加到相册/选图相册列表：在顶部继续向下拉 → 内容跟手下移（截图/`uiautomator` 首行 bounds 下移），**位移上限一屏高度（RecyclerView 高度）**；**越拉阻力越大**（同样增量下位移增幅逐渐变小，可用不同拉距对比 `bounds`）；松手弹回原位；滚到底继续向上拉 → 内容上移，松手归位；中部正常滚动、点击打开、长按多选、横向刷选均不受影响；空列表不触发；无系统 glow/stretch 叠加
- 多选动作栏（悬浮胶囊）：进入多选时底部动作栏为居中悬浮胶囊（圆角=高度一半、底部留 16dp + 导航栏外边距，不占满整行）；进入瞬间可见由底部中央小圆横向展开成胶囊（宽度动画 + 图标文字延迟淡入），退出反向收缩隐藏；4 个动作均可点击（分享/收藏/添加到/删除）；相册详情页同样生效；「最近删除」页的两动作栏仍是整行样式（未改为胶囊）
- 照片页进入多选的先后顺序：点「多选」后底部胶囊导航**先下滑隐藏**，隐藏完成后多选菜单才开始「圆 → 胶囊」展开（截图中可看到「导航已消失、菜单尚未出现」的中间帧，不应同时播放）；退出多选时菜单先收起、再滑入胶囊导航；快速进出无残留/无卡死
- 长按不松手刷选：在多选未激活时长按一格**保持手指不抬起**，继续横向/纵向拖动 → 应直接进入多选并按「批量选中」刷过格子（方向不限），松手后计数正确；松手后再拖则按普通「横向刷选、纵向滚动」规则
- 最近删除：多选删除若干项 → 相册页**最底部（更多之后）**出现无封面的「最近删除 N 项」入口 → 进入页面：缩略图可显示、多选/全选可用；「恢复」走系统确认后条目回到相册、计数减少；「彻底删除」走系统确认后从回收站移除；溢出菜单「清空」先二次确认再走系统授权；回收站空后入口消失；查看器能从最近删除进入并翻页
- 收藏删除标记：收藏 1–2 张 → 删除这些媒体（进回收站）→ 相册页「收藏」应**消失或只保留仍可见的条目**（不出现灰封面、点进去不空白）、`favorites` 表中对应行 `is_trashed = 1`；从最近删除恢复后「收藏」重新出现且计数恢复、标记回 0；彻底删除后收藏行被移除
- 收藏存储（SQLite）：收藏 1 张 → `am force-stop` 重启 → 计数保持；`run-as` 拉取 `databases/gallery_favorites.db` 可看到 `favorites` 表与记录；自建相册（SharedPreferences 存储）不受影响；旧 SharedPreferences 收藏数据不兼容（开发期换方案，直接丢弃）
- 添加到：自建相册逻辑加入、相机/文件夹相册物理复制（进度、结果、相册计数变化）
- 统一对话框（`GalleryDialog`）：新建相册输入弹窗、相册删除确认、最近删除「清空」确认、隐私政策正文、添加到复制进度均应显示 28dp 圆角卡片 + 胶囊按钮（取消=中性灰、确认=品牌蓝、危险操作=红色）；深色模式下成对适配；输入型弹窗自动聚焦并弹出键盘、键盘「完成」等同确定、重名时错误显示在输入框下方且弹窗不关闭；点外部/返回键可关闭（进度弹窗除外）
- 设置页（2026-12-07）：照片页 / 相册页普通态标题栏「⋯」→「设置」；上划照片页后溢出图标为白色可见；多选态入口消失；设置页显示「显示 / 隐私 / 关于」三组，主题摘要、列数摘要、版本号正确；主题切换三种选项，主界面 / 设置页 / 隐私页 / 最近删除页 / 查看器 / 播放器均按新主题显示，冷启动保持；宫格列数切 3 / 5 后返回照片页立即变化，相册详情 / 最近删除 / 选图页使用新列数；智能分类开关关闭后相册页「智能分类」分区消失、重新打开后恢复，冷启动保持；隐私政策弹窗可滚动、可关闭；权限管理跳系统应用详情；版本号与 `dumpsys package com.senk.gallery | grep versionName` 一致
- 选图页：外部 PICK_IMAGE 进入、单选/多选/上限、照片/相册双 tab、相册内分类进出、完成回传
- 外部大图：VIEW_IMAGE 打开、退出无崩溃；外部调用测试壳的代理 URI 可读
- 查看器：翻页 / 沉浸 / 上划详情面板 / EXIF / 地图卡片 / 逆地理编码 / 收藏（应用内自建库，不弹系统授权）
- 缩略图 ⇄ 大图 转场（2026-10-27）：照片页/相册详情页/最近删除页点缩略图 → 图片应从该格子位置放大展开到全屏图片区域（标题栏/底栏随后淡入），不能白屏闪一下；返回键/标题栏返回 → 当前图片从全屏位置**缩小回到原缩略图位置**后回到宫格；翻页到别的图片再返回 → 直接回到宫格（不做错误位置的缩回）；外部大图模式无转场；快速点开立刻返回不崩溃、无残留覆盖层；退出后用 `uiautomator`/截图确认已回到宫格且宫格可正常再次点开
- 退出无系统动画（2026-10-28）：覆盖层缩回缩略图后应**直接**回到宫格，不能再出现系统默认的窗口淡出/缩放/滑动；录屏逐帧检查不应出现「宫格与查看器同时叠着」的系统转场帧；打开同理不应有系统窗口动画
- MANAGE_MEDIA 免确认删除（2026-10-28）：
  - 有 appop allow（`adb shell cmd appops set com.senk.gallery MANAGE_MEDIA allow`）时：多选删除 / 查看器删除应先弹**应用自定义危险确认弹窗**（标题「删除」+ 数量文案），确认后直接移入最近删除且**不再出现系统确认框**；最近删除「恢复」直接成功；「彻底删除 / 清空」先弹应用危险确认后直接删除；
  - appop 为 default（普通安装）时：删除仍弹原系统确认框，应用自定义弹窗不出现；恢复/彻底删除同样回退系统确认；
  - 权限真授予（特权/系统签名包）时直接 update/delete 成功，不触发系统 request；
  - 快速连续删除、系统弹窗取消、回收站清空后入口消失均正常，无崩溃
- 查看器沉浸收放动画（2026-10-23）：单击进入沉浸 → 标题栏应**向上滑出**、底部菜单**向下滑出**（不是瞬间消失），结束后两栏不可见；再次单击退出 → 标题栏从上方滑回、底部菜单从下方滑回；**退出后标题与底栏图标必须正常渲染**（不能只看到白色栏底/空白，必要时开合面板或翻页也不应才出现）；快速连点/动画中再点不跳变、无残影；动画结束后 banner 区无白块、背景为媒体 scrim；上划开面板时两栏动画被面板接管、无叠加错位
- 查看器标题栏与底栏（2026-10-21 改动）：大标题只显示日期（如「2026年10月19日」，不含时间）；副标题为「08:49」或「08:49 · 重庆市 渝北区」（有 EXIF 定位且逆地理编码成功时）；标题栏右侧「详情」打开面板（底栏无详情按钮）；底栏依次为 分享 / 收藏 / 删除；删除走系统「移到最近删除」确认后当前图消失、停留在下一张（全部删完则关闭查看器）、收藏相册相应刷新；外部大图模式只保留分享、无详情/删除入口
- 查看器沉浸态面板（2026-10-20 回归）：非沉浸上划 → 面板正常展开；单击进沉浸后再上划 → 应**先退出沉浸并展开可见面板**（不再出现「面板看不见、底部区域却能点到地图卡片」）；面板展开时点地图卡片才跳 `PhotoMapActivity`；沉浸中单击切回非沉浸；进入沉浸前若面板未关，不残留不可见面板
- 视频播放（控制栏、自动隐藏、横屏）/ 动态照片长按播放
- 深色模式抽查：照片页（静止/上划/多选）、相册页、选图页、添加到页、设置页、隐私页、最近删除页（状态栏/导航栏图标按实际底色可辨）

**智能分类专项（2026-12-07）**：

```bash
ADB=/d/Programs/Android/Sdk/platform-tools/adb.exe
# 清空数据与权限，重新走同意页/授权；等待相册页出现「智能分类」
$ADB shell pm clear com.senk.gallery
$ADB shell am start -n com.senk.gallery/.PrivacyActivity

# Provider 非 exported：借应用 UID 查询分类行/类别内容
$ADB shell run-as com.senk.gallery content query \\
  --uri 'content://com.senk.gallery.data.provider/albums?category=smart' \\
  --projection album_name:item_count
$ADB shell run-as com.senk.gallery content query \\
  --uri 'content://com.senk.gallery.data.provider/albums/smart/person' \\
  --projection display_name

# 分类库直读（可选）
$ADB shell run-as com.senk.gallery cat databases/gallery_smart_classify.db > /tmp/smart.db
python - <<'PY'
import sqlite3
c = sqlite3.connect('/tmp/smart.db')
print(c.execute("select category, count(*) from classification group by category").fetchall())
PY

# 扫描日志（批次/结束统计；不含照片内容）
$ADB logcat -s SmartClassify
```

判据：
1. 无分类结果（全新安装/清空数据）时，相册页**不出现**「智能分类」标题与卡片。
2. 出现结果后，分区顺序为「常用 → 智能分类 → 我的相册 → 更多 → 最近删除」；只显示非空类别。
3. 点击类别进入相册详情，标题为类别中文名；宫格分页/多选分享/收藏/删除正常；视频不出现在任何类别。
4. 在照片页滚动到中部，保持扫描/分类刷新，再切到相册页并切回照片页：照片页**不应回顶**（分类通知不走根 URI）。
5. 杀进程重启：不重复全量识别（`SmartClassify` 日志的 `candidates/pending` 可对照）；删除一张已分类照片后，下一轮扫描计数收敛。
6. 飞行模式下安装后分类仍可进行（模型 bundled）。
7. `adb logcat -d -b crash | grep senk` 无本应用崩溃。
8. 隐私：未同意时不初始化 ML Kit；Manifest 中 `MlKitInitProvider` 已移除，`MlKit.initialize()` 只在媒体权限授予后的首次扫描中调用（代码/合并 Manifest 复核）。
9. 设置页「智能分类」开关关闭后：相册页不出现「智能分类」标题与卡片；`SmartClassify` 日志不再出现新的 `scan start`；冷启动保持关闭；重新打开后分区恢复、按增量继续扫描（已分类结果保留）。

> **真机验证（2026-12-07，25053RT47C / Android 17 / SDK 37）**：安装 arm64 Debug 后启动正常；`candidates=250, labeled=250, failed=0`（库内 250 张图片、7 个视频；分类结果 250/250 为图片、0 个视频）；相册页实测分区顺序「常用 → 智能分类 → 我的相册 → 更多」，8 个类别名/计数与分类库一致（风景 55、建筑 45、动物 42、文档 39、人物 22、植物 16、车辆 16、美食 5、未命中 10）；点「人物」进入详情标题「人物」、22 个格子；重启 `pending=0`，删库后 `pending=250`；扫描期间照片页滚动位置不变；`logcat -b crash` 无本应用记录；移除 `MlKitInitProvider` 后手动 `MlKit.initialize()` 的扫描链路正常。**未验证**：分类准确率（无标注样本集）、无 GMS/其它 ROM/ABI、空库隐藏分区的运行时表现（代码路径保证）、首次同意前不初始化（Manifest 静态复核）、功耗/温度。

## 5. GL 专项验证（查看器 / 视频）

1. **GL 画面只能通过截图验证**（不在 View 树）；需要「文字 vs 内容」这类判断时，用**纯白像素计数**这类结构性指标，而不是最大值/均值。
2. **改渐变/遮罩时，先临时屏蔽渐变再验证布局**（硬性约定）：把 `ToolbarScrimDrawable.START_ALPHA` 临时改 `0x00` 重建——
   - 屏蔽后顶部仍纯白 → 布局/边距问题（查宫格 `setContentInsets` / 覆盖层 insets）；
   - 屏蔽后能看到缩略图 → 布局正确，剩下只是渐变观感。
   顺序：① 屏蔽验证布局 → ② 恢复渐变调观感 → ③ 移除临时代码并确认无残留。
3. **不屏蔽时的辅助判据**：同一高度取**多个 x**，取值**互不相同**才说明有图像内容透出；只取单点或完全一致不足以区分「被压平」与「真的空白」。
4. **沉浸/详情面板/播放器控制栏**：这些是窗口层 View 叠在 GL 上，布局用 dump + 截图；GL 画面本身用截图判。

## 6. View 宫格 / 多选专项判据

- 无障碍（结构化）：`uiautomator dump` 中 `media_cell_root` 数量 = 可见格数；每个节点 `content-desc` 非空；多选态 `checkable=true` 且选中格 `checked=true`。
- 铺满式布局：照片页静止时首行格子 `bounds.top ≈ 状态栏 + actionBarSize`（本机 360px）；滚到底时最后一行底边 ≈ `屏高 − bottomPadding`（胶囊 234 + 导航栏 52 = 286 → 2486；相册详情页 2720）。
- 标题栏渐变：与静止截图对比标题条亮度；不屏蔽渐变时同高度多 x 取样应互不相同。
- 多选：进入后标题文本 =「已选择 N 项」、胶囊导航不可见、动作栏可见；选中/取消时标题计数同步；退出后恢复应用标题与胶囊导航。
- 深色模式：宫格底色、标题栏、选择框、动作栏均使用 `values-night` 色板（肉眼/截图抽查，无白块或黑字压黑底）。

## 7. 本机基线数据（Redmi 25053RT47C / Android 16 / 1280×2772 / density 520 / 手势导航）

用于对照，换设备后数值会变（状态栏 152px、`actionBarSize` 208px、系统导航栏 52px）：

| 场景 | 判据 | 基线 |
|---|---|---|
| 照片页静止（浅色） | 顶部取色 | `y=0..355` = `255`（标题栏区域）；首行缩略图从 `y≈360` 开始 |
| 照片页静止（深色） | 顶部取色 | `y=2..355` = `(28,27,31)` |
| 上划后 | 同高度多 x 取样 | 取值互不相同（有照片内容）；遮罩自顶部最深向下递减 |
| 滚到底 | 最后一行底边 | 照片页 `2486`（= 2772 − 286：胶囊占位 234 + 系统导航栏 52）；相册详情页 `2720`（= 2772 − 52） |
| 相册页 | 顶部 | 始终 `255`（白底标题栏，不受上划影响） |
| 相册详情页静止 | 顶部取色 | `y=0..355` = `255`，首行缩略图 `y≈400` |
| 多选动作栏 | 高度 | 64dp ≈ 208px（内容）+ 系统导航栏 inset；照片页多选时宫格 bottomPadding = 208 + 52 |
| 添加到页 / 选图页 | 顶部 | 标题栏 bounds `top = 状态栏高度`（152），内容不被系统栏压住 |

历史各轮实测数据（构建耗时、APK 体积、像素差值、WCAG 对比度等）记录在 [开发史](history.md) 对应条目。

## 8. 验证产物归档

- 本机 `verification-reports/`：构建/测试/lint 日志、真机截图、一次性报告与脚本。**不进版本库**，重新生成方法见该目录 `README.md`。
- 进入版本库的是「长期有效」结论：判据写在本文件，根因与数据写进 [开发史](history.md)；未覆盖项汇总在 [暂缓项与已知限制](backlog.md)。

## 9. 当前未覆盖（勿当作通过）

- 无仪器测试 / UI 自动化；全程手工 + 脚本辅助。
- 仅在一台 Redmi / Android 16 真机 + Android 16 x86_64 模拟器上验证过；其它 ROM 的状态栏高度、`actionBarSize`、系统导航栏取值都会改变 §7 的数值。
- 横屏、平板/折叠屏、`fontScale > 1`、地图页深色模式等场景未覆盖，见 [backlog](backlog.md)。
- 真实第三方 APK 的外部调用未验证（本应用内测试壳只能模拟到同 UID 调用）；跨应用 URI 授权时效未压测。
- 添加到/复制的异常边界（磁盘满、超大视频、并发写入、系统媒体库去重差异）未压测。
