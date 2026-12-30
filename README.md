# Notion Accounting 2.3

在 iPhone 和 Android 手机上离线记账，按实际到账日记录工资，用自己的 Notion 同步。打开应用就是「添加交易」。默认支出、吃饭，填金额后点「记一笔支出」即可。

| Android · 快速记账 | Android · 记录 | Android · 深色统计 | iPhone · 快速记账 |
| --- | --- | --- | --- |
| ![UiUi 添加交易](docs/screens/android-quick.png) | ![核对收支与结余](docs/screens/android-ledger.png) | ![深色模式下的期间结余与支出趋势](docs/screens/android-dark.png) | ![iPhone 快速添加](docs/screens/ios-quick.png) |

截图取自模拟器，使用虚构账目。iPhone 和 Android 手机按竖屏设计。桌面端暂缓。

### Android 2.3.6 收入库里的支出

收入明细库中，正数计入收入，负数按绝对金额计入支出。「旧账核对」会分开列出两边的笔数与金额。新记的支出仍进支出库，编辑从收入库读入的支出时，金额以负数写回原页。

升级后打开「设置 → Notion 同步」。如果出现「负数收入待核对」，先看笔数和金额，再点「改为支出」并确认。原页、账户和本机备注都保留。已启用原库双向同步时，请等首次同步完成再核对。[核对方法与冲突处理](docs/Notion-接入与迁移.md#income-debits) · [验证记录](docs/移动端验证.md#android-236)

### Android 2.3.5 记录、统计与设置

- **快速记账**　添加页保留原有布局。首次打开本地账本时，输入区和底部按钮会先留出位置。同步期间仍可查看已有流水。
- **查账**　点一行流水查看详情。筛选面板底部会显示符合条件的笔数。在「统计」点「全部明细」这一行可查看当前期间的流水。日期旁的快捷按钮随期间显示「今天」「本周」「本月」或「今年」。
- **管理分类**　在「设置 → 收支分类」选中一项，再点底部的停用按钮。再次点选中行或按系统返回可取消。停用不影响历史流水，添加同名分类可重新启用。
- **查看状态**　「已关闭」「本机记账」等状态使用灰色。付款提醒已开启却缺少权限、Notion 同步未完成或有待核对记录时，界面会突出提示。[两套 Android 界面的验证记录](docs/移动端验证.md#android-235)

### Android 2.3.4 记录菜单

在「记录」点右上角「…」，菜单会从按钮展开。点空白处或按系统返回，菜单收起时就可以点搜索。再点「…」会从当前位置重新展开。选中排序或筛选时，底下的流水不会误收这次点击。[动画和触摸验证](docs/移动端验证.md#android-234)

### Android 2.3.3 统计页连续切换

在「统计」里连续点日、周、月、年，或者快速来回切换支出和收入，报表会跟随最后一次选择。切换期间也可以直接点「记录」，再回到「统计」查看刚才的周期。2.3.2 修复了转场期间重新布局导致的画面冻结，2.3.3 解决了旧报表晚到时可能漏掉最后一次点击的问题。[实机验证与复测步骤](docs/移动端验证.md#android-233)。

### 2.3.1 玻璃交互和旧账删除

- **切换选项**　Android 液态玻璃界面在收入、支出等分段控件切换时保留两侧文字。换月、隐藏金额、切换到账状态或提交表单时，按下的控件能继续完成松手动画。
- **记录菜单**　点外部或按系统返回收起「更多操作」后，可以直接点搜索或重新打开菜单。选择排序等命令时仍会隔离底下的流水，防止误触。
- **删除待核对记录**　开启原库双向同步后，在「旧账核对」打开一笔尚未入账的记录，点「删除记录」，再次确认才将原页移入回收站。[删除范围与恢复方法](docs/Notion-接入与迁移.md#review-trash)。

### 2.3.0 原库同步和面板导航

- **接着用原账本**　打开「设置 → Notion 同步 → 启用原库双向同步」。可复用已经接入的支出、收入明细库。先选接收新流水的人民币账户，再点「预览同步」。[原库接入说明](docs/Notion-接入与迁移.md#original-sync)。
- **确认后再写入**　预览分别列出待补传、原页匹配、更新、删除、冲突和留在本机的笔数。只同步人民币已入账收支。已匹配的旧账保留账户和原页面。已有模板同步时先断开模板，两种自动写入方式只能选一种。
- **逐层返回**　Android 液态玻璃界面的日期选择、单笔旧账核对、离线备份预览和连接预览在当前面板里推进。用左上角返回或系统返回退一层。手势中途取消会留在当前页，系统开启减少动态效果时跳过位移动画。

### Android 2.2.9 滚动、选日期与草稿

- **滚动查看**　上滑时，列表滑到标题和工具按钮下方的部分会[逐渐模糊](docs/screens/android-scroll-edge.png)，下拉回到顶部时恢复清晰。高对比度下使用实色背景。
- **按日期查账**　在液态玻璃模式下打开「统计 → 自选」。点[日历](docs/screens/android-range.png)上的开始日后，再点结束日。用箭头跨月，或点年月标题调出[年月滚轮](docs/screens/android-range-wheels.png)。要改某一端，先点上方对应的日期。
- **快速选取**　可直接选昨天、今天、近 7 天或近 30 天。近 7 天和近 30 天都包含今天。点「应用日期范围」才会更新统计，结束日早于开始日时会提示修正。
- **退出编辑**　没改内容可直接关闭。有改动时，点右上角关闭、下拉关闭或用系统返回，都在[同一个弹窗](docs/screens/android-draft-exit.png)选择「保留草稿」「放弃草稿」或「继续编辑」。保留的表单草稿只在本次应用进程中有效。放弃草稿不会删除已保存的流水。

### Android 记录与返回

- **查看流水**　液态玻璃模式下，用「记录」顶部的左右箭头切换月份，点「本月」复位。结余下方可在全部、支出、收入、转账和退款间切换。放大镜仍可直接搜索。
- **更多操作**　点右上角「…」打开[玻璃菜单](docs/screens/android-ledger-menu.png)，可筛选、切换日期范围、按日期分组或隐藏金额。「排序方式」从菜单内展开，可选最新或最早在前。排序作用于完整查询结果，随后才分页。分组和排序保留在当前账本的本次浏览中。
- **预览返回**　[Android 14 及以上的手势导航](https://developer.android.com/guide/navigation/custom-back/support-animations-views)可从任一侧向内拖动，预览流水详情的上一级。撤回手势继续查看，松手完成时才改变页面。编辑中的草稿仍会先询问是否保留。旧系统和三键导航保留普通返回。

### Android 快捷记账与付款提醒

- **下拉记一笔**　从「设置 → 快捷记账」添加磁贴。点磁贴后，记账小窗浮在当前应用上方。输入金额，选好分类、账户和收支方向，点记账按钮即可回到原应用。点关闭或窗外会丢弃小窗草稿，首页原有输入会保留。
- **中断续填**　系统收回小窗时，未提交的输入会加密暂存在本机。30 分钟内再点磁贴可继续填写。快捷记账不会为此发送通知。
- **原位确认**　使用液态玻璃时，删除流水、切换账本和断开连接等操作由 UiUi 弹窗确认。点「取消」会回到原页面。
- **返回时的底栏**　从「连接 Notion」返回时，底栏跟随页面实时绘制，修复了「添加」被浅色色块短暂遮挡的问题。可按[底栏检查步骤](docs/Android-玻璃切页诊断.md#检查返回动画中的底栏)复测。
- **收到付款提醒后记账**　在「设置 → 付款提醒」主动开启，再分别允许发送通知和通知使用权。收到能识别的微信或支付宝人民币付款成功通知时，轻点系统提醒，核对金额、账户与分类，最后点「记一笔支出」。不会自动保存。
- **隐私和覆盖范围**　默认关闭。系统通知使用权范围较广，应用仅匹配指定来源的成功通知，不读屏，不记录通知正文。只在付款页看到成功提示、没有通知或通知隐藏金额时，可直接用磁贴。详见[使用方式、限制和排查](docs/Android-快捷记账和付款提醒.md)。

### 在 Android 上找回 1.0 的内置连接

如果覆盖更新后四项都显示「未找到」，请保留原应用和本地数据。在「设置 → Notion 同步 → 只读接入旧库」点「从 1.0 备份读取」，从手机本地选择自己的旧工程 ZIP 或 1.0 APK。先看四项检测结果，再决定是否填入。只有主动发起检查才会使用备份里的连接访问 Notion，确认接入后才会保存。详见[离线恢复说明](docs/Notion-接入与迁移.md#android-v1-backup)。

如果想直接重新配置，1.0 的 API Key 对应新版「内部连接令牌」。在[开发者门户](https://app.notion.com/developers/connections)授权原始明细库，在手机填入令牌，留空链接就可以「查找已授权的旧库」。详见[手动配置和原版请求说明](docs/Notion-接入与迁移.md#android-v1-manual)。

## 2.2 的交互变化

- **批量导入旧账**　2.2.4 会按所选账户的币种分开「可导入」和「待处理」。核对账户、方向和合计后，一次导入符合条件的流水。零金额、精度不符或缺日期的旧账可以稍后逐笔核实。
- **Android 2.2.5 切页**　缩小共享图集，复用未变化的页面内容，保留玻璃和原始分辨率。可查看 [Find X7 Ultra 真机测量](docs/移动端验证.md#android-225-真机切页)。
- **定位玻璃切页卡顿**　Android 2.2.4 起可在 Logcat 过滤 `tag:NAGlass`。每次切页记录独立编号、排队、视图复用、原生渲染与慢帧。详见[Android Studio 切页诊断](docs/Android-玻璃切页诊断.md)。
- **切换 Android 界面**　从 2.2.3 起，打开「设置」即可看到[液态玻璃开关](docs/screens/android-settings-glass.png)。关闭后立即切到 [Compose 流畅模式](docs/screens/android-settings-compose.png)，重新开启会使用 UiUi。选择保存在本机，不影响 Notion 连接和账本。可用[帧采样工具](docs/移动端验证.md#在-android-手机上复测)比较同一台手机上的滚动表现。
- **快速记账**　首页保留 1.0 的操作顺序和默认分类。左右拖动已选的收入或支出，松开时才切换方向。输入金额时仍能直接提交。UiUi 的分类胶囊展开为[图标网格](docs/screens/android-menu.png)，选择后收回原位。分类过多或文字过长时使用列表。长按圆形返回键，可以按页面标题选择要返回的位置。
- **看账**　左右箭头翻页，点「本月」或「今天」回到当前日期。结余下方分别列出收入和支出。点汇总标题旁的眼睛，切换浏览时的金额显示。
- **界面层级**　参照 iPhone 的「设置」「钱包」和「日历」，分别处理分组列表、金额层级和日期操作。按 [Apple 材质指南](https://developer.apple.com/design/human-interface-guidelines/materials)，玻璃集中在导航、浮动按钮和菜单。输入区、图表和流水采用稳定底色。[单档编辑面板](https://developer.apple.com/design/human-interface-guidelines/sheets)省去拖动横杠，保留明确的关闭入口和未保存更改提示。
- **显示方向**　Android 主界面和 iPhone 仅声明竖屏。按 [Android 17 大屏适配规则](https://developer.android.com/about/versions/17/changes/ff-restrictions-ignored)，平板和部分展开的折叠屏可能由系统决定方向。

## 开始记账

1. 在「添加」选择支出或收入、输入金额，可改分类、补备注或切换账户。保存成功后回到默认支出状态，适合连续输入。需指定日期、汇率、外币原价或待到账时，打开「详细记账」。在 Android 的 UiUi 界面可点右上角的铅笔图标进入。已填的内容会带入编辑器，已有草稿时优先打开草稿。
2. 默认本位币为 CNY，初始账户为现金。可在「设置 → 账本设置」调整币种、账本时区和每周起始日。已有历史流水时，更换本位币会先展示重算结果，再另存独立账本。
3. 在「设置 → 账户 → 添加账户」设置名称、币种、期初余额和起算日。同一张卡持有多种外币时，按币种分别建同名账户。起算日前的流水保留在报表里，余额从起算日开始计算。
4. 在「设置」打开「收入计划」（iPhone 上为「计划」），点「添加周期收入」设置名称、金额、收款账户、频率和起止日。可以每周、每两周、每月、每月末或每年发薪。31 日遇到短月按月末计算，下个月回到原定日期。
5. 在「统计」切换日、周、月、年或自选期间。按日期或分类查看明细。误删可到「设置 → 最近删除」恢复。

「体验示例账本」内的记账改动只在此次体验中有效。退出后回到自己的账本。

### 工资如何计入收入

- 单笔收入可以先标为「待到账」。周期计划会生成待办，到期提醒不会自动增加余额。未允许通知时，仍能打开收入计划核对。
- 确认时填写实收日期、金额、账户和汇率。跨月到账计入实际收款月份。可以分次领取、延期、跳过本期或结清差额。
- 如果已手工记过，选择「关联已有流水」。解除关联保留原流水，撤销实收会改变余额。关联退款在退款日冲减对应支出。
- 在「设置 → 隐藏金额」可遮住浏览时的金额。编辑时会显示原始金额。

### 换汇后如何对账

账本用币种最小单位保存金额。历史收支使用入账时的折算价，账户估值可以随最新报价变化。通过「账户 → 汇率」手动报价，或按需下载[欧洲央行参考价](https://www.ecb.europa.eu/stats/policy_and_exchange_rates/euro_reference_exchange_rates/html/index.en.html)。缺价时保留原币余额并标明待折算，补同日汇率后完成折算。

以下为两端用同一组模拟数据得到的结果，起始余额均为零。

| 步骤 | USD 余额 | CNY 余额 | 本位币收支 |
| --- | ---: | ---: | --- |
| 计划领取 1,000 USD，尚未确认 | 0 | 0 | 0 |
| 以 7.20 确认全部到账 | 1,000 | 0 | 收入 7,200.00 CNY |
| 从美元账户转出 100 USD，实收 718 CNY，另扣 1 USD 手续费 | 899 | 718 | 支出 7.20 CNY |

本月结余为 **7,192.80 CNY**。按 7.20 估值的总资产为 **7,190.80 CNY**。相差的 2 元来自实际成交价 7.18 与估值价 7.20 之间的差额。转账本金不计收支。

## 连接 Notion 或换机

- **新建账本**　进入「设置 → Notion 同步 → 创建新账本模板」，授权一个空白父页面，应用会在其中创建数据库和视图。
- **第二台手机**　选择「连接已有模板」，粘贴第一台手机复制的数据库 ID。先核对两边的账本预览，加入另一账本会替换本地内容。
- **延续旧版**　在「设置 → Notion 同步 → 只读接入旧库」检查本机配置。可粘贴总览页或明细库链接，也可用个人令牌查找授权库。分别核对支出和收入来源的日期、方向、账户和币种后才入账。只读接入不会写回。想继续使用原来的周月总结时，可单独确认启用原库双向同步。
- **本地换机**　在原设备「设置 → 导出账本」，将文件转到新设备，再用「从文件恢复」预览并确认。JSON 文件含明文账目，不含连接令牌。请妥善保存，换机后需重新配置同步。

完整步骤见 [Notion 接入与旧账迁移](docs/Notion-接入与迁移.md)。当前已用模拟接口验证同步，尚未在真实 Notion 工作区完成联调。建议先用空白测试页核对，再连接个人账本。

## 从源码运行

共享层使用 Kotlin Multiplatform、Compose Multiplatform、Room / SQLite 和 Ktor。iPhone 使用 SwiftUI 的原生快速记账表单、分段控件、导航栈、标签栏和系统面板。iOS 26 及以上使用系统玻璃主按钮，较早系统使用突出按钮。其他页面在原生容器中复用 Compose 内容。Android 默认用 [UiUi](https://github.com/ktiays/UiUi) 的 C++ 控件、导航与液态玻璃效果，通过 [IPR](https://github.com/ktiays/IPR) 的 Vulkan 后端渲染。系统键盘和无障碍服务与该视图树共用命中区域。手动关闭液态玻璃或 Vulkan 无法启动时，应用使用 Compose 流畅模式。两种界面共用本机账本、快速记账草稿和同步逻辑。最低版本为 **iOS 16** 和 **Android 8.0（API 26）**。

开发环境使用 Gradle Wrapper、JDK 22、Android SDK Platform 37.2、Build Tools 37.0.0、NDK 29.0.14206865 和 CMake 3.22.1。首次构建需要 Python 3 和 curl，[依赖脚本](tools/fetch-uiui.py) 会校验固定版本的 UiUi 和 IPR 源码，缓存在未跟踪的 `.native-deps` 目录中。Gradle 可通过 `ANDROID_HOME` 或未跟踪的 `local.properties` 中的 `sdk.dir` 找到 SDK。构建时无需 Notion 令牌。

### Android

```sh
./gradlew :shared:jvmTest :app:assembleDebug :app:lintDebug
```

开发包使用独立的 `.dev` 后缀。调试包位于 `app/build/outputs/apk/debug/app-debug.apk`。可在 Android Studio 运行 `app`，或指定测试设备安装。

```sh
adb devices
export ANDROID_SERIAL='填写测试设备序列号'
adb -s "$ANDROID_SERIAL" install -r app/build/outputs/apk/debug/app-debug.apk
```

开发时可加 `-PledgerAbis=arm64-v8a` 只编译目标架构。原生窗口测试和渲染说明见 [移动端验证](docs/移动端验证.md)。

**手机上已有 v1.0 时请保留原应用和数据。** 从其他电脑编译的同包名调试版通常无法覆盖安装。请按需要选择下表的构建方式。

| 用途 | 构建方法 | 安装效果 |
| --- | --- | --- |
| 原地升级 GitHub v1.0 | `./tools/sign-android-v1-update.sh "/path/to/original/debug.keystore"` | 检查原始签名并构建 `build/delivery/Notion-Accounting-2.3.6-upgrade.apk`，沿用包名 `com.RichardLiu.notionaccounting` |
| 保留旧版并另装体验版 | `./gradlew :app:assemblePreview` | `app/build/outputs/apk/preview/app-preview.apk` 使用独立的 `.preview` 包名后缀，应用名称为「Notion Accounting Preview」，数据独立 |
| 构建未签名产物 | `./gradlew :app:assembleRelease :app:bundleRelease` | 正式包名的 APK 和 AAB，需按分发渠道另行签名 |

[原地升级说明](docs/Notion-接入与迁移.md#android-v1-update)包含旧密钥定位、证书匹配检查及升级后如何接续旧账。

### iPhone

iPhone 2.3.1 与 Android 共用原库同步、冲突核对和离线账本。使用 Apple 芯片 Mac 时，打开 [NotionAccounting.xcodeproj](iosApp/NotionAccounting.xcodeproj)，选择 `NotionAccounting` 和一台 iPhone 模拟器运行。Xcode 会调用 [build-shared.sh](iosApp/build-shared.sh) 构建对应的静态框架。当前支持 arm64 模拟器与 arm64 真机。真机安装需在 Xcode 中配置自己的签名团队。

```sh
export DEVELOPER_DIR=/Applications/Xcode.app/Contents/Developer
xcrun simctl list devices available
# 将下方的模拟器 UUID 换成上一条命令列出的设备标识
xcodebuild -project iosApp/NotionAccounting.xcodeproj -scheme NotionAccounting \
  -destination 'platform=iOS Simulator,id=模拟器UUID' \
  -parallel-testing-enabled NO CODE_SIGNING_ALLOWED=NO test
```

## 代码与验证

| 路径 | 主要内容 |
| --- | --- |
| [共享业务](shared/src/commonMain/kotlin/accounting/model) | 金额精度、账户、周期、退款、收支和估值 |
| [本地存储](shared/src/commonMain/kotlin/accounting/storage) · [同步](shared/src/commonMain/kotlin/accounting/sync) | 事务、备份、Notion 字段映射、分页、冲突与汇率 |
| [共享页面](shared/src/commonMain/kotlin/accounting/ui) | 流水、账户、计划、统计、设置和编辑器 |
| [UiUi 渲染](app/src/main/cpp) | 导航、滚动、输入位置、玻璃层、图表与控件 |
| [Android](app/src/main) · [iOS](iosApp/NotionAccounting) | 导航、文件、提醒、系统凭据 |
| [共享测试](shared/src/commonTest) · [SQLite 测试](shared/src/jvmTest) · [Android 测试](app/src/androidTest) · [iPhone 测试](iosApp/NotionAccountingUITests) | 核心规则、故障恢复与设备交互 |

Android 沿用 1.0 原始图标和启动资源。在 macOS 上执行 `xcrun swift tools/GenerateIcons.swift`，可从这些素材[生成 iPhone 应用图标](tools/GenerateIcons.swift)。

[移动端验证记录](docs/移动端验证.md) 列出了可复现步骤和发布前仍需完成的工作。[重构方案](docs/Notion-Accounting-重构方案.md) 保留立项时的源码分析和设计依据，以当前实现与验证记录为准。
