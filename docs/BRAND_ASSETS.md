# 「推了么」品牌资产与自定义组件

> 归属：品牌视觉 / 自定义组件（task-2，owner: visual；第二轮启动器图标重做 task-7，owner: visual-r2）
> 关联基线：[DESIGN_SYSTEM.md](DESIGN_SYSTEM.md)
> 气质：凌晨两点还亮着的车库仪表台 —— 深夜车库、琥珀=还在等、电光蓝=推了/确认、雷达扫描、克制而精确。
> **非官方声明**：本应用是粉丝自制的等待工具，不冒充官方界面，不使用比亚迪官方 Logo（包括官方红色椭圆标）、官方字体或官方图片；下列资产均为自制。V2 启动器图标里的 **BYD** 是原创的排版式字标（Barlow Condensed ExtraBold 栅格化 / 转曲，该字体以 SIL OFL 1.1 随 App 分发）；蓝色胶囊 + 深墨字 + 超大 OTA + 雷达环是全新构图，并非官方标识。

> **归档说明（2026-12-29 最终打包后补）**：最终 `clean` 构建清掉了 `app/build/brand-preview/`（包括辅助预览图、`gen_icon_v2.py`、旧 V1 归档和生成期 `_deps`）。当前稳定保留的预览是 [icon-v2-preview.png](icon-v2-preview.png)（原 `launcher_icon_sheet_v2.png`，1520×1560 主 QA 图）与 [icon-v2-432.png](icon-v2-432.png)（原 `launcher_icon_v2_full_432.png`）；App 实际使用的 res 图标全部在仓库中。下文出现的 `app/build/brand-preview/...` 路径描述的是**生成时的工作产物位置**，如已随 clean 清理，可按文中参数用 Barlow Condensed 重新生成（生成脚本未保留，需要按 §3 参数重写）；不要误以为这些构建期文件仍在。

本文档覆盖四类交付：启动器图标（**V2「BYD × OTA」，task-7 重做**）、`ic_v_*` 矢量图标集、`AmbientBackdropView` / `RadarSweepView` 自定义 View，以及文件清单、验证记录与风险。V1「推」字图标已归档、不再被资源引用（见 §3.5）。

---

## 1. 速览

| 交付 | 入口 | 状态 |
| --- | --- | --- |
| 启动器图标 V2「BYD × OTA」（adaptive + legacy + monochrome） | `res/mipmap-anydpi-v26/ic_launcher*.xml` → `res/drawable/ic_launcher_*` + `res/drawable-nodpi/ic_launcher_foreground.png` + `res/mipmap-*dpi/ic_launcher*.png` | 已完成并目视 QA（2026-12-29 第二轮；预览 `launcher_icon_sheet_v2.png`） |
| V1「推」字图标（归档对照） | `app/build/brand-preview/launcher_icon_sheet.png`、`preview_*.png`、`tools/gen_icon.py` / `preview_icon.py` | 仅保留作历史对照，**不再被资源引用**；不要运行旧脚本覆盖 V2 |
| `ic_v_*` 矢量图标 ×16 + `ic_v_brand_mark` | `res/drawable/ic_v_*.xml` | 已完成并目视 QA |
| 氛围背景 View | `ui/widgets/AmbientBackdropView.kt` | 已完成；独立编译 + 全项目 phone/car 编译通过 |
| 雷达扫掠 View | `ui/widgets/RadarSweepView.kt` | 已完成；独立编译 + 全项目 phone/car 编译通过 |
| 文档 | `docs/BRAND_ASSETS.md`（本文件） | 已完成 |

> `res/drawable-nodpi/ic_donation_qr.png` 为 lead 放置的原始赞赏码，**未改动、未裁切、未重新生成**。
> `colors.xml`、`themes.xml`、`strings.xml`、`AndroidManifest.xml`、`app/build.gradle.kts` 以及其他 layout / Activity 均未改动。

---

## 2. 颜色与语义

全部与 `res/values/colors.xml` 一致；两个 View 为了自包含而**硬编码 AARRGGBB**（不引用 `R`，方便复用与预览），改动 token 时请同步这两个文件里的 `companion object` 常量。

| 语义 | token | HEX | 用在哪里 |
| --- | --- | --- | --- |
| 深墨底 | `bg_base` / `bg_deep` / `ic_launcher_background` | `#0B0E14` / `#07090D` / `#0B0E14` | 启动器底、氛围底、雷达表盘 |
| 等待主色 | `amber` | `#F6C453` | 雷达环、刻度、扇扫、品牌环 |
| 等待高光 | `amber_strong` | `#FFD36A` | 扫掠前沿、中心点、图标高光 |
| 确认主色 | `blue` | `#3DABFF` | 确认点、BLUE 态光球/雷达 |
| 确认高光 | `blue_strong` | `#6AC6FF` | BLUE 态标题光、扫掠前沿 |
| 暖白 | `text_primary` | `#F5F2E9` | 微粒、文字（非本模块绘制） |

语义纪律：**AMBER = 还在等**（倒计时、刷新中、待机扫描）；**BLUE = 推了 / 确认**（确认后的背景光、雷达、祝贺）。旧版本记录不要切蓝色。

---

## 3. 启动器图标（V2「BYD × OTA」，task-7 重新设计）

> 2026-12-29 第二轮：按 lead 要求**重新设计**，不再使用 V1 的「推」字构图。资源文件名、adaptive 引用、`@drawable/ic_launcher_*` 名称全部保持不变；V1 的预览与脚本仅作归档对照（见 §3.5）。

### 3.1 设计

- **一句话**：一枚「OTA 推送徽章」—— 顶部电光蓝 **BYD** 胶囊，中央超大 **OTA**，外面一圈琥珀雷达环，底部 ↑↓ 翻页箭头，右上环上一颗电光蓝推送点。
- **主构图**（432px 设计稿，圆心 (216,216)；1dp = 4px）：
  - **顶部 BYD 胶囊**：x 125..307 / y 104..170（182×66，全圆角 r=33）；电光蓝横向渐变 `#1A8AF6` → `#3DABFF` → `#76CCFF`，叠顶部高光、底部轻压暗与内缘亮边；`BYD` 用深墨 `#041B33`（Barlow Condensed ExtraBold **80px**，字距 **+9px**，墨迹 128.75×56px，中心 (215.9,137)）。**原创排版胶囊，不是比亚迪官方红色椭圆 Logo**。
  - **中央 OTA**：Barlow Condensed ExtraBold **136px**，墨迹 195×97.75px，中心 (216,230)；竖向渐变 暖白 `#FFFCF4` → `#FFF3D4` → `#FFDB82` → `#F2BE4C`，带琥珀外发光与下方深墨投影。顶部品牌 + 中央功能，两行字标一眼读完。
  - **琥珀雷达环**：r=128 / 线宽 6（外缘 131）；环在顶部被 BYD 胶囊压住（弧段 311°→229°，经右 / 下 / 左），不做整圆穿过字标；扫掠亮度从 330° 蓝点起沿顺时针渐隐（`exp(-Δ/85°)`，α 0.38→1.0，颜色 `#F6C453`→`#FFD36A`）—— 蓝点处最亮，左侧为暗琥珀。
  - **上下翻页箭头**：↑ ↓ 并排（cx 195 / 237，y 300..327，线宽 5.8，圆头圆角），`#FFD36A` + 轻投影；表达倒计时翻页 / 上下滚动。
  - **电光蓝推送点**：环上 (320.8, 155.5)（轨道 r=121，角度 330°），r=10.5；径向 `#C4EBFF`→`#6AC6FF`→`#3DABFF` + 外圈柔光 + 左上高光。读作「推了 / 确认」。
  - **背景**（`ic_launcher_background.xml`，`layer-list`）：深墨 `#0B0E14` 基底 + 左中琥珀径向光（中心 0.27w,0.56h，半径 78%p，中心 α≈0.33）+ 右上电光蓝径向光（0.80w,0.24h，60%p，中心 α≈0.31）+ 左下冷光（0.08w,0.94h，56%p，α≈0.20）+ 轻暗角（80%p，边缘 α≈0.35）。前景还烘焙了 OTA 暖光、胶囊蓝光与蓝点柔光。
- **语义**：延续「深墨 + 琥珀 + 电光蓝」；琥珀=等待/扫描（环、箭头、OTA 下半），电光蓝=推了/确认（BYD 胶囊、推送点、右上光）。V1 的色彩语义不变，识别从「一个推字」升级为「品牌 BYD × 功能 OTA」双读。
- **安全区（硬指标）**：adaptive 108dp 画布中 66dp 安全圆 = r 132px，72dp 可见圆 = r 144px。按 4× 超采样掩码实测（`launcher_icon_v2_qa.json`）：
  - **不透明内容最大半径 131.5px**（蓝点外缘）；环外缘 131.0；胶囊最远 131.0；BYD 墨迹 124.5；OTA 墨迹 114.7；箭头 115.9。
  - OTA 墨迹距环内缘 **+10.3px**（不相交）；胶囊压在环上方是有意遮挡，环弧 311°/229° 两端已收进胶囊轮廓之下（draw order 保底）。
  - 结论：关键内容全部在 **66dp 安全圆**内（最小余量 0.5px）；圆 / 方 / 圆角方 / monochrome mask 均无裁切（QA 图 B、C、F 区与 `ic_launcher_monochrome_v2_preview.png`）。
- **小尺寸**（QA 实测见 `launcher_icon_sheet_v2.png` C/D/E 区与 §8）：
  - 96px / 72px：**BYD 与 OTA 均清晰可读**（BYD cap height ≈ 18.7 / 14.0px，OTA ≈ 32.6 / 24.4px）。
  - 48px：**OTA 清晰**（≈16.3px 高），**BYD 仍可辨**（cap height ≈ 9.3px，48px 的 4× / 6× 放大可读出 `BYD` 三字）；环、蓝点、↑↓ 保留为小尺寸识别符号。
  - 48px 已接近 BYD 字样的像素极限：32px 以下只保留 OTA 轮廓与蓝色胶囊色块，24px 不建议作为唯一识别尺寸；不承诺比 48px 更小仍可读。
  - 无小字、无 emoji、无细碎装饰；环 / 箭头 / 蓝点为图形，不抢 OTA 的对比度。
- **字体 / 授权**：BYD 与 OTA 均用 `res/font/barlow_condensed_extrabold.ttf`（Barlow Condensed ExtraBold，SIL OFL 1.1，已随 App 分发，见 `docs/FONT_LICENSE_OFL.txt`）。彩色前景以 Pillow + FreeType 4× 超采样栅格化（BYD 字距 +9px）；monochrome 矢量用 fontTools 把同一字体的 BYD / OTA 字形转成轮廓路径，**不依赖系统字体**。未使用比亚迪官方字体 / Logo / 图片。
- **与 V1 的关系**：仅共享品牌色与「环 + 蓝点」语汇；构图、文字内容、字形、阅读顺序全部不同（对照表见 §3.5）。

### 3.2 Adaptive 图层（minSdk 26 起始终生效；引用名未变）

`res/mipmap-anydpi-v26/ic_launcher.xml` 与 `ic_launcher_round.xml`（两者共用同一套图层；本轮只更新注释，三处引用不变）：

```xml
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@drawable/ic_launcher_background" />
    <foreground android:drawable="@drawable/ic_launcher_foreground" />
    <monochrome android:drawable="@drawable/ic_launcher_monochrome" />
</adaptive-icon>
```

| 图层 | 资源 | 规格（V2） |
| --- | --- | --- |
| background | `res/drawable/ic_launcher_background.xml` | `layer-list`：`@color/ic_launcher_background`（#0B0E14）基底 + 左中琥珀径向光 + 右上电光蓝径向光 + 左下冷光 + 轻暗角；全部 shape gradient，无位图 |
| foreground | `res/drawable-nodpi/ic_launcher_foreground.png` | 432×432 RGBA 透明 PNG（约 123 KB），即 108dp@xxxhdpi；BYD 胶囊 / OTA / 环 / ↑↓ / 蓝点与烘焙柔光 |
| monochrome | `res/drawable/ic_launcher_monochrome.xml` | 108×108 viewport 纯白矢量（约 5.5 KB）：环弧（r=32，线宽 1.5）+ 扫掠高亮弧（330°→70°，线宽 2.0）+ **BYD 镂空胶囊** + **OTA 字形轮廓** + ↑↓（线宽 1.45）+ 推送点（r=2.125）；BYD / OTA 由 Barlow Condensed ExtraBold 转曲，`fillType="evenOdd"`；供 Android 13+ 主题图标按 alpha 着色 |

> ⚠️ 原模板的 `res/drawable/ic_launcher_foreground.xml` 仍**不存在**（V1 起即删除，前景为 `drawable-nodpi` 下的同名 PNG）。**不要**再把 `drawable/ic_launcher_foreground.xml` 加回来，否则同名资源冲突（AAPT duplicate resource）。
> V2 的 `monochrome` 与彩色图标**同构**：胶囊画成实心胶囊，BYD 三字以 evenOdd 镂空；OTA 为实心字形轮廓（B/D/O/A 的孔保留）；环在胶囊下方按 311°/229° 断开，不会穿字。系统只取 alpha 并按主题着色（`#FFFFFFFF` 在这里只是不透明占位）。

### 3.3 Legacy PNG（备用）

`res/mipmap-{mdpi,hdpi,xhdpi,xxhdpi,xxxhdpi}/ic_launcher.png` 与 `ic_launcher_round.png`，尺寸 48 / 72 / 96 / 144 / 192 px（本轮 10 个文件全部重写，路径 / 文件名不变）。
- 由同一张 432 合成图的 **72dp 可见区**（中央 288px）裁切后 LANCZOS 缩放：方形打 22.5% 圆角矩形 mask，圆形打圆形 mask。与 V2 adaptive 的可见内容同比例（V1 曾用全图 1.18× 放大；V2 改为与 adaptive 一致的 72dp 裁切）。
- 实测：最外层不透明像素 r=131.5px，而可见圆半径 144px（≈91.3%），圆角方 / 圆形 mask 均不会切到胶囊、OTA、箭头或蓝点。
- minSdk 26 下系统始终优先 `mipmap-anydpi-v26`，这些 PNG 仅作工具预览 / 少数 OEM 旧逻辑兜底，不产生冲突。
- `mipmap-anydpi-v26/` 仍只保留两份 adaptive xml；`res/mipmap-*dpi/` 目录沿用 V1 建立的结构。

### 3.4 设计参数（复现用；都在 `gen_icon_v2.py` 顶部常量）

| 项 | 值（432px 设计稿） |
| --- | --- |
| 雷达环 | 圆心 (216,216)，r=128，线宽 6；弧段 311°→229°（经右/下/左），顶部被胶囊压住；外缘 r=131 |
| 扫掠 | 基准 `#F6C453`；自 330°（蓝点）起顺时针 `exp(-Δdeg/85)` 渐隐；α = 0.38 + 0.62·fall；颜色 `#F6C453`→`#FFD36A`；环光晕 = 7px/16px 两层高斯 |
| BYD 胶囊 | 中心 (216,137)，宽 182 × 高 66，r=33；渐变 x 125→307：`#1A8AF6` → `#3AA8FF`(45%) → `#5CBEFF`(78%) → `#76CCFF`；顶部高光（α≈0.16）+ 底部压暗（α≈0.10）+ 内缘亮边；外发光 7/18px 蓝光 + 下移 6px 柔和投影 |
| BYD 文字 | Barlow Condensed ExtraBold 80px，字距 +9px，`#041B33`，墨迹 bbox (151.5,109)–(280.25,165) |
| OTA 文字 | Barlow Condensed ExtraBold 136px，字距 0，墨迹 bbox (118.5,181)–(313.5,278.75)；竖向渐变（183→279）：`#FFFCF4`(0) → `#FFF3D4`(0.30) → `#FFDB82`(0.60) → `#FACB5A`(0.82) → `#F2BE4C`(1)；琥珀辉光 12/30px + 下移 6px 投影（α≈0.66） |
| 上下箭头 | ↑ cx=195 / ↓ cx=237；杆 y 300→327；箭头翼 ±9.5、翼高 10；线宽 5.8，圆头圆角，`#FFD36A`；墨迹 bbox (182.5,297)–(249.5,330) |
| 蓝点 | 中心 (216+121·cos330°, 216+121·sin330°) = (320.79,155.5)，r=10.5；径向 `#C4EBFF`→`#6AC6FF`→`#3DABFF`；44px/24px 柔光 + 左上高光椭圆；最远 r=131.5 |
| 背景光 | 琥珀 (0.27w,0.56h) 78%p `#55F6C453`→`#1FF6C453`→`#00F6C453`；蓝 (0.80w,0.24h) 60%p `#4F3DABFF`→`#1A3DABFF`→`#003DABFF`；左下冷光 (0.08w,0.94h) 56%p `#333DABFF`→`#123DABFF`→0；暗角 80%p 0→0→`#59000000` |
| 前景烘焙光 | amber 径向 (206,236) r=156 α≈0.15；blue 径向 (266,128) r=150 α≈0.17；OTA/胶囊/箭头/蓝点的局部光晕见上 |
| monochrome（108 viewport） | 环 r=32、线宽 1.5、弧 311°→229°；高亮弧 330°→70°、线宽 2.0；胶囊 x 31.25..76.75 / y 26..42.5；BYD 20 单位、字距 2.25；OTA 34 单位、中心 (54,57.5)；箭头线宽 1.45；点 (80.2,38.875) r=2.125；最大外缘 ≤ r=33（66dp 安全圆） |

### 3.5 V1 → V2 对照与归档

| 项 | V1（task-2） | V2（task-7，本轮） |
| --- | --- | --- |
| 主图形 | 居中巨型「推」字（msyhbd 184px）+ 全环 | 顶部 BYD 电光蓝胶囊 + 中央超大 OTA + 断在胶囊下的环 |
| 品牌读法 | 推了么（单字） | BYD 品牌 × OTA 功能双读 |
| 环 | r=126，线宽 10，−130°→−44° 高亮弧 | r=128，线宽 6，自蓝点起渐隐的 sweep；弧段 311°→229° |
| 蓝点 | r=12.5，轨道 120，−44°，静态确认点 | r=10.5，环上 330°，带柔光/高光的推送点 |
| 翻页语义 | 无 | ↑↓ 并排箭头（倒计时滚动 / 上下翻页） |
| 背景 | 琥珀右上 + 蓝左下 + 暗角 | 琥珀左中 + 蓝右上 + 冷光左下 + 暗角 |
| monochrome | 通用雷达符号（环 + 回波弧 + ↓ + 点；不是推字） | 与彩色同构：BYD 镂空胶囊 + OTA 转曲 + 环 + ↑↓ + 点 |
| legacy | 全图 1.18× 放大后裁切 | 72dp 可见区原样裁切（与 adaptive 同比例） |
| 归档 | `launcher_icon_sheet.png`、`preview_sheet.png`、`preview_fg.png`、`preview_visible_288.png`、`ic_launcher_monochrome_preview.png`、`tools/gen_icon.py`、`tools/preview_icon.py` | 新 `launcher_icon_sheet_v2.png`、`launcher_icon_v2_full_432.png`、`launcher_icon_v2_foreground_432.png`、`launcher_icon_v2_safe_overlay_432.png`、`ic_launcher_monochrome_v2_preview.png`、`launcher_icon_v2_qa.json`、`tools/gen_icon_v2.py` |

> 归档文件保留在 `app/build/brand-preview/` 供对照，**不要运行 `gen_icon.py` / `preview_icon.py`**（会按 V1 参数重绘并覆盖 V2 的 res 图标）。`ic_v_brand_mark.xml` 等其余品牌资产仍保持 V1 语汇，未随本轮图标重绘。

---

## 4. 矢量图标库 `ic_v_*`

### 4.1 统一规范

- 尺寸：`android:width/height="24dp"`，`viewportWidth/Height="24"`，全部按 24 单位绘制，最少留约 2.1 单位边距，不超界。
- 颜色：**白色 path**（`#FFFFFFFF`）为主；线性图标 `fillColor="#00000000"` + 圆头圆角描边；少量实心图标（`bolt` / `spark`）为白色填充并加 0.5 单位同色描边柔化尖角；`radar` / `info` 的小圆点为白色填充。使用方通过 `android:tint` / `app:tint` / `android:drawableTint` 着色，默认即白色，适配深色底。
- 线宽：1.8 为基准，按视觉重量微调 1.9–2.1；`strokeLineCap`、`strokeLineJoin` 统一 `round`。视觉重量已用 96px / 32px / 24px 三档目视对比。
- 不用 emoji，不用位图，不含文字。
- `contentDescription` 由使用方按场景设置；**与文字并排的装饰性图标**可设 `android:importantForAccessibility="no"`；纯图标按钮必须有 `contentDescription`。
- 方向类图标（`back`、`arrow_right`）如需 RTL 镜像可在使用处加 `android:autoMirrored="true"`（当前产品为中文，未默认开启）。

### 4.2 清单

| 文件 | 语义 / 建议用法 | 造型 |
| --- | --- | --- |
| `ic_v_settings.xml` | 设置入口 | 三路滑杆 + 圆形旋钮 |
| `ic_v_back.xml` | 返回 / 上一页 | 左向箭头（长杆 + 圆头折线） |
| `ic_v_close.xml` | 关闭 / 取消弹层 | 圆头 × |
| `ic_v_refresh.xml` | 刷新 / 再刷一次 | 双弧循环箭头（sync 式） |
| `ic_v_arrow_right.xml` | 进入 / 下一步 | 右向箭头 |
| `ic_v_chevron_down.xml` | 展开 / 下拉 | 向下折角 |
| `ic_v_check.xml` | 已确认 / 已同意 / 完成 | 加粗对勾 |
| `ic_v_shield.xml` | 协议 / 安全 / 守护 / 非官方声明 | 盾牌 + 对勾 |
| `ic_v_car.xml` | 我的车辆 / 车型 | 正面小车（车顶线、车身、大灯点、轮脚） |
| `ic_v_clock.xml` | 预计时刻 / 刷新周期 / 等待时长 | 圆盘 + 指针 |
| `ic_v_info.xml` | 说明 / 关于 / 规则 | 圆圈 i |
| `ic_v_heart.xml` | 赞赏 / 喜欢 | 线性心形 |
| `ic_v_bolt.xml` | 即时 / 自动查询 / 等待能量 | 实心闪电（白填充） |
| `ic_v_radar.xml` | 雷达 / 扫描 / 非官方「张望」的白色小标 | 开口外环 + 扫描射线 + 两道回波弧 + 端点/中心点 |
| `ic_v_bell.xml` | 提醒 / 通知 / 后台值守 | 铃铛 + 铃舌 |
| `ic_v_spark.xml` | 新发现 / 恭喜 / 灵感 | 主副两颗四角星（白填充） |
| `ic_v_brand_mark.xml` | **品牌标记**（标题旁 / 关于页 / 过渡） | 琥珀环 + 扫掠亮弧 + 暖白向下推送箭头 + 电光蓝确认点（多色） |

> `ic_v_brand_mark.xml` 自带颜色，**不要 tint**；其余 16 个都是白色、可 tint。`ic_v_brand_mark` 保留 V1 品牌语汇（环 + 向下推送箭头 + 蓝点），**本轮未随 V2 图标重绘**；与 V2 图标共享深墨 + 琥珀 + 电光蓝与「环 + 蓝点」。

### 4.3 用法

```xml
<!-- 图标按钮：24dp 图标 + 48dp 触控区由使用方容器提供 -->
<ImageButton
    android:id="@+id/btnRefresh"
    android:layout_width="48dp"
    android:layout_height="48dp"
    android:background="@drawable/bg_t_icon_button"
    android:src="@drawable/ic_v_refresh"
    android:contentDescription="再刷一次"
    app:tint="@color/amber" />

<!-- 与文字并排的装饰图标：不重复朗读 -->
<ImageView
    android:layout_width="20dp"
    android:layout_height="20dp"
    android:src="@drawable/ic_v_clock"
    android:importantForAccessibility="no"
    app:tint="@color/amber_soft" />

<!-- TextView 复合图标（minSdk 26，drawableTint 可用） -->
<TextView
    android:drawableStart="@drawable/ic_v_shield"
    android:drawablePadding="8dp"
    android:drawableTint="@color/text_secondary"
    android:text="非官方粉丝作品" />
```

```kotlin
imageView.setImageResource(R.drawable.ic_v_radar)
imageView.imageTintList = ColorStateList.valueOf(ContextCompat.getColor(context, R.color.amber))
// 品牌标记：直接 setImageResource(R.drawable.ic_v_brand_mark)，不要覆盖 tint
```

注意：`ImageView` 默认的 `app:tint` 会覆盖白色 path 颜色；不要把 `ic_v_brand_mark` 放进会强制 tint 的 `drawableTint` 场景。

---

## 5. `AmbientBackdropView`

文件：`app/src/main/java/com/androidlab/tuileme/ui/widgets/AmbientBackdropView.kt`
包：`com.androidlab.tuileme.ui.widgets`

### 5.1 公开 API

```kotlin
class AmbientBackdropView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    enum class Mood { AMBER, BLUE }

    fun setMood(mood: Mood)               // 默认 Mood.AMBER
    fun setMotionEnabled(enabled: Boolean) // 默认 true
}
```

- Java/XML 可用的构造：`(Context)`、`(Context, AttributeSet)`、`(Context, AttributeSet, int)` 均已生成（`@JvmOverloads`，已用 `javap` 核对）。
- 无自定义 XML 属性；在 XML 里写类名即可，`mood` / 动效由代码调用设置。
- 无第三方依赖、不引用 `R`、不申请权限、不读取文件。

### 5.2 画面构成（顺序即绘制顺序）

1. **深墨底渐变**：`#0D121C`（顶）→ `#0A0D14`（52%）→ `#06080C`（底），`LinearGradient` 铺满 bounds。
2. **左下冷光**：`#2E7CC4` 低透明径向光（中心 α≈0.19，半径 0.64×长边），在 (0.06w, 0.96h) 附近缓慢椭圆漂移。
3. **左侧余烬光**：语义强调色，α≈0.09，半径 0.38×长边，在 (0.10w, 0.36h) 附近漂移。
4. **右上主光球**：语义强调色（AMBER：`#FFD36A`→`#F6C453`；BLUE：`#6AC6FF`→`#3DABFF`），中心 α≈0.28，半径 0.72×长边，在 (0.84w, 0.10h) 附近以约 57s 周期漂移（振幅 3.5% 宽/高），低对比、不压文字。
5. **极淡点阵**：间距 `max(26dp, sqrt(w·h/900))`（总数约 ≤900，手机约 550 个点）；暖白 α≈0.08，主光球 0.55 半径内的点改用强调色 α≈0.21；点径 1.6dp / 2.0dp。
6. **缓慢上浮的微粒**：14 颗，确定性 LCG 种子布局；0.45%–1.3% 画面高度/秒向上漂移并循环，带轻微横向摆动与闪烁；半径 0.9–2.4dp，α 0.08–0.21 + 2.6× 淡光晕；62% 用强调色、其余暖白。

不使用 `BlurMaskFilter`（全部为径向渐变 / 圆 / 点），`onDraw` 内零对象分配；点阵坐标与渐变 shader 只在尺寸或 mood 改变时重建。

### 5.3 行为

| 项 | 行为 |
| --- | --- |
| 默认 | `Mood.AMBER`、`motionEnabled=true`、时间为 0 的静态帧也完整可看 |
| 动效 | Choreographer 逐 vsync 回调，但按 **33.3ms 时间量化**后才 `invalidate`（60Hz 上约 30fps；高刷屏也不会跑满）；漂移速度按秒累计，切后台回来不会跳帧（delta 上限 120ms） |
| 启动/停止 | 仅在 `motionEnabled && isAttachedToWindow && visibility==VISIBLE && windowVisibility==VISIBLE && isShown` 时调度；`onAttachedToWindow` / `onVisibilityAggregated` / `onWindowVisibilityChanged` 管理；`onDetachedFromWindow` 移除回调；无 Handler/静态引用，无泄漏 |
| 减少动效 | `setMotionEnabled(false)`：立即移除 Choreographer 回调，保留当前静态帧（不重置画面）；重新开启时从当前画面继续，无跳变 |
| mood 切换 | 立即重绘并重建强调色 shader / 焦点阵 / 微粒用色；不做跨帧渐变过渡（切换本来就是状态跳变） |
| 尺寸 | 任意宽高：match_parent 铺满；`wrap_content` 默认 240dp×320dp；宽高 ≤0 时不绘制、不崩；只按自身 bounds 绘制，不关心 padding（背景本就该满铺） |
| 无障碍 | 纯装饰：`isClickable=false`、`isFocusable=false`、`importantForAccessibility=NO`；不吞触摸、无 contentDescription |
| 内存/CPU | 固定 8 个 Paint + 4 个 shader + 14 微粒 + 最多约 900 点；每帧约 3 次圆+2 次 drawPoints+14 对微点，30fps |

### 5.4 用法

```xml
<FrameLayout android:layout_width="match_parent" android:layout_height="match_parent">
    <com.androidlab.tuileme.ui.widgets.AmbientBackdropView
        android:id="@+id/backdrop"
        android:layout_width="match_parent"
        android:layout_height="match_parent" />
    <!-- 其余内容放在上层，不需要给背景设 contentDescription -->
</FrameLayout>
```

```kotlin
// PhoneDashboardActivity 现有调用（已对齐）
backdrop.setMood(if (confirmed) AmbientBackdropView.Mood.BLUE else AmbientBackdropView.Mood.AMBER)
backdrop.setMotionEnabled(effectsEnabled())
```

建议：mood 与雷达的 tone 同源切换；`setMotionEnabled(false)` 时两个 View 一起关，倒计时数字照常更新。

---

## 6. `RadarSweepView`

文件：`app/src/main/java/com/androidlab/tuileme/ui/widgets/RadarSweepView.kt`
包：`com.androidlab.tuileme.ui.widgets`

### 6.1 公开 API

```kotlin
class RadarSweepView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    enum class Tone { AMBER, BLUE }

    fun setTone(tone: Tone)                 // 默认 Tone.AMBER
    fun setScanning(scanning: Boolean)      // 默认 false（慢速待机）
    fun setMotionEnabled(enabled: Boolean)  // 默认 true
    fun pulse()                             // 一次扩散脉冲（约 0.95s）
}
```

- 同样生成 `(Context)` / `(Context, AttributeSet)` / `(Context, AttributeSet, int)` 三个构造（`@JvmOverloads`）。
- 不画任何文字；不依赖其他文件/资源；无 `Confetti` 之类命名（设置模块的 `CelebrationConfettiView` 归 task-4，互不影响）。
- 无自定义 XML 属性；`android:importantForAccessibility="no"` 由布局或 View 自身设置（本 View 默认已设 NO）。

### 6.2 绘制构成（自外向内）

| 层 | 内容 |
| --- | --- |
| 外圈柔光 | 半径 1.29R 的语义色径向光晕（在表盘外缘形成一圈低对比 accent 光） |
| 表盘 | 半径 1.12R 的深墨径向圆盘（`#141D2A`→`#0D121B`→`#080B11`）+ 1dp 半透明白盘缘，保证在任意卡片/背景上都立得住 |
| 中心微光 | 半径 0.46R 的 accent 径向光 |
| 同心环 | 0.74R / 0.48R / 0.24R 三圈细环 + 外环 R（更粗更亮） |
| 刻度 | 60 根（每 6°），每 5 根加长加亮（每 30°）；细刻度 1.025R→1.095R，主刻度 0.965R→1.095R；位于外环与盘缘之间 |
| 扇扫拖尾 | 固定 72° 扇形 + `SweepGradient`（透明→accent→strong），通过 `Matrix.setRotate(rotationDeg)` 对齐扫掠前沿；前沿处亮度最高 |
| 扫掠前沿 | 从中心到 0.985R 的亮线（宽 3.4× 光晕线 + 1× 实线）+ 外环上的发光端点（光斑 + 实心点） |
| 脉冲 | `pulse()` 时两圈错开 16% 的扩散环，ease-out 半径 0.06R→0.98R，α 从 190/112 淡出；不影响稳态 |
| 中心点 | 3× 半径柔光 + 实心核（半径 `max(2.6dp, 0.052R)`）+ 暖白高光点 |

几何关系：`R = 0.77 × 短边一半`（含 padding 后的内容区），盘缘 1.12R，刻度外缘 1.095R，光晕 1.29R < 短边一半，任何尺寸都完整落在 bounds 内。线宽随 R 缩放并设上下限（粗 1.2–2.2dp、细 1.0–1.5dp）；默认 160dp 时 R≈61.6dp、粗环≈1.48dp；lead 主界面 88dp 时 R≈33.9dp、粗环≈1.2dp（已模拟核对）。

### 6.3 行为

| 项 | 行为 |
| --- | --- |
| 默认 | `Tone.AMBER`、`scanning=false`、`motionEnabled=true`；初始扫掠角 −38°（右上，第一帧就好看） |
| onMeasure | 默认 **160dp 正方形**；`EXACTLY` 跟随约束；`AT_MOST` 收缩到不超上限；`UNSPECIFIED` 用默认值；加上 padding 后 `resolveSize`；宽高不等时按**短边**居中绘制（内容不会拉伸/裁切） |
| 待机 | 24°/s，扫掠亮度系数 0.58，环/刻度/光晕同比较暗 |
| 扫描 | `setScanning(true)` → 平滑过渡（时间常数约 0.15s，约 0.3–0.45s 基本到位）到 150°/s、亮度系数 1.0；环、刻度、光晕、射线、中心点一起更亮；`false` 平滑回待机 |
| 动效频率 | Choreographer 逐 vsync，16ms 时间量化 → 约 60fps 上限（60Hz 满帧；90Hz≈45fps；120Hz≈60fps），不会超过 60fps 重绘 |
| 生命周期 | 同 Ambient：attached + 可见 + motionEnabled 才运行；`onDetachedFromWindow` 移除回调；`onVisibilityAggregated` / `onWindowVisibilityChanged` 自动暂停/恢复；不可见期间动画时间不推进，回来续播 |
| 减少动效 | `setMotionEnabled(false)`：停止调度、停在当前角度与亮度（`scanLevel` 对齐当前 scanning 状态）、取消正在播放的脉冲；重新开启后继续，无跳变 |
| `pulse()` | 约 0.95s 一次扩散；**仅在 attached + 可见 + motionEnabled=true 时生效**；在 motion off / 不可见 / 未 attach 时静默忽略（尊重「减少动效」，不抛异常）；重复调用会从当前时刻重新开始一次；detach 或关闭动效会取消 |
| tone 切换 | AMBER ↔ BLUE 立即重建全部 accent 相关 shader/画笔并重绘；表盘与白盘缘保持中性 |
| 无障碍 | 不画文字、不可点击/聚焦，`importantForAccessibility=NO`；状态语义由旁边文案与布局表达（颜色不是唯一线索） |
| 性能 | 每帧约：1 光晕圆 + 1 表盘圆 + 1 盘缘 + 1 中心微光 + 4 环（遍历 3 + 外环）+ 2 次 drawLines（60+12 根）+ 1 扇扫 arc + 2 条射线 + 2 个端点圆 + 1–2 脉冲环 + 3 个核心圆；约 20 次绘制调用，`onDraw` 零分配；仅尺寸/padding/tone 变化时重建几何与 shader |

### 6.4 用法

```xml
<com.androidlab.tuileme.ui.widgets.RadarSweepView
    android:id="@+id/radar"
    android:layout_width="88dp"
    android:layout_height="88dp"
    android:importantForAccessibility="no" />
```

```kotlin
// PhoneDashboardActivity 现有调用（已对齐）
radar.setTone(if (confirmed) RadarSweepView.Tone.BLUE else RadarSweepView.Tone.AMBER)
radar.setScanning(isLoading && effectsEnabled())
radar.setMotionEnabled(effectsEnabled())
// 手动刷新成功触感反馈时（可按需）：
radar.pulse()
```

建议：`radar` 尺寸 ≥ 72dp 观感最佳（88dp 已在模拟预览里核对）；不要给它设背景（自带表盘）。若需要「点击雷达手动刷新」，请在其外层包一层 `FrameLayout`/`ImageButton` 提供 ≥48dp（车机 ≥56dp）触控区与 ripple，而不是把 RadarSweepView 设为 clickable。

---

## 7. 文件清单

### 7.1 启动器图标 V2（task-7 本轮修改 / 重新生成）

```
app/src/main/res/drawable-nodpi/
    ic_launcher_foreground.png          432×432 RGBA（约 123 KB；V2 重写）
app/src/main/res/mipmap-mdpi/        ic_launcher.png, ic_launcher_round.png   (48)
app/src/main/res/mipmap-hdpi/        ic_launcher.png, ic_launcher_round.png   (72)
app/src/main/res/mipmap-xhdpi/       ic_launcher.png, ic_launcher_round.png   (96)
app/src/main/res/mipmap-xxhdpi/      ic_launcher.png, ic_launcher_round.png   (144)
app/src/main/res/mipmap-xxxhdpi/     ic_launcher.png, ic_launcher_round.png   (192)
app/src/main/res/drawable/
    ic_launcher_background.xml          (V2 重写：3 层径向光 + 暗角)
    ic_launcher_monochrome.xml          (V2 重写：BYD 镂空胶囊 + OTA 转曲 + 环 + ↑↓ + 点；脚本生成)
app/src/main/res/mipmap-anydpi-v26/
    ic_launcher.xml                     (只更新注释；background/foreground/monochrome 三引用不变)
    ic_launcher_round.xml               (同上)
docs/BRAND_ASSETS.md                    (本文件：图标章节 / 清单 / 验证 / 维护更新)
app/build/brand-preview/
    launcher_icon_sheet_v2.png          主 QA 图（见 §7.5）
    launcher_icon_v2_full_432.png       合成 432（无参考圆）
    launcher_icon_v2_foreground_432.png 前景 432 放在中性深色底
    launcher_icon_v2_safe_overlay_432.png  合成 + 72dp / 66dp 参考圆
    ic_launcher_monochrome_v2_preview.png   monochrome 专属 QA（432 安全圆 + dark/light 圆形实机观感）
    launcher_icon_v2_qa.json            几何 / 安全区实测数字（脚本生成）
    tools/gen_icon_v2.py                V2 生成 + 预览脚本
    tools/_deps/                        fontTools（仅生成 monochrome 转曲时使用，不进 APK）
```

### 7.2 task-2 首轮交付（仍有效，本轮未改动）

```
app/src/main/res/drawable/
    ic_v_settings.xml        ic_v_back.xml           ic_v_close.xml
    ic_v_refresh.xml         ic_v_arrow_right.xml    ic_v_chevron_down.xml
    ic_v_check.xml           ic_v_shield.xml         ic_v_car.xml
    ic_v_clock.xml           ic_v_info.xml           ic_v_heart.xml
    ic_v_bolt.xml            ic_v_radar.xml          ic_v_bell.xml
    ic_v_spark.xml           ic_v_brand_mark.xml
app/src/main/java/com/androidlab/tuileme/ui/widgets/
    AmbientBackdropView.kt
    RadarSweepView.kt
```

### 7.3 删除（历史，V1 起）

```
app/src/main/res/drawable/ic_launcher_foreground.xml    (旧模板山/太阳矢量；被 drawable-nodpi 同名 PNG 取代，避免资源重名)
```

### 7.4 未触碰

- `res/drawable-nodpi/ic_donation_qr.png`（赞赏码原图，保持原大小/哈希/权限不变）。
- `res/values/colors.xml`、`themes.xml`、`dimens.xml`、`strings*.xml`、`AndroidManifest.xml`、`app/build.gradle.kts`、其他 layout / Activity / 其他模块 drawable。
- 没有创建 `CelebrationConfettiView` 或任何 Confetti 类。
- 本轮没有改 `ic_v_*`、两个 View、布局、字符串、主题、赞赏码、代码或 Gradle；只改 / 重生成 §7.1 的图标资产、本文件与 `app/build/brand-preview` 预览。V1 图标预览与脚本归档保留。

### 7.5 QA 预览与脚本（非源码、不会进 APK）

V2 目视 QA 采用 Pillow 按同一参数渲染，并且**直接从真实 XML 解析**：`ic_launcher_background.xml` 的 layer-list、`ic_launcher_monochrome.xml` 的 pathData 都由脚本解析后渲染；彩色前景与 legacy 为同一生成器产物。预览与脚本放在：

```
apps/tuileme/app/build/brand-preview/
    launcher_icon_sheet_v2.png       V2 主 QA 图：A 前景 432 / B 合成 + 安全圆 / C adaptive 圆+方 144·96·72·48 /
                                     D legacy 实文件 48–192 方+圆 / E 48px 实测（5 种壁纸 × 3 形状）+ 4× 放大 /
                                     F monochrome 144·96·72·48（dark/light）+ 432 安全圆
    launcher_icon_v2_full_432.png    V2 合成 432
    launcher_icon_v2_foreground_432.png
    launcher_icon_v2_safe_overlay_432.png
    ic_launcher_monochrome_v2_preview.png
    launcher_icon_v2_qa.json
    tools/gen_icon_v2.py             V2 生成/预览脚本
    tools/_deps/                     fontTools（生成 monochrome 轮廓）
    _qa_res/                         aapt2 校验用品牌子集结果：aapt2-check.txt、brand-linked.apk（仅 QA，可删）
    launcher_icon_sheet.png          （V1 归档：推字图标 QA）
    preview_sheet.png / preview_fg.png / preview_visible_288.png / preview_full_dark.png（V1 归档）
    ic_launcher_monochrome_preview.png（V1 归档）
    icons_sheet.png / icons_24px_zoom.png（ic_v_*，task-2）
    ambient_amber_1080x1920.png / ambient_blue_1080x1920.png / radar_states_sheet.png / ambient_radar_mock_phone.png（task-2）
    tools/gen_icon.py / preview_icon.py（V1 归档脚本；勿再运行）
    tools/gen_vectors.py / render_vectors.py / sim_views.py（task-2）
```

> `app/build/` 是构建产物目录，`clean` 或重新构建可能清掉预览；需要长期保留请移入 `tools/` 或文档目录。预览是近似渲染，最终以真机/模拟器为准。

---

## 8. 验证记录

### 8.1 启动器图标 V2（task-7，2026-12-29）

| 检查 | 命令 / 方式 | 结果 |
| --- | --- | --- |
| 图标 48px 可读性（V2） | 目视 `launcher_icon_sheet_v2.png` E 区：48px **1:1** × 深/浅 5 种壁纸（adaptive 圆 / legacy square / legacy round）+ 4× nearest；另做 6× native 复核 | ✅ **OTA 清晰**（≈16.3px 高）；**BYD 仍可辨**（cap≈9.3px，4×/6× 放大可读出 BYD 三字）；环、蓝点、↑↓ 完整；无裁切 |
| 图标 96 / 72px（V2） | 目视 `launcher_icon_sheet_v2.png` C 区（circle / squircle × 144/96/72/48）与 D 区 legacy 实文件 | ✅ 96px、72px 时 **BYD 与 OTA 均清晰可读**；圆 / 方 / 圆角方 mask 无裁切 |
| 图标 432 细节（V2） | 目视 `launcher_icon_v2_safe_overlay_432.png`、`launcher_icon_v2_full_432.png`、主图 A/B 区 | ✅ BYD 深墨字在电光蓝胶囊上对比清晰；OTA 暖白→琥珀渐变无断层；胶囊压环、环弧收进胶囊下；蓝点柔光/高光正常；无乱码 / tofu |
| 安全区（V2） | `gen_icon_v2.py` 4× 掩码统计（`launcher_icon_v2_qa.json`）+ 432 叠图（`launcher_icon_v2_safe_overlay_432.png`、主图 B 区） | ✅ 不透明内容最大 **r=131.5px** < 132（66dp 安全圆）；环外缘 131.0、胶囊 131.0、蓝点 131.5、BYD 124.5、OTA 114.7、箭头 115.9；OTA 距环内缘 **10.3px**；72dp 可见圆（r=144）内更宽松 |
| monochrome（V2） | 目视 `ic_launcher_monochrome_v2_preview.png`（**解析真实 XML** 渲染：432 安全圆 + dark/light 圆形 144/96/72/48）与主图 F 区 | ✅ BYD 镂空胶囊、OTA 转曲字形（B/D/O/A 孔正常）与彩色同构；环弧、高亮弧、↑↓、蓝点位置完整；全部在 66dp 安全圆内；48px 仍可辨 BYD；dark/light 两套主题配色均清楚 |
| 背景 XML 一致性（V2） | `gen_icon_v2.py` 直接解析 `drawable/ic_launcher_background.xml` 的 layer-list（solid + 3 radial + 暗角）渲染预览 | ✅ 预览与 XML 同参数，无手工近似漂移 |
| 资源编译（V2，全量 res） | `aapt2 compile --dir app/src/main/res -o …`（build-tools 35.0.0） | ✅ **exit 0**：新 `ic_launcher_background.xml`、`ic_launcher_monochrome.xml`（含转曲路径 / evenOdd / A 弧命令）、10 个 legacy PNG、432 前景全部通过编译 |
| 资源链接（V2，品牌子集） | 品牌 16 文件子集（`colors.xml` + 图标 + adaptive + 最小 manifest，注入 `package=com.androidlab.tuileme`）→ `aapt2 link --min-sdk-version 26 --target-sdk-version 35 -I android-35/android.jar` → `dump badging` / `dump resources` / `dump xmltree` | ✅ **link exit 0**；`application-icon-*` 全部 → `res/mipmap-anydpi-v26/ic_launcher.xml`；`ic_launcher_foreground` 为 `drawable-nodpi-v4/ic_launcher_foreground.png`；`ic_launcher` / `ic_launcher_round` 均含 mdpi…xxxhdpi 5 档 + anydpi-v26；adaptive 的 background / foreground / monochrome 三个 drawable 引用分别解析到 0x7f020000 / 0x7f020001 / 0x7f020002；monochrome vector 的 viewport 108 与路径可读。详见 `_qa_res/aapt2-check.txt` |
| 整包链接 / 构建 | 按约束**不构建完整 APK、不操作模拟器**；全量 `aapt2 compile` 已通过，整包 link 需 AndroidX/Material AAR 资源（不在子集内），由 lead 重建验证 | ⏳ 待 lead 整包 / 真机确认 |
| V1 归档 | 目视旧 `launcher_icon_sheet.png` 与 V2 对照 | ✅ 构图、主图形、文字内容均明显不同（见 §3.5）；V1 资产仅留作对照 |

### 8.2 task-2 首轮记录（历史；`ic_v_*` / View 等仍有效，本轮未重跑）

| 检查 | 命令 / 方式 | 结果 |
| --- | --- | --- |
| `ic_v_*` 矢量 | 用 `render_vectors.py` 解析实际 XML 的 pathData 渲染 96/32/24px 并目视 | ✅ 17 个图标（16 个白色线性/填充 + 1 个多色 brand_mark）形象可辨、线宽/圆角一致、无出界；`ic_v_brand_mark` 多色正常 |
| 品牌资源 AAPT（task-2） | `aapt2 compile --dir <brand-only res>` + `aapt2 link`（当时含 `ic_v_*` 与 V1 图标） | ✅ compile/link 均成功；17 个 `ic_v_*` 与 V1 `ic_launcher*` 均解析到 |
| View 独立编译 | `kotlin-compiler-embeddable 2.0.21` + JDK 17 + `platforms/android-35/android.jar`，`-jvm-target 17`，编译两个 View 源文件 | ✅ 成功，产出 `AmbientBackdropView` / `RadarSweepView` + `$Mood` / `$Tone` / `$Companion` 共 6 个 class |
| 公开 API 签名 | `javap` 查看编译产物 | ✅ 每个 View 均有 3 个构造（Context / +AttributeSet / +int）；`setMood`/`setMotionEnabled`、`setTone`/`setScanning`/`setMotionEnabled`/`pulse` 均为 public final；枚举嵌套类存在 |
| 全项目资源（task-2） | `./gradlew :app:compilePhoneDebugKotlin`（约 12:03 快照） | ✅ `mergePhoneDebugResources`、`processPhoneDebugResources` 通过（当轮品牌资源无 AAPT 报错） |
| 全项目 Kotlin（phone，task-2） | `./gradlew :app:compilePhoneDebugKotlin`（当轮最终复跑） | ✅ **BUILD SUCCESSFUL**（当轮；本轮图标重做未重跑，由 lead 重建） |
| 全项目 Kotlin（car，task-2） | `./gradlew :app:compileCarDebugKotlin` | ✅ **BUILD SUCCESSFUL**（当轮） |
| APK 打包抽查（task-2 既有产物） | `aapt2 dump badging/resources app/build/outputs/apk/phone/debug/app-phone-debug.apk`（12:07，约 7.48MB） | ✅ 当轮 `application-icon-*` 全部指向 `res/mipmap-anydpi-v26/ic_launcher.xml`；`ic_launcher_background` / `ic_launcher_monochrome` 以 XML、`ic_launcher_foreground` 以 `drawable-nodpi-v4/ic_launcher_foreground.png` 打包；5 档 legacy mipmap 均在——**这是 V1 时点的打包结果，不代表 V2 内容** |
| 设备/模拟器 | 按约束未操作模拟器、未安装 APK | — 运行时动效/生命周期未在真机跑过；见风险 |

**未做 / 受限项（V2 轮）**：按 lead 约束未操作模拟器、未构建完整 APK；V2 只做资源级校验（全量 `aapt2 compile` + 品牌子集 `aapt2 link` + 解析/目视 QA），未重跑全项目 Kotlin 编译；整包构建与真机目视由 lead 完成。V2 的图标视觉为 Pillow 渲染（背景 / monochrome 直接解析真实 XML），最终以 Android 渲染为准；但仍建议 lead 在真机/模拟器上看一眼：桌面图标（圆 / 方 / 主题图标）、深浅壁纸对比、96/72/48px 实际观感。

---

## 9. 维护与再生成

### 9.1 启动器图标 V2（`gen_icon_v2.py`）

脚本：`app/build/brand-preview/tools/gen_icon_v2.py`（工作目录 = `tools`；打包 Python 3.12 + Pillow 12 + numpy + fontTools）。

- **一条命令**：`python gen_icon_v2.py`（用 `__file__` 定位项目，无需 outDir）。会直接写：
  - `res/drawable-nodpi/ic_launcher_foreground.png`（432 RGBA）；
  - `res/mipmap-{mdpi,hdpi,xhdpi,xxhdpi,xxxhdpi}/ic_launcher{,_round}.png`（10 个）；
  - `res/drawable/ic_launcher_monochrome.xml`（由 Barlow Condensed ExtraBold 转曲；**会覆盖手改**）；
  - `app/build/brand-preview/` 下 `launcher_icon_sheet_v2.png`、`launcher_icon_v2_full_432.png`、`launcher_icon_v2_foreground_432.png`、`launcher_icon_v2_safe_overlay_432.png`、`ic_launcher_monochrome_v2_preview.png`、`launcher_icon_v2_qa.json`。
- **依赖**：fontTools 已装在 `tools/_deps/`；重装：`python -m pip install --target app/build/brand-preview/tools/_deps fonttools`。仅生成 monochrome 轮廓时使用，**不进 APK、不新增 App/Gradle 依赖**。
- **参数**：几何 / 字距 / 配色常量集中在脚本顶部（`RING_*`、`SWEEP_*`、`DOT_*`、`PILL_*`、`BYD_*`、`OTA_*`、`ARR_*`、palette）。改完重跑，并重新目视 48px、66dp 安全圆与 monochrome。
- **背景预览**：脚本直接解析 `drawable/ic_launcher_background.xml` 的 layer-list（solid + radial gradient + 暗角），改背景 XML 后重跑即可同步；目前只实现 solid / radial（若改成 linear 需扩渲染）。
- **monochrome 转曲**：`glyph_outline_path()` 用 fontTools 的 `SVGPathPen` + 字形度量（advance / bounds）生成 `pathData`（M/L/Q/C/Z），胶囊 / 孔用 `fillType="evenOdd"`；改 BYD / OTA 字号或字距请同步脚本常量（彩色 `BYD_FONT=80 / BYD_TRACK=9 / OTA_FONT=136` 与 monochrome 的 20 / 2.25 / 34 单位）。预览用脚本内的小型 Android path 栅格器（支持 M/L/H/V/Q/C/A/Z、evenOdd fill、圆头描边）。
- **资源引用**：`mipmap-anydpi-v26/ic_launcher{,_round}.xml` → `@drawable/ic_launcher_background` / `@drawable/ic_launcher_foreground` / `@drawable/ic_launcher_monochrome`（均未改名）。`res/drawable/ic_launcher_foreground.xml` **必须保持不存在**，否则与 `drawable-nodpi` 同名 PNG 冲突（AAPT duplicate resource）。
- **legacy**：由 432 合成图裁中央 288px（72dp 可见区）→ LANCZOS 缩放 → 22.5% 圆角 / 圆形 mask；改构图后安全区实测应仍 ≤ 132px。
- **QA 产物**：`_qa_res/` 里是品牌资源子集 + `aapt2` 校验结果（`aapt2-check.txt`、`brand-linked.apk`）；仅验证用，可删。

### 9.2 task-2 首轮脚本与约定（保留）

- `gen_vectors.py [resDir]`：按脚本内路径表重写 16 个 `ic_v_*.xml`（默认写入 `D:\Androidcodingdir\apps\tuileme\app\src\main\res`）；改线宽/路径基线后重跑。`ic_v_brand_mark.xml` 是手写文件，直接编辑。
- `render_vectors.py` / `sim_views.py`：只读源码生成 `ic_v_*` / View 的 QA 预览，不写 `res/`。
- `gen_icon.py` / `preview_icon.py`：**V1「推」字图标脚本，已归档；不要运行**（会按 V1 参数覆盖 V2 的 res 图标）。V1 预览 `launcher_icon_sheet.png`、`preview_*.png`、`ic_launcher_monochrome_preview.png` 同样只作对照。
- 启动器图层如果改名，记得同步 `mipmap-anydpi-v26/ic_launcher.xml`、`ic_launcher_round.xml`、`drawable/ic_launcher_background.xml`、`drawable/ic_launcher_monochrome.xml` 的引用。
- 新增矢量图标请沿用 `ic_v_` 前缀、24dp/24 viewport、白色 path + 圆头描边；`ic_v_*` 不在图标里放文字（启动器图标 V2 的 BYD / OTA 是独立品牌字标，不在此约定内）。
- 不要改 `ic_donation_qr.png`。
- 若要改语义色：`colors.xml` 是 lead 维护文件；两个 View 内 companion 的 `AMBER/AMBER_STRONG/BLUE/BLUE_STRONG` 与 `ic_launcher_background.xml` 的 `#F6C453/#FFD36A/#3DABFF/#6AC6FF` 字面量需同步（或用 grep 搜 `F6C453`）；V2 图标还用到 `#041B33`（blue_ink）与 `#0B0E14`（ic_launcher_background）。
- 启动器图标重新生成后请重新目视 48px 与安全区，确认 OTA / BYD 无裁切（见 §8.1）。

---

## 10. 风险与已知取舍

1. **运行时未实测（View，task-2 遗留）**：按 lead 约束未起模拟器/未装 APK。两个 View 已独立编译并用 `javap` 核对 API；Choreographer 调度、可见性回调、脉冲计时等运行路径仅代码审查 + 模拟，建议 lead 在真机/模拟器的主界面与「减少动效」开关上各看一眼（重点：切后台回来是否继续、motion off 是否停止、BLUE 态是否整体变蓝）。
2. **`pulse()` 在减少动效时被忽略**：为尊重「减少动效」且保持静态帧，`motionEnabled=false`、视图不可见或未 attach 时调用 `pulse()` 是 no-op（不抛异常）。如果产品希望减少动效时也闪一下静态光圈，请告知，可改为无动画的单帧标记。
3. **V2 图标未在真机 / 模拟器上实测**：本轮按约束只做资源级校验（全量 `aapt2 compile` + 品牌子集 `aapt2 link` + 解析/目视 QA），未构建 APK、未操作模拟器。不同启动器（Pixel / 小米 / OPPO / vivo 等）的 adaptive mask 与主题图标行为可能略有差别；monochrome 预览是 Pillow 渲染，不是系统渲染，最终以 lead 整包后的真机目视为准。
4. **字体来源与商标**：V2 的 BYD / OTA 用 Barlow Condensed ExtraBold（SIL OFL 1.1，已随 App 分发；`docs/FONT_LICENSE_OFL.txt`），不是比亚迪官方字体；BYD 为原创排版字标，**不是官方红色椭圆 Logo**，也不表示与比亚迪的官方关联。若 lead / 法务有更严格要求，可把胶囊字标改为纯图形（保留 OTA、环、↑↓、蓝点）。
5. **48px 的 BYD 字号接近下限**：实测 48px 可辨（cap≈9.3px，4×/6× 放大可见 BYD 三字），但个别启动器把图标再缩小（如 40px）或叠加景深 / 强制形状时，BYD 可能只剩蓝色胶囊轮廓；OTA、环、蓝点仍在。若要进一步提升 48px BYD 可读性，可再放大胶囊——但当前安全区已几乎用满（131.5/132px），需同步缩小环或 OTA。
6. **硬编码颜色**：两个 View 与 `ic_launcher_background.xml` / `ic_launcher_monochrome.xml` 不引用颜色 token（自包含、可在纯 Kotlin 预览/复制）；改 `colors.xml` 时需同步；已在 §9 给出 grep 线索。
7. **`app/build/brand-preview` 会被 clean 清除**：只是 QA 交付物副本，不影响源码/APK。生成脚本若要长期保留，建议移入独立 `tools/`（写入范围不在本任务授权内，未擅自新增）。
8. **字体 / 工具依赖**：`tools/_deps` 只是生成期 fontTools；App 运行不依赖它，也没有新增 Gradle 依赖。若 `_deps` 被清掉，重跑脚本前按 §9.1 重装。
9. **V1 归档脚本有覆盖风险**：`gen_icon.py` / `preview_icon.py` 仍按 V1 参数写 res；不要运行。V2 入口是 `gen_icon_v2.py`。
10. **全项目编译 / 打包（task-2 历史记录）**：当轮 `compilePhoneDebugKotlin` 与 `compileCarDebugKotlin` 均 BUILD SUCCESSFUL，12:07 的 debug APK 中确认包含当轮品牌资源。本轮（V2 图标）未重跑整包；若后续整包报错涉及图标资源，请优先检查 `aapt2` 的 adaptive / vector 解析与资源名冲突（`drawable/ic_launcher_foreground.xml` 是否存在）；若涉及 `AmbientBackdropView` / `RadarSweepView`，请把完整错误发给 visual。
