# 「推了么」视觉与文案基线

> 气质：凌晨两点还亮着的车库仪表台。克制、精密、有一点欠揍的幽默。
> 关键词：深夜车库 / 琥珀色的等待 / 电光蓝的确认 / 报纸头版级大数字 / 雷达扫描。
> 本应用是粉丝自制的等待工具，**不伪装成比亚迪官方界面**，不使用官方 Logo、官方字体或官方素材。

## 1. 颜色 token（已落在 `res/values/colors.xml`）

| 角色 | Token | HEX | 说明 |
| --- | --- | --- | --- |
| 页面底 | `bg_deep` | `#07090D` | 不用纯黑，避免 OLED 拖影 |
| 基底 | `bg_base` | `#0B0E14` | 背景渐变落点 |
| 卡片 | `surface` | `#121722` | 主面板 |
| 卡片抬高 | `surface_elevated` | `#18202C` | 弹层、输入聚焦底 |
| 柔面板 | `surface_soft` | `#0F141D` | 次级区块 |
| 等待主色 | `amber` | `#F6C453` | CTA、倒计时、进度条、等待状态 |
| 等待高光 | `amber_strong` | `#FFD36A` | 大数字高光、强调 |
| 等待深色 | `amber_deep` | `#D9A43A` | 渐变收尾 |
| 等待文字 | `amber_soft` | `#FFE7B0` | 深底上的浅金正文 |
| 确认主色 | `blue` | `#3DABFF` | 确认推送、祝贺、悬浮窗闪烁 |
| 确认高光 | `blue_strong` | `#6AC6FF` | 蓝态标题、光晕 |
| 确认深色 | `blue_deep` | `#0A5AB8` | 蓝色渐变 |
| 正文 | `text_primary` | `#F5F2E9` | 暖白，不使用刺眼纯白作大面积正文 |
| 次要 | `text_secondary` | `#ACB5C4` | 说明、标签 |
| 弱化 | `text_muted` | `#8590A3` | 辅助、占位（仍需 ≥4.5:1） |
| 错误 | `danger` | `#FF7468` | 仅错误、旧版本警示不抢主色 |
| 分割/描边 | `stroke` / `stroke_strong` | 15% / 25% 白 | 用透明白，不用死灰实线 |

语义规则：

- **琥珀 = 还在等**（倒计时、进度、刷新、等待态）。
- **电光蓝 = 推了/确认**（确认后的标题、背景光、按钮、悬浮窗闪烁）。旧版本记录绝不使用蓝色庆祝，只能用中性/警示样式。
- 大数字统一用 `@font/barlow_condensed_extrabold` / `@font/barlow_condensed_bold`，标签、正文用系统 sans；小号等宽标签用 `monospace`。
- 结构图标一律用矢量 drawable，不使用 emoji 充当图标；文案里可以使用中文标点与少量颜文字感标点（如「！」），不要堆砌 emoji。

## 2. 字体与字号

- 倒计时数字：Barlow Condensed ExtraBold / Bold（`fontFeatureSettings="tnum"` 如设备支持），紧凑、有力。
- **毫秒是主角**：在手机里独立一行，字号比秒更大（建议 64–76sp）、字重 ExtraBold、颜色 amber（等待）或 white/blue（确认）；在车机上更是整屏最大字号之一。
- 中文标题：`sans-serif-black`，24–34sp，行距 1.15–1.25，收字距。
- 标签：11–12sp，字距 0.12，全大写英文用于 `OTA PUSH RADAR` 等 kicker。
- 正文：15–16sp，行距 1.55–1.7，颜色 `text_secondary`；正文绝不低于 13sp。
- 按钮文字 15–17sp，`sans-serif-bold`，不要字距过宽。
- 触控目标 ≥48dp（车机 ≥56dp）；车机按钮建议 64–72dp 高。

## 3. 形状与质感

- 卡片圆角 28dp；小卡 20–22dp；按钮 16–18dp 圆角或胶囊；输入框 18dp。
- 深色卡片 + 1dp 透明白描边，不使用厚投影；需要发光时用 radial gradient 光晕（`bg_t_glow_amber/blue`）或低透明度色块。
- 页面背景：深底 + 左上/右上琥珀或电光蓝柔光 + 极淡点阵/网格，不铺满噪点。
- 版面：手机为单列，左右 20dp 安全边距；车机为横向 16:6 或 16:9 舞台，左右 48dp，内容不要只是把手机界面放大。
- 所有页面支持 edge-to-edge；根布局交给 `BaseActivity.applyRootInsets(binding.root)` 处理系统栏与输入法。根布局背景必须铺满，根布局不要自带会冲突的横向 padding（若要用 padding，用 `applyRootInsets` 会自动叠加）。

## 4. 必备的公共资源（lead 维护，可直接用）

- 颜色：见 `colors.xml`。
- 尺寸：`screen_padding`(20dp)、`screen_padding_car`(48dp)、`page_max_width`(760dp)、`card_corner`、`card_corner_small`、`control_height` 等。
- 文本样式：`TextAppearance.Tuileme.Display` / `.Title` / `.TitleSmall` / `.Body` / `.Label` / `.Mono`。
- 按钮样式：`Widget.Tuileme.Button.Primary`、`.PrimaryBlue`、`.Ghost`、`.Text`；图标按钮用 `Widget.Tuileme.IconButton` 或自定义。
- 背景：`bg_t_card`、`bg_t_card_soft`、`bg_t_card_amber`、`bg_t_card_blue`、`bg_t_pill`、`bg_t_pill_amber`、`bg_t_pill_blue`、`bg_t_pill_outline`、`bg_t_input`、`bg_t_input_error`、`bg_t_icon_button`、`bg_t_glow_amber`、`bg_t_glow_blue`、`bg_t_dot_amber`、`bg_t_dot_blue`、`bg_t_section_scrim`。
- 字体：`@font/barlow_condensed_regular`、`barlow_condensed_medium`、`barlow_condensed_semibold`、`barlow_condensed_bold`、`barlow_condensed_extrabold`。文件名由 lead 提供（下划线命名）。
- 赞赏码：`@drawable-nodpi/ic_donation_qr`（用户原始图片，完整保留，不改二维码内容；不要裁切、不要重新生成）。

**不要修改** lead 维护的文件：`colors.xml`、`themes.xml`、`dimens.xml`、`strings.xml`、`AndroidManifest.xml`、`app/build.gradle.kts`、`MainActivity.kt`、`ui/BaseActivity.kt`、`util/PermissionUtil.kt`。需要新增颜色/字符串/样式时，放到你自己拥有的 `values/<feature>_*.xml` 文件中，名字加前缀，避免与别的模块冲突。

## 5. 文案语气

- 自嘲、蹲守感、懂车主：例如「正在替你去官方门口张望」「再刷一次，万一呢」「99% 封顶，剩下 1% 留给官方确认」「等待时长已精确到毫秒，但官方推送不按毫秒走」。
- 不油腻、不爹味、不虚假承诺。所有预测时刻必须标注「预计 / 非官方」；不把推测包装成官方公告。
- 规则类文案要清楚（第二轮更新）：计划日期 = 第一批 2026-12-27，第二批按 **2027-01-25** 估算，第三批按 **2027-02-25** 估算（「月底」统一按**每月 25 日**；Asia/Shanghai，非官方精确时刻）。新 OTA = 计划日当天 00:00 及以后，**或计划日前不足 10 天**的提前推送；提前恰好 10 天或更早的升级记录算旧版本，不庆祝。测试样例中 2026-10-19 的旧记录仍不算推送；不要在任何资源/代码/文档中写入真实 VIN。
- 倒计时交互（第二轮）：天/时/分/秒使用 **上下翻页滚动**（`RollingNumberView`）——等待开闸时向下翻，窗口已开后的已等待时长向上翻；毫秒保持逐毫秒刷新（太快，不做翻页以免糊字）。减少动效/系统关闭动画时全部即时切换。
- 图标（第二轮）：包含 **OTA + BYD** 关键元素的原创排版式图标（深墨 + 琥珀 + 电光蓝 + 雷达/翻页箭头），不照抄官方 Logo。
- 眼别彩蛋（第二轮）：协议后、绑车前先让用户选「天神之眼 C 车主 / 天神之眼 B 车主」；C 进绑车；B 弹幽默票（「不在本次ota行列，建议：推沟里」+ 用户表情图摇摆 + 「仅供娱乐，请勿过度解读，天神之眼B后续将推出更先进模型，敬请期待！」），不写档案、不查询。B 是玩梗，不做诱导/贬低；按钮「好吧，我是 C 车主」「我再笑一会儿」保持通道清楚。
- 确认祝贺文案必须原样包含：`恭喜成为尊贵的天神之眼C城市领航（视觉版）车主！！！`
- 车机悬浮窗确认文案必须原样包含：`难道说！！！`
- 不要使用「官方」「比亚迪官方出品」等误导性表述；每个主要页面/设置页应有「非官方粉丝作品」轻量标注。

## 6. 交互与无障碍底线

- 所有可点击控件有 48dp 触控区、明确按压反馈（ripple/scale/haptic）；手动刷新、确认祝贺、赞赏码放大等关键点击加轻触觉反馈。
- 任何动画（雷达扫掠、毫秒跳动、confetti、悬浮窗闪烁）都不能阻塞主线程；动效可通过设置「减少动效」关闭/减弱；倒计时数字更新本身仍需继续。
- 文本对比度正文 ≥4.5:1；弱化信息也要可读；不要用颜色作为唯一状态线索（同时给文字）。
- 错误、网络失败、旧版本记录、无结果都要有明确文案和下一步动作，不能只显示空转圈。
- 滚动页底部内容需避开系统导航/手势条；键盘弹出时关键按钮仍可点到（`adjustResize` + insets 已配置）。
