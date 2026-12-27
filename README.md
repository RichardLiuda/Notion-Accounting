# Notion 记账 · Notion Accounting 2.0

在 iPhone 和 Android 手机上离线记账，按实际到账日记录工资，用自己的 Notion 同步。打开应用即可记第一笔，无需注册，也可以先试用独立的示例账本。

| iPhone · 流水 | iPhone · 周期收入 | Android · 换汇后结余 | Android · 深色模式 |
| --- | --- | --- | --- |
| ![示例流水和待确认工资](docs/screens/ios-ledger.png) | ![每月工资的待到账计划](docs/screens/ios-plans.png) | ![确认收入与跨币种转账后的结余](docs/screens/android-ledger.png) | ![深色模式的账户余额](docs/screens/android-dark.png) |

截图取自模拟器，使用虚构账目。当前交付范围为 iPhone 和 Android 手机，桌面端暂缓。

## 开始记账

1. 打开「流水」，点右上角 **＋**。选择支出、收入或转账，填写金额和账户。保存成功后，即使没有网络也能看到余额和统计。
2. 默认本位币为 CNY，初始账户为现金。可在「设置 → 账本设置」调整币种、账本时区和每周起始日。已有历史流水时，更换本位币会先展示重算结果，再另存独立账本。
3. 在「账户 → 添加账户」设置名称、币种、期初余额和起算日。同一张卡持有多种外币时，按币种分别建同名账户。起算日前的流水保留在报表里，余额从起算日开始计算。
4. 在「计划 → 添加周期收入」设置名称、金额、收款账户、频率和起止日。可以每周、每两周、每月、每月末或每年发薪。31 日遇到短月按月末计算，下个月回到原定日期。
5. 在「统计」切换日、周、月、年或自选期间。点趋势或日历查看明细。误删可到「设置 → 最近删除」恢复。

「体验示例账本」内的记账改动只在此次体验中有效。退出后回到自己的账本。

### 工资如何计入收入

- 单笔收入可以先标为「待到账」。周期计划会生成待办，到期提醒不会自动增加余额。未允许通知时，仍能在「计划」中核对。
- 确认时填写实收日期、金额、账户和汇率。跨月到账计入实际收款月份。可以分次领取、延期、跳过本期或结清差额。
- 如果已手工记过，选择「关联已有流水」。解除关联保留原流水，撤销实收会改变余额。关联退款在退款日冲减对应支出。
- 点击首页的眼睛图标可隐藏浏览时的金额。编辑时会显示原始金额。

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
- **第二台手机**　选择「连接已有模板」，粘贴第一台手机显示的数据库 ID。先核对两边的账本预览，加入另一账本会替换本地内容。
- **延续旧版**　选择「只读接入旧库」。旧版缺少可靠的收支方向，需确认账户、币种、日期和类型后才计入余额。应用保留原交易库及周、月总结，不向旧库回写。
- **本地换机**　在原设备「设置 → 导出账本」，将文件转到新设备，再用「从文件恢复」预览并确认。JSON 文件含明文账目，不含连接令牌。请妥善保存，换机后需重新配置同步。

完整步骤见 [Notion 接入与旧账迁移](docs/Notion-接入与迁移.md)。当前已用模拟接口验证同步，尚未在真实 Notion 工作区完成联调。建议先用空白测试页核对，再连接个人账本。

## 从源码运行

共享层使用 Kotlin Multiplatform、Compose Multiplatform、Room / SQLite 和 Ktor。iOS 由 SwiftUI 管理导航栈、标签栏和系统面板。Android 使用 Compose、系统返回和系统文件选择器。最低版本为 **iOS 16** 和 **Android 8.0（API 26）**。

开发环境使用 Gradle Wrapper、JDK 22、Android SDK Platform 37.2 和 Build Tools 37.0.0。Gradle 可通过 `ANDROID_HOME` 或未跟踪的 `local.properties` 中的 `sdk.dir` 找到 SDK。构建时无需 Notion 令牌。

### Android

```sh
./gradlew :shared:jvmTest :app:assembleDebug :app:lintDebug
```

调试包位于 `app/build/outputs/apk/debug/app-debug.apk`。可在 Android Studio 运行 `app`，或指定测试设备安装。

```sh
adb devices
export ANDROID_SERIAL='填写测试设备序列号'
adb -s "$ANDROID_SERIAL" install -r app/build/outputs/apk/debug/app-debug.apk
```

**手机上已有 v1.0 时请保留原应用和数据。** 从其他电脑编译的同包名调试版通常无法覆盖安装。请按需要选择下表的构建方式。

| 用途 | 构建方法 | 安装效果 |
| --- | --- | --- |
| 原地升级 GitHub v1.0 | `./tools/sign-android-v1-update.sh "/path/to/original/debug.keystore"` | 检查原始签名并构建 `build/delivery/Notion-Accounting-2.0.0-upgrade.apk`，沿用包名 `com.RichardLiu.notionaccounting` |
| 保留旧版并另装体验版 | `./gradlew :app:assemblePreview` | `app/build/outputs/apk/preview/app-preview.apk` 使用独立的 `.preview` 包名后缀，应用名称为「Notion 记账 2.0」，数据独立 |
| 构建未签名产物 | `./gradlew :app:assembleRelease :app:bundleRelease` | 正式包名的 APK 和 AAB，需按分发渠道另行签名 |

[原地升级说明](docs/Notion-接入与迁移.md#android-v1-update)包含旧密钥定位、证书匹配检查及升级后如何接续旧账。

### iPhone

在 Apple 芯片 Mac 上打开 [NotionAccounting.xcodeproj](iosApp/NotionAccounting.xcodeproj)，选择 `NotionAccounting` 和一台 iPhone 模拟器运行。Xcode 会调用 [build-shared.sh](iosApp/build-shared.sh) 构建对应的静态框架。当前支持 arm64 模拟器与 arm64 真机。真机安装需在 Xcode 中配置自己的签名团队。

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
| [Android](app/src/main) · [iOS](iosApp/NotionAccounting) | 导航、文件、提醒、系统凭据 |
| [共享测试](shared/src/commonTest) · [SQLite 测试](shared/src/jvmTest) · [Android 测试](app/src/androidTest) · [iPhone 测试](iosApp/NotionAccountingUITests) | 核心规则、故障恢复与设备交互 |

[图标生成脚本](tools/GenerateIcons.swift) 可在 macOS 上用 `xcrun swift tools/GenerateIcons.swift` 重新生成两端的商店图标。

[移动端验证记录](docs/移动端验证.md) 列出了可复现步骤和发布前仍需完成的工作。[重构方案](docs/Notion-Accounting-重构方案.md) 保留立项时的源码分析和设计依据，以当前实现与验证记录为准。
