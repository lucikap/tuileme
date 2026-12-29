# 推了么 · OTA PUSH RADAR

> **你的 OTA，到底推了么？**
>
> 给比亚迪「天神之眼 C · 城市领航（视觉版）」车主做的一个蹲守 OTA 的等待工具。  
> 选好车型，它会按本轮批次给你算一个**从天到毫秒**的预计倒计时、一条「玄学进度条」，并替你去官方查询页反复张望。  
> 等待很磨人，所以我们把它做得稍微好玩一点。  
> **非比亚迪官方应用 · 粉丝自制 · 作者 Brukamen**

---

## 一、先看交付物（v1.2.0）

| 文件 | 说明 | 大小 | SHA-256 |
| --- | --- | --- | --- |
| [tuileme-phone-v1.2.0.apk](dist/tuileme-phone-v1.2.0.apk) | 手机版，`com.androidlab.tuileme.phone`，竖屏 | 2,758,691 B | `EA2794EF0910010393C16EDE9D87101E53D990C41D67891BED8CB206C0F879E6` |
| [tuileme-car-v1.2.0.apk](dist/tuileme-car-v1.2.0.apk) | 车机版，`com.androidlab.tuileme.car`，横屏主控台 + 可选悬浮窗/自启动 | 2,783,091 B | `A98C065D84880901BD6492DA225615013DF9FA36FA95913BC17E1CC7733BB59B` |

- 版本 `1.2.0`（versionCode 3）；最低 Android 8.0（API 26），target/compile SDK 35；已签名（APK Signature Scheme v2），可直接 `adb install` 或拷进手机/车机安装。
- 校验和：[dist/SHA256SUMS.txt](dist/SHA256SUMS.txt)。两个包是同一套代码的 `phone` / `car` 两个 product flavor，**互不覆盖**，同一台设备可同时装。
- **GitHub 仓库**：[lucikap/tuileme](https://github.com/lucikap/tuileme) · **Releases**：[最新版本 / 历史版本](https://github.com/lucikap/tuileme/releases/latest) · **赞赏码**：[docs/DONATION.md](docs/DONATION.md)（[原图](docs/donation-qr.png)）
- **应用内更新**：设置 → 关于 → **应用更新**；自动/手动检查 GitHub Releases，发现对应 flavor 的新版本就提示，并可「前往浏览器下载」。
- 正式包隐藏 QA 调试卡（`settingsQaCard` 在 release 中 `GONE`，模拟入口有 `BuildConfig.DEBUG` 守卫）；想体验「模拟收到新 OTA」请安装 debug 版（见下文）。
- **车机版面向横屏车机，建议屏幕高度 ≥ 600dp（基准 1280×720dp 及以上）**；手机请安装手机版。
- 发布签名使用工作区自带的 AndroidLab 开发密钥（`CN=AndroidLab`）。如果要公开分发/上架，请换成你自己的正式签名密钥重新打包。

### 版本记录

**v1.2.0（当前）**

1. **应用内更新入口**：设置 → 关于 → 应用更新。打开设置时自动检查一次 GitHub Releases，也可手动「检查更新」；有对应 flavor 的新 APK 时弹出「发现新版本 vX.Y.Z」并展示更新说明，点「前往浏览器下载」用系统浏览器打开 GitHub 下载地址。已是最新/检查失败都有明确状态，不阻塞原功能，不需要 GitHub token。
2. **GitHub 发布与版本管理**：项目独立 git 仓库，`main` 分支 + `v1.2.0` tag + GitHub Release（双 APK + 赞赏码 + SHA-256 校验）；首个 commit 为 v1.1.0 基线，后续功能提交单独可回溯。
3. **赞赏码公开**：原始赞赏码原图逐字节发布到 [docs/donation-qr.png](docs/donation-qr.png) 与 [docs/DONATION.md](docs/DONATION.md)；GitHub Release 资产中也附带一份。赞赏完全自愿。
4. 新增 `UpdateChecker` 及 8 条单测（共 105 条）；`UpdateCheckerTest` 覆盖语义化版本比较、phone/car 资产选择、缺少资产时回退 Release 页、同版本/旧版本、坏 JSON、网络失败与 API 地址。

**v1.1.0**

1. **倒计时上下翻页**：天/时/分/秒、车机主控台与悬浮窗都接入自绘 `RollingNumberView`；数字像翻页牌一样上下滚动并带一点回弹。毫秒仍逐毫秒 snap，方便读清。
2. **每月 25 日 + 提前 10 天窗口**：第二/三批计划日改为 `2027-01-25`、`2027-02-25`；计划日前不足 10 天的提前推送也算新版本（边界见下文）。
3. **全新图标 V2「BYD × OTA」**：顶部电光蓝 BYD 胶囊 + 中央超大 OTA + 琥珀雷达环 + 上下翻页箭头 + 电光蓝推送点；adaptive / legacy / monochrome 齐全，原创排版，不照搬官方红椭圆 Logo。
4. **B / C 眼别彩蛋**：协议后先选「天神之眼 C 车主」或「天神之眼 B 车主」；选 B 弹出幽默提示「不在本次ota行列，建议：推沟里」+ 摇摆表情图 + 仅供娱乐声明；不进入绑车。
5. **VIN 隐私修正**：不再内置任何真实/测试 VIN，也没有「填入测试 VIN」捷径；VIN 只由车主自己输入。文档与截图里的 VIN 都是合成占位 `LC0TEST0000000001`，不是真实车架号。

---

## 二、它完成了什么

### 1. 首启：协议门 → 眼别彩蛋 → 三步绑车

- 首次打开先读协议：**未同意不进入主界面**。协议全文直接呈现，13 节，覆盖非官方身份、VIN 用途、本地存储、预测免责、新版本判定规则、悬浮窗/自启动/通知权限、赞赏自愿、数据删除方式等。
- 勾选「我已阅读并同意…」后主按钮才启用；不勾选点按钮会 Toast 提示；「不同意」会二次确认并退出。
- 同意后进入 **「先对个暗号：你是哪一派？」**（`EyePickActivity`）：
  - **天神之眼 C 车主**（本次 OTA 主角）→ 进入绑车；
  - **天神之眼 B 车主**（围观群众）→ 弹出幽默弹窗：**「不在本次ota行列，建议：推沟里」**，配你提供的笑哭/指人/小丑表情（原附件是静态 PNG，应用给它加了摇摆 + 弹跳循环和文字逐字出现，做出「动图」感），底部完整显示 **「仅供娱乐，请勿过度解读，天神之眼B后续将推出更先进模型，敬请期待！」**。按钮「好吧，我是 C 车主」→ 继续绑车；「我再笑一会儿」→ 留在本页。选 B 不会写入档案、不会进入绑车，可反复点开。
  - 减少动效或系统关闭动画时：表情静止、文字整段显示，不逐字。
- C 路径是 3 步绑车：
  1. **VIN**：17 位字母数字校验、自动大写、内联错误、保留输入；VIN 来源帮助与隐私说明。**不预填、不内置任何 VIN**；
  2. **选车型**：34 款按 3 个批次 / 4 个品牌分组，自建单选 chip、已选摘要常驻，第二/三批明确标注「按每月 25 日估算」；
  3. **核对入列**：车型、批次、计划时刻、完整 VIN、新版本规则预告；确认后写入本机。
- 支持从设置里**编辑车辆**（预填 VIN/车型，保存后清旧缓存并重新判断）与**解除绑定**（清车辆数据、确认记录、缓存与车机值守设置，协议保留）。
- 设置里的「编辑车辆」直接进入 3 步绑车，不再经过眼别页（已有车辆视为 C 车主）。

### 2. 手机版：会盯着毫秒的「OTA 候车票」

- 深墨底 + 琥珀等待 / 电光蓝确认；顶部品牌 + 雷达扫掠；车型、脱敏 VIN、批次胶囊。
- **天 / 时 / 分 / 秒** 大数字，下面独立一条**更大的毫秒**（Barlow Condensed ExtraBold，68sp）。
- **上下翻页**：天/时/分/秒每次变化时旧数字翻出、新数字从另一侧翻入，带轻微回弹和滚动暗影；翻页时长分别 520 / 460 / 420 / 380ms。**毫秒刻意不做翻页**（1ms 一换，翻页只会糊字），逐毫秒 snap；`.846` 始终清晰。
- **倒计时 → 排队计时**：预计窗口前是「距离预计开闸还有」的倒计时，数字向下翻；**到点仍未确认**自动切换为「预计窗口已到 · 已排队」，从计划时刻起向上累计等待时长，数字向上翻，仍然精确到毫秒。第一批当前已是窗口期，所以显示「已排队」并向上计时，不会假装还能倒着数。
- 计划时刻前进度按「首批开闸 → 本批计划时刻」线性估算；**未确认最多 99.0%**，官方确认后才 100%。文案直接写「玄学版」，不装官方。
- 自动查询：默认开，周期 30 秒 / 1 分钟 / 3 分钟 / 5 分钟（默认 1 分钟）；显示下次刷新倒计时、上次询问时刻、已询问次数。手动刷新有加载态、雷达加速、触感和随机吐槽。
- **旧版本不庆祝**：查到计划日前满 10 天或更早的记录时显示「旧版本，不算数…早 10 天或以上 → 继续等新版本」，不出现蓝色、不弹祝贺。
- 减少动效或系统关闭动画时：翻页/扫掠等动效全部即时切换，布局与功能不变。
- 从设置里「QA 调试 → 模拟收到新 OTA」可验收确认态与祝贺页（仅 debug 构建）。

### 3. 车机版：横屏主控台 + 悬浮窗 + 自启动

- **横屏主控台**：左栏雷达、车型、车机值守状态与大号刷新按钮；右栏「天/时/分/秒 + 超大毫秒」主视觉（同样上下翻页）、玄学进度条、官方回执卡片。基准 1280×720dp。
- **可选悬浮窗**（设置/绑车后引导里开启）：
  - 需要系统「显示在其他应用上层」权限；未授权不会假开启；
  - 等待态：琥珀胶囊，大号毫秒倒计时，主串天/时/分/秒同样按秒翻页（320ms）、毫秒 snap；跟着系统时间逐帧刷新；
  - 旧版本/异常时有小标签，不误报；
  - **确认后立刻切换为蓝色呼吸闪烁，原样显示「难道说！！！」** 和版本/已推送副标题；
  - 可拖动；点按回到车机主控台。
- **可选开机自启动**：`BOOT_COMPLETED`（另监听 `MY_PACKAGE_REPLACED`）后恢复值守并尝试自动拉起车机主控台；Android 10+ 会按 SAW 权限/系统策略决定是否放行 Activity，即使 Activity 被拦，前台服务与悬浮窗仍会值守。部分车机还需要在系统自启动白名单里放行，应用无法绕过；设置里提供入口和说明。
- 值守服务：`specialUse` 前台服务，按设置周期自动查询；关掉自动查询时，悬浮窗仍可单独显示，但不再自动请求。App 前台时由主界面负责周期查询，避免双请求；Service 在台后按周期请求并更新悬浮窗/通知。
- 确认时会发一次三连震动 + 高优先级通知「难道说！！！OTA 已推送到你的车了」；同一次确认不会反复震动/弹通知。

### 4. 确认与祝贺

- **新版本判定**：
  - `has_update = true` 且 `push_time` 可解析；
  - 令 `planAt` 为本批计划时刻、`EARLY_WINDOW_DAYS = 10`（`864,000,000ms`）；
  - **新版本/确认**：`push_time > planAt - 10 天`（计划日前不足 10 天，或计划日当天及以后）；
  - **旧版本**：`push_time <= planAt - 10 天`（提前恰好 10 天或更早）；
  - 日期无法解析：保守按未推送；无更新：不确认。
  - 测试 VIN 实测到的 `V1.4.0 @ 2026-10-19` 对三批都是旧版本。
- 确认后写入**粘性确认**：后续查询失败/返回旧记录不会撤销确认，也不会重复提醒；切车、解绑、debug 重置才清。
- 手机/车机都在确认时自动弹祝贺页（同一次只自动弹一次，返回主界面不再循环；可点「再听一遍恭喜」重播）。
- 祝贺页：深蓝渐变 + Canvas 彩带/光环 + 震动（减少动效时跳过粒子/震动，保留页面与标题）；主标题**逐字**为：

  > **恭喜成为尊贵的天神之眼C城市领航（视觉版）车主！！！**

  （资源 `cel_title` 保留精确原文，同时用作 contentDescription；屏幕上用 3 行排版版 `cel_title_display`，避免奇怪断行。）

### 5. 设置与赞赏码

- 我的座驾卡（车型、批次、计划时刻、VIN 脱敏/显示完整、绑定日期、编辑/解绑）。
- 自动查询开关 + 周期分段；减少动效开关；应用更新；关于与数据来源声明；协议回顾；车机专属区。
- **我的个人赞赏码**：设置页展示原始赞赏码缩略图，点击进入大图页；原图逐字节保留（`ic_donation_qr.png`，md5 `684a188b336166dc0fa88f6eaf9cdb01`）；支持长按保存到相册（Android 10+ 写入 `Pictures/Tuileme`，Android 8/9 提示截图）。
- 文案写清楚：**赞赏完全自愿，不解锁功能，不影响推送结果**；也不会让 OTA 早一秒推送。作者：**Brukamen / 布鲁卡门**。

### 6. 应用内更新（GitHub Releases）

- **入口**：设置 → 关于 → **应用更新**。显示当前版本、检查状态与操作按钮；打开设置时自动检查一次，也可手动点「检查更新」重试。
- **数据源**：公开只读的 GitHub Releases API：`https://api.github.com/repos/lucikap/tuileme/releases/latest`，无需 token；不收集任何设备信息。
- **版本比较**：读取 `tag_name`（如 `v1.2.0`）与当前 `BuildConfig.VERSION_NAME`（`-debug` 后缀忽略），按数字段比较（`1.10.0 > 1.9.0`）。
- **对应 flavor 资产**：手机版找 `tuileme-phone-*.apk`，车机版找 `tuileme-car-*.apk`；若该 Release 没有本端资产，回退到 Release 页面。
- **提示**：发现新版本时弹窗「发现新版本 vX.Y.Z」，展示 GitHub Release 的更新说明；按钮「**前往浏览器下载**」用 `ACTION_VIEW` 打开 GitHub 资产下载链接（系统浏览器 / 车机浏览器），「稍后再说」关闭。**不在应用内静默下载/安装 APK。**
- **状态**：检查中 / 已是最新版本 / 发现新版本 / 检查失败（可重试）；失败不阻塞原功能，也不影响倒计时与 OTA 查询。
- **未来发版约定**：改 `app/build.gradle.kts` 的 versionCode/versionName → 构建 release → GitHub Release 用 tag `vX.Y.Z`，上传 `tuileme-phone-vX.Y.Z.apk` 与 `tuileme-car-vX.Y.Z.apk`。App 端常量集中在 `data/UpdateChecker.kt`（`lucikap/tuileme`）。

### 7. 新图标 V2「BYD × OTA」

- 顶部**电光蓝 BYD 胶囊**（原创排版字标，深墨 Barlow Condensed ExtraBold）→ 中央超大 **OTA**（暖白→琥珀渐变）→ **琥珀雷达环**（自蓝点顺时针 sweep 渐隐）→ 底部 **↑↓ 翻页箭头** → 右上环上**电光蓝推送点**；深墨底 + 琥珀左中光 + 蓝右上冷光。
- 与旧版「推」字构图明显不同；不使用比亚迪官方红色椭圆 Logo，属于粉丝原创设计。
- 72dp 可见区内实测：不透明内容最大半径 131.5px < 132px（66dp 安全圆）；48px 时 OTA 清晰、BYD 仍可辨，96/72px 两者均清晰。
- 完整预览：[15-icon-v2-preview.png](docs/screenshots/15-icon-v2-preview.png)、[16-icon-v2-432.png](docs/screenshots/16-icon-v2-432.png)、[BRAND_ASSETS.md](docs/BRAND_ASSETS.md)。

---

## 三、截图与动效演示

完整列表见 [docs/screenshots](docs/screenshots/)。旧 v1.0.0 截图已全部移除；本版截图均使用合成 VIN，不含真实车架号。

### 翻页动效演示

- [demo-rolling.gif](docs/demo-rolling.gif)（约 786KB，可直接看） / [demo-rolling.mp4](docs/demo-rolling.mp4)
- [09-phone-rolling-strip.png](docs/screenshots/09-phone-rolling-strip.png)：30fps 抽帧，秒数字 `36 → 35` 的上下翻页中间帧（旧数字上半截 + 新数字下半截同屏）。
- 手机实测录屏对应批次：第二批 `秦L DM`，倒计时 26 天 10 时，进度 8.7%（2026-12-29 13:20 左右，Asia/Shanghai）。

### 手机版

<p>
  <img src="docs/screenshots/01-eyepick.png" width="240" alt="眼别彩蛋：C 车主还是 B 车主">
  <img src="docs/screenshots/02-eyepick-b.png" width="240" alt="B 车主幽默弹窗与声明">
  <img src="docs/screenshots/03-onboarding-vin.png" width="240" alt="VIN 输入（无测试 VIN 捷径）">
  <img src="docs/screenshots/04-onboarding-model.png" width="240" alt="每月25日批次与提前10天规则">
</p>
<p>
  <img src="docs/screenshots/05-onboarding-confirm.png" width="240" alt="核对入列">
  <img src="docs/screenshots/06-phone-countdown.png" width="240" alt="第二批倒计时与上下翻页">
  <img src="docs/screenshots/07-phone-countup.png" width="240" alt="第一批窗口已到后排队计时">
  <img src="docs/screenshots/08-phone-rolling-frame.png" width="240" alt="秒数字翻页中间帧">
</p>
<p>
  <img src="docs/screenshots/10-phone-confirmed.png" width="240" alt="确认推送">
  <img src="docs/screenshots/11-celebration.png" width="240" alt="祝贺页">
  <img src="docs/screenshots/12-settings.png" width="240" alt="设置-我的座驾">
  <img src="docs/screenshots/13-settings-version-qa.png" width="240" alt="设置 v1.2.0：应用更新（已是最新）与 QA 调试卡（仅 debug）">
  <img src="docs/screenshots/17-update-dialog.png" width="240" alt="发现新版本弹窗（临时测试 Release，验证后已删除）">
</p>
<p>
  <img src="docs/screenshots/14-donation.png" width="240" alt="赞赏码大图">
  <img src="docs/screenshots/15-icon-v2-preview.png" width="360" alt="图标 V2 全套预览">
</p>

> 更新截图说明：`13` 是 v1.2.0 debug 设置页（直接启动设置，未绑车所以「我的座驾」为空；正式使用会显示已绑车辆）；`17` 用临时 `v1.2.1` Release 触发「发现新版本」，验证完已删除该 Release/tag，线上 latest 仍是 `v1.2.0`。无真实 VIN。

### 车机版

<p>
  <img src="docs/screenshots/20-car-eyepick.png" width="620" alt="车机横屏眼别选择">
  <img src="docs/screenshots/21-car-eyepick-b.png" width="620" alt="车机 B 车主幽默弹窗">
</p>
<p>
  <img src="docs/screenshots/22-car-onboarding-vin.png" width="620" alt="车机 VIN 输入">
  <img src="docs/screenshots/23-car-onboarding-confirm.png" width="620" alt="车机核对入列">
</p>
<p>
  <img src="docs/screenshots/24-car-setup.png" width="620" alt="车机绑车后的可选权限引导">
  <img src="docs/screenshots/25-car-dashboard.png" width="620" alt="车机横屏主控台 + 琥珀悬浮窗（翻页中间帧）">
</p>
<p>
  <img src="docs/screenshots/26-car-overlay-blue.png" width="620" alt="确认后悬浮窗蓝闪『难道说！！！』（上一轮已验证，功能未改）">
</p>

> 车机 `25-car-dashboard.png` 为本轮 1920×1080 / 240dpi（1280×720dp）实测：第二批、2027.01.25、按 25 日估算、合成 VIN、主控台翻页中间帧 + 琥珀悬浮窗。`26` 蓝闪截图沿用上一轮 v1.0.0 的已验收证据；本轮蓝闪/开机自启未在最终包上重跑（见 QA 边界）。

---

## 四、真实接口与判定规则

### 接口来源

从官方 H5 页面 `https://csccim.byd.com/H5/mobile/otaQuery` 的 SPA 代码（chunk `chunk-de262ca0.50cbc70c.js`）中还原出查询流程；2026-12-29 实测可用：

1. `POST {base}?s=Customer.SanFang.getOtaEncryptStr`，表单 `param=<VIN>` → `encryptData`（JWT）；
2. `POST {base}?s=Customer.SanFang.getOtaUpdateInfo`，表单 `vin=<VIN>&encryptData=<JWT>` → OTA 数据。

按品牌使用官方各自的 H5 域名（均实测可访问，H5 代码确认）：

| 品牌 | base | Referer |
| --- | --- | --- |
| 王朝网 / 海洋网 | `https://csccim.byd.com/` | `https://csccim.byd.com/H5/mobile/otaQuery` |
| 腾势 | `https://csccim.tengshiauto.com/` | `https://csccim.tengshiauto.com/H5/mobile/otaQuery` |
| 方程豹 | `https://csccopen.fangchengbao.com/im/` | `https://csccopen.fangchengbao.com/im/H5/mobile/otaQuery` |

> 非官方公开 H5 接口，随时可能变更/失效；应用只做查询，不绕过登录、不抓取非公开数据、不保存账号密码。

### 关于 VIN 的隐私说明

- **应用不内置任何真实 VIN**。首次绑车必须由车主自己输入；设置里可以切换完整显示/脱敏显示。
- 需求验证阶段用**你提供的测试 VIN** 实测过接口：返回一条 `V1.4.0 @ 2026-10-19 00:00:00` 的记录。按新规则它比三批计划日都早超过 10 天，所以仍是旧版本。
- 按你的要求，该 VIN 已从 App、测试快捷入口、源码、测试夹具和文档中移除；**本文档/截图中的 VIN 统一为合成占位 `LC0TEST0000000001`**，不对应任何真实车辆，也不要拿它推断真实查询结果。相关接口/判定测试保留的是那次实测返回的日期/版本字段，VIN 字段已替换为合成值。
- VIN 只保存在本机 `SharedPreferences`，只发送到对应品牌官方 OTA 查询域名；日志不写完整 VIN。

### 批次计划时刻（Asia/Shanghai）

| 批次 | 计划开闸 | 车型数 | 说明 |
| --- | --- | --- | --- |
| 第一批 | `2026-12-27 00:00:00` | 5 | 官方已开启 |
| 第二批 | `2027-01-25 00:00:00` | 13 | 按「每月 25 日」估算，非官方精确时刻 |
| 第三批 | `2027-02-25 00:00:00` | 16 | 按「每月 25 日」估算，非官方精确时刻 |

**34 款车型**：

- 第一批（5）：方程豹 钛7；王朝网 汉、宋Pro DM-i；海洋网 海豚、海狮06。
- 第二批（13）：方程豹 钛3；王朝网 第三代唐EV、元UP、宋L DM、秦L DM、秦L EV、秦MAX；海洋网 海豹06 DM、海豹06 EV、海豹06GT、海狮05 EV、海鸥、宋PLUS。
- 第三批（16）：腾势 D9、N7；方程豹 豹5；王朝网 唐DM、宋Ultra、秦PLUS、元PLUS、夏、宋L EV；海洋网 海豹EV、海豹07、第二代海豹07、海豹05 DM、海狮07 DM、海狮07 EV、海狮05 DM。

### 提前 10 天窗口（新版本判定）

- 常量：`EARLY_WINDOW_DAYS = 10`，`EARLY_WINDOW_MILLIS = 864,000,000ms`。
- `confirmed = hasUpdate && pushAt != null && pushAt > planAt - 10 天`（**严格大于**）。
- 对第二批（计划 `2027-01-25 00:00:00`）：
  - `2027-01-15 00:00:00.000`（提前整 10 天）→ 旧版本，不确认；
  - `2027-01-15 00:00:00.001` ～ `2027-01-24 23:59:59.999` → 提前不足 10 天，确认；
  - `2027-01-25 00:00:00` 及以后 → 确认。
- 第一批边界：`2026-12-17 00:00:00.000` 旧，`.001` 起确认；第三批边界：`2027-02-15 00:00:00.000` 旧，`.001` 起确认。
- 提前确认同样会写入粘性确认、进度 100%、参与祝贺/蓝态，不需要等到计划日。
- 日期支持 `yyyy-MM-dd HH:mm:ss`、`yyyy-MM-dd HH:mm`、`yyyy-MM-dd`、`yyyy年M月d日 HH:mm`、`yyyy年M月d日`、`yyyy/MM/dd HH:mm`，均按 Asia/Shanghai。日期缺失/乱码：保守按未推送。

### 进度算法

- 确认 → 100%；
- 未确认但已到计划时刻 → 99% 封顶；
- 未到计划时刻 → 从 `2026-12-27 00:00` 到该批计划时刻线性映射并乘以 99；
- 2026-12-29 12:00 时：第二批约 **8.5%**、第三批约 **4.1%**（测试断言 8.534% / 4.125%）；由于时间推进，截图时刻 13:20 左右显示 **8.7%**。
- 预计窗口前倒数剩余，窗口后正向累计已等待；两段都精确到毫秒。官方确认后进入确认态，不再倒数/计时。
- 更多实现与边界见 [docs/CORE_CONTRACT.md](docs/CORE_CONTRACT.md) 与 [docs/API_NOTES.md](docs/API_NOTES.md)。

### 容错

- `40015` 签名过期或实测 JWT/VIN 不匹配（`ret=0` 空 msg）→ 重新取签名串，最多重试 2 次；
- 其他业务码（40011/40013/40014/40016）、HTTP 错误、超时、断网、非 JSON → 中文可读提示，保留已有记录/粘性确认，自动查询按周期重试；
- 日志不记录完整 VIN/JWT/表单；服务端回显的 VIN 也会脱敏；
- 请求单飞 + 切换车辆时丢弃旧请求结果，避免把旧车结果写到新车上。

---

## 五、构建与测试

环境：工作区 `toolchain` 自带的 JDK 17 / Android SDK 35 / Gradle 8.9 / AGP 8.7.3 / Kotlin 2.0.21。

```powershell
cd D:\Androidcodingdir
. .\scripts\env.ps1
cd apps\tuileme

# 单元测试（105 条，纯 JVM）
.\gradlew.bat :app:testPhoneDebugUnitTest --console=plain

# 构建手机/车机正式包（R8 + 资源压缩 + 开发密钥签名）
.\gradlew.bat :app:assemblePhoneRelease :app:assembleCarRelease --console=plain

# 构建 debug 包（含 QA 调试卡与「模拟收到新 OTA」）
.\gradlew.bat :app:assemblePhoneDebug :app:assembleCarDebug --console=plain
```

产物：

- 正式包：`app/build/outputs/apk/phone/release/app-phone-release.apk`、`app/build/outputs/apk/car/release/app-car-release.apk`；`dist/` 是它们的拷贝。
- Debug：`app/build/outputs/apk/phone/debug/app-phone-debug.apk`、`app/build/outputs/apk/car/debug/app-car-debug.apk`；包名带 `.debug`，可与正式包共存。

**单元测试 105 / 105 通过**：8 个测试类（车型目录 14、判定/进度 23、VIN 4、记录编解码 5、API 解析/重试/请求头 25、仓库状态机 18、Store 8、**更新检查 8**）。v1.1.0 从 94 条增加到 97 条（三批 10 天窗口毫秒边界、提前确认粘性、真实旧记录对三批均旧、提前确认进度 100%）；v1.2.0 加入 `UpdateCheckerTest` 8 条（语义化版本比较、phone/car 资产选择、缺少资产回退 Release 页、同版本/旧版本、坏 JSON、网络失败、API 地址）。

调试彩蛋（仅 debug）：设置页最下方 QA 调试卡 →「模拟收到新 OTA」/「重置为等待中（清除确认/缓存）」。模拟记录会写入 `V1.5.0`，`push_time = max(now, 计划时刻)`，因此第二/三批也能验证蓝态与祝贺。正式包中该卡为 `GONE` 且模拟方法有 `if (!BuildConfig.DEBUG) return` 守卫；release 不展示（本轮 release 静态核对 + 上一轮同分支 UI 实测；见 QA）。

---

## 六、工程结构

```
apps/tuileme/
├─ app/src/main/java/com/androidlab/tuileme/
│  ├─ data/       车型目录、真实 OTA API、判定/进度、Repository、AppStore、OtaStateBus…
│  │              UpdateChecker.kt 为 GitHub Releases 更新检查（纯 JVM 可测）
│  ├─ ui/         手机/车机主控台、协议门、眼别彩蛋、绑车、设置、赞赏码、祝贺页、自绘控件
│  │              （widgets/RollingNumberView.kt 为共享上下翻页数字 View）
│  ├─ service/    车机值守：MonitorController、OtaMonitorService、OverlayController、BootReceiver
│  └─ util/       权限跳转
├─ app/src/main/res/
│  ├─ layout/     手机竖屏页面 + 车机横屏页面（含 layout-land/activity_eye_pick.xml）+ 悬浮窗
│  ├─ drawable/   自建矢量图标、eye_* 彩蛋资源、图标 V2 前景/背景/monochrome
│  ├─ drawable-nodpi/ icon 432、eye_b_clown.png（用户附件）、赞赏码原图
│  ├─ mipmap-*dpi/ + mipmap-anydpi-v26/  V2 adaptive/legacy 图标
│  ├─ font/       Barlow Condensed（OFL，见 docs/FONT_LICENSE_OFL.txt）
│  ├─ raw/agreement.txt
│  └─ values*/    深色设计令牌、各模块文案/样式
├─ app/src/car/AndroidManifest.xml   仅 car flavor 合并：悬浮窗/开机广播/前台服务
├─ app/src/test/  105 条 JVM 单测
├─ docs/          API 笔记、设计系统、协议、QA 报告、截图、动效演示、字体许可、DONATION.md + donation-qr.png
└─ dist/          手机版/车机版正式 APK + 校验和
```

设计系统见 [docs/DESIGN_SYSTEM.md](docs/DESIGN_SYSTEM.md)，品牌资产见 [docs/BRAND_ASSETS.md](docs/BRAND_ASSETS.md)，协议与隐私说明见 [docs/LEGAL.md](docs/LEGAL.md)。

### 权限说明

| 权限 | 手机版 | 车机版 | 用途 |
| --- | --- | --- | --- |
| INTERNET / ACCESS_NETWORK_STATE | ✅ | ✅ | 查询官方 OTA 接口 |
| POST_NOTIFICATIONS | 已声明（无通知场景，不发起运行时请求） | ✅（Android 13+ 运行时请求） | 车机值守通知 / 确认提醒 |
| VIBRATE | ✅ | ✅ | 刷新、确认祝贺触感 |
| SYSTEM_ALERT_WINDOW | ❌ | ✅ | 可选悬浮窗；开启时跳系统授权页 |
| RECEIVE_BOOT_COMPLETED | ❌ | ✅ | 可选开机自启动 |
| FOREGROUND_SERVICE / SPECIAL_USE | ❌ | ✅ | 车机值守前台服务 |

**不申请**：通讯录、定位、相机、短信、存储写（长按保存走 MediaStore，Android 10+ 无需存储权限）。

---

## 七、数据与隐私

- VIN、车型、设置、最近查询结果只保存在本机 `SharedPreferences`（`tuileme_store`）；`allowBackup=false`，不参与系统云备份。
- VIN 只发送到对应品牌官方 OTA 查询域名，不经过作者服务器；无账号系统、无广告 SDK、无第三方统计。
- **软件不内置真实 VIN**；文档/截图里的 `LC0TEST0000000001` 是合成占位。真实 VIN 不会再出现在源码、测试夹具、构建产物或交付文档中。
- 解绑会清空 VIN/车型/OTA 缓存/确认记录/询问次数，并关闭车机悬浮窗/自启动；协议同意记录保留。卸载即全部清除。
- 赞赏码是静态图片资源，不读取、不上传任何信息。
- B/C 眼别选择仅是本地 UI 彩蛋，不写车辆档案、不上传；B 车主不会进入绑车或查询。
- 详细条款见应用内协议与 [docs/LEGAL.md](docs/LEGAL.md)（合理免责/信息使用说明，不构成法律意见；正式商用请找律师复核）。

---

## 八、已验证与边界

完整验证记录见 [docs/QA_REPORT.md](docs/QA_REPORT.md)。摘要：

- ✅ **105 条单测全部通过**（8 类，0 失败/0 错误）；两个 release 构建成功，v2 签名验证通过，版本 `1.2.0`；公开仓库与 Release `v1.2.0` 已发布（双 APK、赞赏码、SHA256SUMS）。
- ✅ 手机 debug 端到端（模拟器 1080×2400 / 420dpi）：协议 → EyePick（B 弹窗逐字/表情动效 + C 路径）→ 合成 VIN 绑车（海豹06 DM / 秦L DM 等）→ 第二批倒计时 8.7%、10 天窗口文案 → 第一批「已排队」向上计时 → 翻页录制/GIF → 设置 v1.1.0 → QA 模拟确认 → 祝贺页 → 蓝态 Dashboard。
- ✅ **应用内更新实测（v1.2.0 手机 debug）**：设置自动检查真实公开 API → `已是最新版本 v1.2.0`（`13-settings-version-qa.png`）；临时发布 `v1.2.1` 测试 Release 后手动检查 → 弹窗「发现新版本 v1.2.1」+ 临时更新说明（`17-update-dialog.png`）；点「前往浏览器下载」成功拉起 Chrome（首次运行页）；验证后临时 Release 与 tag 已删除，公开 latest 已恢复为 `v1.2.0`。Car 端更新检查共用同一设置页与 `UpdateChecker`，编译通过；未在车机实测浏览器下载。
- ✅ 车机 debug（1920×1080 / 240dpi，1280×720dp）：协议 → 眼别选择（横屏两卡）→ B 弹窗 → C → 合成 VIN 绑车 → 核对 → 可选权限/悬浮窗引导 → 重启后进入主控台，实测到新日期/新文案/翻页中间帧 + 琥珀悬浮窗；悬浮窗开关在等待态下显示 checked。
- ✅ 真实接口：用你提供的测试 VIN 实测到 `V1.4.0 @ 2026-10-19` 旧版本；腾势/方程豹域名返回成功；这些实测 VIN 不在交付物中复述。合成 VIN 不参与真实查询断言。
- ⚠️ **车机确认蓝闪 / 开机自启 / 车机祝贺**：v1.0.0 上一轮已在模拟器验收；v1.1/v1.2 改动后编译与 105 条单测通过，但最终包在车机模拟器上**未重跑**蓝闪/自启（模拟器多次崩溃），`26-car-overlay-blue.png` 是上一轮证据。车机确认判定与悬浮窗逻辑由 core 单测 + 编译 + 代码审阅覆盖。
- ⚠️ **Release 端到端**：v1.2.0 release 完成构建、签名、版本/权限/图标资源核对、包内扫描（无真实 VIN、无旧日期/旧仓库 URL）；应用内更新 UI 用 debug 包实测，release 未再安装走一遍；release 的 QA 隐藏由 `BuildConfig.DEBUG` 控制（代码核对；上一轮同分支已 UI 实测）。本轮未在真机安装 v1.2.0（真机上仍是旧 v1.0.0，见 QA 过程事故说明）。
- ⚠️ 真实新 OTA 的确认/祝贺：测试 VIN 返回旧版本，真实确认路径由 23 条判定 + 25 条 API + 18 条仓库单测覆盖；界面确认态/祝贺/蓝态用 debug 模拟（`push_time = max(now, planAt)`）验证。真实环境只需满足 `push_time > planAt - 10 天` 即走同一路径。
- ⚠️ 计划日为每月 25 日估算（第二/三批），非官方精确时间；第一批 `2026-12-27` 为官方已开启。
- ⚠️ 没有真实比亚迪车机硬件；车机布局/悬浮窗在 Android 15 模拟器验证。不同车机厂商对自启动/后台/悬浮窗的管家策略可能不同，应用已做提示与入口，但无法保证每家都放行。
- ⚠️ 车机版是横屏形态，建议 ≥600dp 高；手机请装手机版。
- ℹ️ 保留了少量非阻断 lint 提示；不影响编译、安装与已验证功能。
- ℹ️ 接口为公开 H5 的非官方调用方式，可能变更；车型批次信息来自需求提供的公开批次，不保证后续官方调整。

---

## 九、作者与致谢

- 创意、产品与实现：**Brukamen / 布鲁卡门**（独立非官方粉丝项目）
- GitHub：[lucikap/tuileme](https://github.com/lucikap/tuileme)（公开仓库；作者昵称 Brukamen）
- 字体：Barlow Condensed（SIL Open Font License 1.1，见 [docs/FONT_LICENSE_OFL.txt](docs/FONT_LICENSE_OFL.txt)）
- 赞赏码：用户提供的原始图片，原样保留并公开在 [docs/donation-qr.png](docs/donation-qr.png) 与 [docs/DONATION.md](docs/DONATION.md)；赞赏完全自愿，不解锁功能，不影响任何查询/推送结果。
- 表情素材：用户提供的笑哭/指人/小丑图片，原图保留在 `res/drawable-nodpi/eye_b_clown.png`，应用只叠加摇摆/弹跳位移动画。
- 特别声明：本应用与比亚迪及其关联公司、经销商无任何关联、合作或授权；不使用官方 Logo 与官方素材；界面中的「天神之眼 C / 城市领航（视觉版）」仅用于说明适用车型与升级内容。

---

## 十、GitHub 与赞赏

<p>
  <img src="docs/donation-qr.png" width="260" alt="Brukamen 的赞赏码">
</p>

- **仓库**：[https://github.com/lucikap/tuileme](https://github.com/lucikap/tuileme)（`main` 分支；`v1.2.0` tag）
- **下载**：[Releases · v1.2.0](https://github.com/lucikap/tuileme/releases/tag/v1.2.0) · [最新 Release](https://github.com/lucikap/tuileme/releases/latest)
- **Release 资产**：`tuileme-phone-v1.2.0.apk`、`tuileme-car-v1.2.0.apk`、`SHA256SUMS.txt`、`tuileme-donation-qr.png`
- **赞赏页**：[docs/DONATION.md](docs/DONATION.md)（也发布在 GitHub 仓库与 Release 资产中）
- 赞赏二维码与 App 内使用同一张原图，逐字节一致（MD5 `684a188b336166dc0fa88f6eaf9cdb01`）。**赞赏完全自愿，不解锁功能，不影响 OTA 推送结果，也不会让官方早一秒推送。** 扫码前请确认收款方为 **Brukamen / 布鲁卡门**；量力而行。
- 反馈：欢迎在 GitHub Issues 提车型批次变化、车机显示问题或更新检查异常（请勿在 Issue 里贴完整 VIN）。

**愿你今天不用再点开这个 App —— 因为已经推了。**
