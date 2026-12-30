# Notion Accounting

打开应用，输入金额，点「记一笔支出」。账目先保存在手机上，离线也能记。需要同步时，可以连接自己的 Notion，继续使用 1.0 的收支明细库，或为多币种账本创建新模板。

[开始记账](#quick-start) · [从 1.0 升级](#upgrade) · [连接 Notion](#notion) · [构建 Android](#android-build) · [构建 iPhone](#iphone-build) · [更新日志](CHANGELOG.md)

| Android · 快速记账 | Android · 记录 | Android · 深色统计 | iPhone · 快速记账 |
| --- | --- | --- | --- |
| ![UiUi 添加交易](docs/screens/android-quick.png) | ![核对收支与结余](docs/screens/android-ledger.png) | ![深色模式下的期间结余与支出趋势](docs/screens/android-dark.png) | ![iPhone 快速添加](docs/screens/ios-quick.png) |

截图来自模拟器，使用虚构账目。当前源码为 **Android 2.3.6** 和 **iPhone 2.3.1**，支持 Android 8.0 及以上和 iOS 16 及以上。两端以手机竖屏为主。

<a id="upgrade"></a>

## 从 1.0 升级

**保留原应用和本机数据。** [v1.0 发布页](https://github.com/RichardLiuda/Notion-Accounting/releases/tag/v1.0)提供的是旧版。新版源码的构建方法见[下方说明](#android-build)。覆盖安装需要原包名和匹配的签名。自行编译的 Dev 和 Preview 可以与正式版并存，各自使用独立数据目录。

1. 已有本机流水时，先在支持导出的版本中备份。更新后打开「设置 → Notion 同步」。尚未连接时，选择「只读接入旧库」。接入后在「待核对」选好明细库和账户，检查币种与收支小计，再[批量导入有效记录](docs/Notion-接入与迁移.md#legacy-review)。异常项可以稍后单独处理。
2. 若找不到旧连接，可从自己的 [1.0 工程 ZIP 或 APK 离线读取](docs/Notion-接入与迁移.md#android-v1-backup)，也可[手动配置](docs/Notion-接入与迁移.md#android-v1-manual)。请将令牌、旧安装包和签名文件保留在本机。
3. 想把新流水写回原库时，点「启用原库双向同步」，预览匹配、补传、更新和删除的笔数，再确认。

**Android 2.3.6 会把收入库里的负数记为支出。** 正数仍记为收入。已导入的流水无需重复导入。若在「设置 → Notion 同步」看到「负数收入待核对」，请先核对笔数和合计，确认后原位纠正。已启用原库双向同步时，先等升级后的首次同步完成。[查看核对截图与余额示例](docs/Notion-接入与迁移.md#income-debits)

<a id="quick-start"></a>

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

### Android 快捷操作

- 在「设置 → 快捷记账」添加控制中心磁贴，随时在当前应用上方打开记账小窗。系统中断小窗后，可在 30 分钟内再次点磁贴尝试恢复草稿。
- [付款提醒](docs/Android-快捷记账和付款提醒.md)默认关闭。主动授权后，应用可以从微信、支付宝的付款成功通知中识别人民币金额。点击提醒会预填金额，由你确认后入账。
- 在「设置」切换 [UiUi 液态玻璃](docs/screens/android-settings-glass.png) 和 [Compose 流畅模式](docs/screens/android-settings-compose.png)。两种界面共用本机账本，切换无需重新配置 Notion。开发者可参阅[玻璃交互与切页诊断](docs/Android-玻璃切页诊断.md)。

<a id="notion"></a>

## 连接 Notion 或换机

进入「设置 → Notion 同步」，根据账本用途选择连接方式。

| 用途 | 入口 | 数据范围 |
| --- | --- | --- |
| 取回历史记录 | [只读接入旧库](docs/Notion-接入与迁移.md#android-v1-manual) | 核对后存入本机，原库保持原样。可与新版模板一起使用。 |
| 继续用原来的周月总结 | [启用原库双向同步](docs/Notion-接入与迁移.md#original-sync) | 只同步人民币已入账收支。外币、转账、退款和待到账留在本机。两端同时改动时先选择版本。 |
| 同步多币种账户、计划和流水 | [创建新账本模板](docs/Notion-接入与迁移.md#new-book) | 在授权的空白父页中建库。另一台手机选择「连接已有模板」，核对预览后再替换本机内容。 |

两种双向同步方式只能启用一种。首次连接建议先在测试页试记几笔，再核对原库权限、字段和公式。[完整接入步骤](docs/Notion-接入与迁移.md) · [真实环境待验证项](docs/移动端验证.md#live-checks)

**[本地换机](docs/Notion-接入与迁移.md#local-backup)**　在原设备「设置 → 导出账本」，将文件转到新设备，再用「从文件恢复」预览并确认。JSON 文件含明文账目，不含连接令牌。请妥善保存，换机后需重新配置同步。

## 从源码运行

共享层使用 Kotlin Multiplatform、Compose Multiplatform、Room / SQLite 和 Ktor。构建和离线记账都无需 Notion 令牌。

```sh
git clone https://github.com/RichardLiuda/Notion-Accounting.git
cd Notion-Accounting
```

使用仓库里的 Gradle Wrapper 和 JDK 22 或 Android Studio 自带的 JBR 25。Gradle 可通过 `ANDROID_HOME` 或未跟踪的 `local.properties` 中的 `sdk.dir` 找到 Android SDK。

<a id="android-build"></a>

### Android

Android 默认用 [UiUi](https://github.com/ktiays/UiUi) 的 C++ 控件、导航与液态玻璃效果，通过 [IPR](https://github.com/ktiays/IPR) 的 Vulkan 后端渲染。手动关闭液态玻璃或 Vulkan 无法启动时，应用使用 Compose 流畅模式。两种界面共用本机账本、快速记账草稿和同步逻辑。

安装 Android SDK Platform 37.2、Build Tools 37.0.0、NDK 29.0.14206865 和 CMake 3.22.1。在项目根目录运行下方命令。首次编译需要 Python 3 和 curl，[依赖脚本](tools/fetch-uiui.py)会下载并校验固定版本的 UiUi 和 IPR 源码，缓存在 `.native-deps`。

```sh
./gradlew :shared:jvmTest :app:assembleDebug :app:lintDebug
```

开发包使用独立的 `.dev` 后缀，与正式版分别保存账本和连接。安装包位于 `app/build/outputs/apk/debug/app-debug.apk`。可在 Android Studio 运行 `app`，或指定测试设备安装。

```sh
adb devices
export ANDROID_SERIAL='填写测试设备序列号'
adb -s "$ANDROID_SERIAL" install -r app/build/outputs/apk/debug/app-debug.apk
```

如果只在 ARM64 手机上调试，可在构建命令末尾加 `-PledgerAbis=arm64-v8a`。原生窗口测试和渲染说明见 [移动端验证](docs/移动端验证.md)。

**手机上已有 v1.0 时请保留原应用和数据。** 从其他电脑编译的同包名调试版通常无法覆盖安装。请按需要选择下表的构建方式。

| 用途 | 构建方法 | 安装效果 |
| --- | --- | --- |
| 用原签名覆盖 GitHub v1.0 | `./tools/sign-android-v1-update.sh "/path/to/original/debug.keystore"` | 检查原始签名并构建 `build/delivery/Notion-Accounting-2.3.6-upgrade.apk`，沿用包名 `com.RichardLiu.notionaccounting` |
| 保留旧版并另装体验版 | `./gradlew :app:assemblePreview` | `app/build/outputs/apk/preview/app-preview.apk` 使用独立的 `.preview` 包名后缀，应用名称为「Notion Accounting Preview」，数据独立 |
| 构建未签名产物 | `./gradlew :app:assembleRelease :app:bundleRelease` | 正式包名的 APK 和 AAB，需按分发渠道另行签名 |

[原地升级说明](docs/Notion-接入与迁移.md#android-v1-update)包含旧密钥定位、证书匹配检查及升级后如何接续旧账。

<a id="iphone-build"></a>

### iPhone

iPhone 2.3.1 与 Android 共用原库同步、冲突核对和离线账本。快速记账表单、分段控件、导航栈、标签栏和面板使用 SwiftUI，其他页面在原生容器中复用 Compose 内容。iOS 26 及以上使用系统玻璃主按钮，较早系统使用突出按钮。

在使用 Apple 芯片的 Mac 上打开 [NotionAccounting.xcodeproj](iosApp/NotionAccounting.xcodeproj)，选择 `NotionAccounting` 和一台 iPhone 模拟器运行。Xcode 会调用 [build-shared.sh](iosApp/build-shared.sh) 构建对应的静态框架。当前支持 arm64 模拟器与 arm64 真机。真机安装需在 Xcode 中配置自己的签名团队。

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
