# QA 报告 · 推了么 v1.2.0（翻页规则轮 + GitHub 发布 / 应用内更新）

日期：2026-12-29（Asia/Shanghai）  
环境：Windows + Android 15 模拟器 AVD `android35`（SDK 35），adb 显式指定 `emulator-5554`；本轮未在真机安装 v1.2.0（真机上仍是用户自己装的旧 v1.0.0）。  
测试方式：`adb` 安装/启动/截图/录屏、UIAutomator 辅助、真实接口请求与 logcat；JVM 单测 **105 条**；GitHub 公开仓库/Release/API 实测。

> 隐私：本报告不复述任何真实 VIN。截图与示例中的 `LC0TEST0000000001` 是**合成占位**，不对应真实车辆；实测阶段曾使用你提供的测试 VIN，但未保留在源码、测试夹具、APK 或交付文档中。

## 0. v1.2.0：GitHub 发布 + 应用内更新（本轮新增验收）

- **公开仓库**：[lucikap/tuileme](https://github.com/lucikap/tuileme)，默认分支 `main`；提交 `835dbaa`（v1.1.0 基线）、`55badf5`（v1.2.0 应用更新入口），文档/截图随后提交。
- **Release**：[v1.2.0](https://github.com/lucikap/tuileme/releases/tag/v1.2.0)（id 501924227）；资产 `tuileme-phone-v1.2.0.apk` 2,758,691 B、`tuileme-car-v1.2.0.apk` 2,783,091 B、`tuileme-donation-qr.png` 217,763 B、`SHA256SUMS.txt`；公开 API `/releases/latest` 实测返回 `tag_name=v1.2.0`、`draft=false`、`prerelease=false`。
- **赞赏码公开**：`docs/donation-qr.png` 与 `docs/DONATION.md` 已提交；QR 与 App 内 `ic_donation_qr.png` 逐字节一致（MD5 `684a188b336166dc0fa88f6eaf9cdb01`），Release 也附带 `tuileme-donation-qr.png`。
- **更新检查单测**：`UpdateCheckerTest` 8 条全部通过；覆盖语义化版本（1.10.0 > 1.9.0、debug 后缀忽略）、phone/car 资产选择、无对应资产回退 Release 页、同/旧版本、坏 JSON、网络失败、API 地址。
- **更新 UI 实测**（v1.2.0 debug，手机 1080×2400/420dpi；为了避开崩溃的引导流程，用 `adb root` 直接启动 `SettingsActivity`，所以截图里「我的座驾」为空，不代表默认流程）：
  1. 打开设置自动检查真实公开 API → 状态「已是最新版本 v1.2.0」、版本徽章 `v1.2.0`（`13-settings-version-qa.png`）。
  2. 临时创建 `v1.2.1` 测试 Release（id 501929473，上传名为 `tuileme-phone-v1.2.1.apk` 的测试资产）→ 手动点「检查更新」→ 弹窗标题「发现新版本 v1.2.1」，正文 `当前版本 v1.2.0 → 最新版本 v1.2.1` + 临时更新说明 + 「下载将在浏览器中打开 GitHub Releases。」；按钮「稍后再说」「前往浏览器下载」（`17-update-dialog.png`）。
  3. 点「前往浏览器下载」→ 系统 focus 切到 `com.android.chrome/org.chromium.chrome.browser.firstrun.FirstRunActivity`，证明 `ACTION_VIEW` 成功交给浏览器；Chrome 为首次启动页，**未在模拟器里实际完成 APK 下载**。
  4. 验证后已删除临时 Release 与 tag `v1.2.1`；等待缓存过期后公开 API 再次确认 latest = `v1.2.0`、release list 仅 `v1.2.0`。
- **包内静态检查**（解压 dex/arsc 后扫描）：两 flavor 都包含 `api.github.com/repos/lucikap/tuileme/releases/latest` 与各自资产前缀（phone 含 `tuileme-phone-`、car 含 `tuileme-car-`）；无真实 VIN、无旧日期 `2027.01.31/2027.02.28`、无旧仓库 `Brukamen/tuileme`；`app/build.gradle.kts` versionName 1.2.0 / versionCode 3。
- **未在车机 UI 实测更新检查**：车机与手机共用 `SettingsActivity` 与 `UpdateChecker`，编译通过、单测覆盖；模拟器不稳定未再跑车机设置弹窗/车机浏览器。

## 1. 构建与测试

| 项 | 命令/方式 | 结果 |
| --- | --- | --- |
| JVM 单测 | `.\gradlew.bat :app:testPhoneDebugUnitTest --console=plain`（v1.2.0 重建后） | **BUILD SUCCESSFUL**；8 类、**105 条、0 失败、0 错误、0 跳过** |
| 手机正式包 | `:app:assemblePhoneRelease` | **BUILD SUCCESSFUL**；`tuileme-phone-v1.2.0.apk` 2,758,691 B |
| 车机正式包 | `:app:assembleCarRelease` | **BUILD SUCCESSFUL**；`tuileme-car-v1.2.0.apk` 2,783,091 B |
| 签名 | `apksigner verify --verbose` | 两包 **Verifies**，APK Signature Scheme v2：true |
| 版本/标签 | `aapt dump badging` | 两包 versionName `1.2.0`、versionCode `3`；标签「推了么」/「推了么·车机」 |
| Debug 包 | `:app:assemblePhoneDebug :app:assembleCarDebug` | 成功；用于本轮 UI 全流程验收 |
| 权限 | `aapt dump badging` | 手机版无 `SYSTEM_ALERT_WINDOW`/`RECEIVE_BOOT_COMPLETED`/FGS；车机版保留 |
| 包内扫描 | Python 解压 dex/arsc 后扫描 release APK | 无真实 VIN、无旧日期 `2027.01.31/2027.02.28`、无旧计划日文案；含 EyePick 文案、25 日文案、`lucikap/tuileme` 更新 API 与对应 flavor 资产前缀、v1.2.0 |

**测试类明细（105）**：VehicleCatalogTest 14 / OtaEvaluatorTest 23 / VinValidatorTest 4 / OtaRecordCodecTest 5 / OtaApiClientTest 25 / OtaRepositoryTest 18 / AppStoreTest 8 / **UpdateCheckerTest 8**。  
v1.1.0 从 94 → 97：新增/强化三批 10 天窗口毫秒边界（`planAt-10d` 整旧、`+1ms` 确认、`planAt-1ms`/`planAt` 确认、提前确认 progress=100/confirmKey 非空/首次确认与粘性）、真实旧记录（V1.4.0@2026-10-19）对三批仍旧、提前 5 天确认、提前 10 天仍旧；v1.2.0 再 +8 条更新检查单测。

## 2. 屏幕几何

- 手机：`wm size reset; wm density reset` → 1080×2400，420dpi（约 411×914dp）。
- 车机：本轮最终截图为 `wm size 1920x1080; wm density 240; user_rotation 1` → 1920×1080，240dpi（1280×720dp 基准）；部分较早截图（`21` 弹窗、`24` 设置引导）为 `2400×1080`（1600×720dp）。两种宽度都正常。
- 模拟器在本轮后段多次崩溃（日志无 App FATAL）；车机最终只完成到「等待主控台 + 琥珀悬浮窗」，见 §6 边界。

## 3. 新规则与真实接口

- 第二批计划时刻 `2027-01-25 00:00:00`，第三批 `2027-02-25 00:00:00`，`isEstimated=true`；文案全部改为「按每月 25 日 00:00 估算，非官方精确时刻」。旧日期与「月底」在源码/布局/资源中已清零。
- 新版本判定：`confirmed = hasUpdate && pushAt != null && pushAt > planAt - 10 天`（严格大于）。三批边界由 `OtaEvaluatorTest` 毫秒级覆盖；`OtaRepositoryTest` 覆盖首次确认/粘性；`OtaApiClientTest` 覆盖旧记录对三批仍旧、提前 5 天确认、提前 10 天旧。
- 实测阶段（使用你提供的测试 VIN）：返回 `V1.4.0 @ 2026-10-19 00:00:00`，按新规则对三批均为旧版本；腾势/方程豹域名 `ret=200`。该实测 VIN 已按要求从 App/测试/文档移除；最终构建未再把它写入任何位置，也没有「填入测试 VIN」入口。
- 最终 UI 验收使用**合成 VIN** `LC0TEST0000000001`：真实接口返回无更新（`has_update=false`），界面进入正常等待态；这不代表真实车辆结果。截图中的脱敏显示为 `LC0TE••••••••0001`。
- 旧版本 UI 提示在移除 VIN 之前、用你提供的 VIN 实测过：显示「旧版本，不算数。官方查到 V1.4.0（推送时间 2026-10-19 00:00:00），比本批计划日 2026.12.27 早 10 天或以上 → 继续等新版本」；不弹祝贺、不变蓝、进度 99.0%。该截图因含 VIN 已不随交付物保留。
- 进度：2026-12-29 12:00 时第二批 8.534%、第三批 4.125%（单测断言）；截图时刻约 13:20 第二批显示 **8.7%**、倒计时 `26天 10时…`。第一批窗口已到后 `99.0%`。
- 自动刷新 30s、手动刷新、粘性确认、错误/重试等沿用上一轮已验证逻辑；单测通过；本轮未逐项重跑自动刷新计时（UI 验证期间自动查询持续工作，日志有 fetch 成功）。

## 4. 本轮功能验收矩阵

| 需求 / 行为 | 结果 | 证据 / 备注 |
| --- | --- | --- |
| 上下翻页倒计时（手机） | ✅ | `06/08/09`、`demo-rolling.gif/mp4`；30fps 抽帧可见旧数字上半截 + 新数字下半截同屏；天/时/分/秒 520/460/420/380ms，带回弹/暗影 |
| 上下翻页（车机主控台 + 悬浮窗） | 主控台 ✅ / 悬浮窗随共享 View 编译 | `25-car-dashboard.png` 主控台秒数字翻页中间帧 + 悬浮窗；悬浮窗 320ms 方向/时长由 car agent 编译核对，未独立录屏 |
| 毫秒 snap、不糊字 | ✅ | 截图 `.934` / `.903` 等清晰；`RollingNumberView` ms 用 `animate=false`、duration 0 |
| 倒计时递减（第二批） | ✅ | `06`：26 天 10 时、8.7%；实际间隔采样递减 |
| 窗口已到后「已排队」向上计时（第一批） | ✅ | `07-phone-countup.png`：间隔采样 19:47 → 19:49、毫秒变化、99.0%；按用户确认恢复保留 |
| 第二批/第三批日期 = 每月 25 日 | ✅ | `04/05/06/13/25`；单测 14 条车型目录 + 三批边界；源码/文档无旧日期 |
| 提前不足 10 天也算新版本 | ✅（单测+核心） | 三批 `-10d` 整旧、`+1ms` 确认、`-1ms`/计划整点确认；progress=100、confirmKey、粘性；UI 确认路径用模拟确认 |
| 旧版本不算推送 | ✅（核心+UI 前期实测） | 真实旧记录对三批均旧；`hasOldUpdate`/不确认；旧版本提示实际显示过（不保留带 VIN 截图） |
| 图标 V2（BYD + OTA） | ✅（预览+构建） | `15/16`、`docs/BRAND_ASSETS.md`、`docs/icon-v2-preview.png`；aapt application-icon 指向 `res/BW.xml`（零压缩自适应资源），资源链接 exit 0；本轮未打开桌面实拍 |
| B/C 眼别选择（协议后、绑车前） | ✅ | `01/20`；C 卡进 Onboarding；设置编辑仍直达 Onboarding；已有 profile 进入 EyePick 会跳 MainActivity（代码） |
| B 车主弹窗：原句、声明、表情、按钮 | ✅（主流程） | `02/21`；原句逐字 `不在本次ota行列，建议：推沟里`，排版在逗号后换行；底部逐字含末尾「！」；表情图原附件为静态 PNG，应用叠加摇摆+弹跳循环（代码）与逐字出现（不同等待时刻截图可见逐字进度不同，已验证）；「好吧，我是 C 车主」→ 进入 Onboarding 实测；B 路径无 store 写入（代码核对） |
| B「我再笑一会儿」留页/可重复打开 | 代码路径 | 按钮与 dismiss-only 分支存在、编译通过；本轮实际点击走的是「好吧，我是 C 车主」，未单独点验留页与二次打开 |
| reduceMotion（翻页/弹窗） | 代码路径 | Widget 检测 `areAnimatorsEnabled` 与 `setAnimationsEnabled`；EyePick 停摇摆和逐字、直接整段显示；本轮未逐项切换系统设置验证 |
| VIN 不在软件/文档中 | ✅ | App 无测试 VIN 按钮/内置；`aapt` 包内扫描无真实 VIN；测试/文档统一合成占位；源码/测试全局搜索无真实 VIN/尾号 |
| 设置页版本 v1.2.0 / QA 仅 debug | ✅（debug）/ 静态（release） | `13`：v1.2.0 + QA 卡可见（直接启动设置，未绑车所以座驾卡为空）；release 的 `settingsQaCard` 由 `BuildConfig.DEBUG` 设 GONE、模拟方法有 DEBUG 守卫（代码核对；上一轮同分支 UI 实测隐藏）；未安装 release 走 UI |
| 应用内更新：自动检查 / 已是最新 | ✅ | v1.2.0 debug 手机设置页自动调用真实 `releases/latest` →「已是最新版本 v1.2.0」；`13-settings-version-qa.png` |
| 应用内更新：发现新版本提示 | ✅（临时 Release） | 临时 `v1.2.1` Release + 测试资产 → 手动「检查更新」→「发现新版本 v1.2.1」弹窗、说明、两按钮；`17-update-dialog.png`；验证后 Release/tag 已删，latest 恢复 v1.2.0 |
| 应用内更新：前往浏览器下载 | ✅（拉起浏览器） | 点按钮 focus 切到 `com.android.chrome/...FirstRunActivity`；Chrome 首次启动页，未完成实际 APK 下载；`ACTION_VIEW` 入口有效 |
| 应用内更新：车机端 | 编译 + 单测 | 与手机共用 SettingsActivity/UpdateChecker；car debug v1.2.0 安装启动到主控台；未在车机设置页再跑一次更新弹窗/浏览器 |
| GitHub 公开仓库 / Release / 赞赏码 | ✅ | `lucikap/tuileme` 公开；`v1.2.0` Release 四资产；`/releases/latest` 公开返回 v1.2.0；`docs/donation-qr.png` 与原图 MD5 一致，随仓库/Release 发布 |
| 手机 QA 模拟确认 → 祝贺 → 确认态 | ✅ | `10/11`：V1.5.0、2027-01-25 00:00:00、合成 VIN、精确标题、100%、「官方已确认」蓝态；返回不再自动弹 |
| 车机等待态主控台 + 琥珀悬浮窗 | ✅ | `25`：1920×1080，第二批/2027.01.25/按 25 日估算/合成 VIN/8.7% + 悬浮窗（重启后仍显示，设置里开关 checked=true） |
| 车机蓝闪「难道说！！！」/祝贺/开机自启 | 沿用上一轮 | v1.0.0 已在模拟器验收（见 `26`）；本轮代码改动后**未重跑**（模拟器崩溃），由编译 + core 单测 + 代码审阅覆盖 |
| 车机引导/权限/悬浮窗开关 | ✅（等待态） | `24`；appops 授权并到车机主控台后显示琥珀悬浮窗；重启后仍显示、设置里开关 checked=true（持久化） |
| 赞赏码原图保留 | ✅（未改动） | 本轮未改 `ic_donation_qr.png`；原 md5 `684a188b336166dc0fa88f6eaf9cdb01` 与上一轮一致；`14` 沿用原图截图 |

## 5. 本轮修复与调整

1. **滚动数字组件**（`RollingNumberView`）：从 TextView 改为自绘翻页，等宽数字槽位 + 上下暗影 + 过冲回弹；`onMeasure` 按最大数字槽宽计算，避免裁切；毫秒不翻页以免高频糊字。手机/车机主控台/悬浮窗全部接入。
2. **B 弹窗主句断行**：初版自动换行把「行列」拆开；新增仅排版用的 `eye_b_dialog_main_display`（在「建议」前换行，原句资源 `eye_b_dialog_main` 保持逐字不变）。末尾「！」曾因截图早于逐字完成看似缺失，延长等待后完整显示，非裁剪。
3. **VIN 隐私**：删除 `OnboardingActivity.TEST_VIN`、`fillTestVin()`、`btnTestVin`/`tvTestVinNote`、3 条 `ob_test_vin_*` 字符串、布局源码/测试夹具/文档里的真实 VIN；`VinValidator` 示例改为合成 VIN。`docs/LEGAL.md`、`agreement.txt` 中相关举例改为不复述 VIN。
4. **倒计时口径确认**：核对中曾把窗口期改为「归零保持」，按用户确认恢复为原来的「到点后从计划时刻向上累计排队时长」；手机/车机/悬浮窗/通知全部一致恢复并复测第一批 99.0% 向上计时。
5. **图标 V2**：旧「推」字图标全部替换为 BYD 胶囊 + OTA + 雷达环 + 箭头；adaptive/legacy/monochrome 与 `BRAND_ASSETS.md` 重做，旧版生成脚本保留归档不可误跑。
6. **旧截图清理（v1.1.0 轮）**：v1.0.0 的 30 张旧截图全部移除，替换为 v1.1.0 的 23 张（含图标预览、动效帧、彩蛋、车机新日期）；不再保留任何含真实 VIN（含脱敏）的图片。
7. **工程清理**：`clean` 后重新完整构建，修复增量构建可能残留旧资源/VIN 的问题；`dist/` 只保留当前版本双包与 `SHA256SUMS.txt`。
8. **v1.2.0 更新入口**：新增 `UpdateChecker`（公开 GitHub Releases API、语义化版本、flavor 资产选择/回退）；设置「关于」卡加入「应用更新」行，自动+手动检查、状态文案、弹窗「发现新版本」+「前往浏览器下载」；8 条单测。首次实现把仓库指向 `Brukamen/tuileme`，确认实际登录账号为 `lucikap` 后改为 `lucikap/tuileme` 并重建、复测。
9. **发布与赞赏**：初始化独立 git 仓库并提交 v1.1.0 基线、v1.2.0 功能；创建公开仓库 `lucikap/tuileme`、Release `v1.2.0`；发布 `docs/donation-qr.png`、`docs/DONATION.md` 与 Release 赞赏码资产；新增 17 号更新截图，共 24 张截图。

## 6. 未能/未完全验证与过程事故

- **车机最终包未重跑蓝闪/开机自启**：v1.1.0 轮次车机实测到 CarDashboard 等待态 + 琥珀悬浮窗；之后模拟器再次无预警崩溃（Host 侧 QEMU 退出，无 App FATAL）。v1.0.0 已完整验证蓝闪/祝贺/BOOT 自启；v1.1/v1.2 相关改动经 105 条单测 + 两 flavor 编译；`26-car-overlay-blue.png` 为上一轮证据，不能冒充最终包截图。
- **更新检查的实测边界**：真实 GitHub 自动检查/已是最新/发现新版本弹窗已在手机 debug 验证；浏览器只验证到 Chrome 首次启动页，**没有实际下载安装 APK**；车机端更新弹窗与浏览器未 UI 实测；`v1.2.1` 是临时测试 Release，已删除，未向用户发布假版本。
- **Release 未做 UI 端到端**：v1.2.0 release 完成构建、签名、版本/权限/图标/字节扫描与代码分支核对；应用内更新 UI 用 debug 包验收。上一轮同套 QA 守卫已验证 release 隐藏；未在真机或模拟器安装 v1.2.0 release 再点一次。
- **真实新 OTA 确认**：测试 VIN 只返回旧版本；真实确认由 23 条判定 + 25 条 API + 18 条仓库单测覆盖，界面确认/祝贺/蓝态由 debug 模拟（`push_time = max(now, planAt)`）验证。真实环境需满足 `push_time > planAt - 10 天`，会走同一路径。
- **真机/真车机**：未在真机安装 v1.2.0（真机上仍是旧 v1.0.0）；无实体车机。触感、厂商自启动管家策略、真实车机分辨率/密度、悬浮窗拖动、长按保存赞赏码、拒绝权限/通知分支未逐项 UI 验证。
- **EyePick 的 B 留页/二次打开**：未实际点验（走的是 B → C 路径）；按代码实现，B 只弹 Dialog 不写 store，「我再笑一会儿」只 dismiss，应留在 EyePick 且可再次打开。B 后强杀冷启仍回 EyePick、已有 profile 进 EyePick 自动跳 MainActivity 亦为代码路径，未逐项跑。
- **图标桌面实拍**：只验证了预览图与 APK 资源链接，未在启动器桌面截实拍；需你安装后确认实际 mask/主题效果（预览已覆盖圆/方/圆角方/单色）。
- **模拟器不稳定性**：QEMU 多次崩溃（宿主侧进程退出，无 App FATAL）；v1.2.0 更新 UI 是在 `-wipe-data` 后的全新模拟器上用 `adb root` 直接启动 `SettingsActivity` 完成；车机更新 UI 未重跑。
- **过程事故（已修复，如实记录）**：在切换车机模拟器显示参数时，一条未带 `-s` 的 `adb shell wm size/density/settings/svc` 命令在模拟器离线期间误命中了你连接的真机，把显示尺寸临时改成 1920×1080 / 240dpi（即你看到的「平板模式」）。发现后立即对该真机执行 `wm size reset`、`wm density reset`，并恢复自动旋转、动画缩放 1、取消常亮；复查已回到物理 1216×2688 / 520dpi。**这不是 App 安装导致**（应用没有修改系统显示设置的权限/代码），但确实是我的 ADB 操作错误；后续所有命令均显式 `-s emulator-5554`，不再触碰真机。该次误操作没有安装/写入 v1.1.0，真机上仍是旧的 `com.androidlab.tuileme.phone` v1.0.0。

## 7. 复现入口

- 正式 APK：`dist/tuileme-phone-v1.2.0.apk`、`dist/tuileme-car-v1.2.0.apk`（大小/哈希见 `dist/SHA256SUMS.txt` 与 README）；GitHub Release：[v1.2.0](https://github.com/lucikap/tuileme/releases/tag/v1.2.0)。
- Debug QA：`.\gradlew.bat :app:assemblePhoneDebug :app:assembleCarDebug`；安装后设置 → 底部 QA 调试 → 模拟收到新 OTA / 重置等待。
- 使用合成 VIN `LC0TEST0000000001` 可复现本轮无更新等待态与倒计时/翻页截图；**不要**用它推断真实车辆结果。真实车架号请用你自己的车实际输入，本报告与仓库不保留任何真实 VIN。
- 截图：`docs/screenshots/`（24 张）；动效：`docs/demo-rolling.gif`、`docs/demo-rolling.mp4`；图标预览：`docs/icon-v2-preview.png`；赞赏：[docs/DONATION.md](DONATION.md)。
