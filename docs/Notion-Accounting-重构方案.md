# Notion Accounting 2.0 · iOS 与 Android 重构方案

2026 年 12 月 27 日　｜　移动端规划稿　｜　[旧版源码基线 · cfd84b5](https://github.com/RichardLiuda/Notion-Accounting/tree/cfd84b5ee1c5aa1d95a9a23efef5e88ffeb34513)

> 本文保留立项时的设计与取舍。当前 iPhone 首页使用 SwiftUI，Android 默认使用 UiUi，可在设置切换到 Compose，Vulkan 无法启动时自动切换。两端沿用 1.0 的快速记账流程。2.3 起支持[原库双向同步](Notion-接入与迁移.md#original-sync)，Android 2.3.6 增加了[收入库负数核对](Notion-接入与迁移.md#income-debits)。实际功能与适用范围见[使用说明](使用指南.md)、[更新日志](../CHANGELOG.md)和[验证记录](移动端验证.md)。

**首版让用户在手机上快速记账、确认收入和核对多币种余额。** 两端采用 Apple 风格的页面层级和操作方式。iOS 使用 SwiftUI 原生导航，Android 用 Compose 实现相同的信息结构并保留系统返回行为。Kotlin Multiplatform 共享记账规则与同步逻辑，Compose Multiplatform 复用页面内容。

第一条端到端验收流程从断网确认一笔外币工资开始，接着在同一台手机上换汇，联网后在另一平台核对原币余额、本位币结余和手续费。再交换两台手机的角色，结果应当一致。

| 已确认的需求 | 本方案的处理方式 |
| --- | --- |
| iOS、Android 优先 | 先交付两端完整记账流程。Windows、macOS、Linux 暂缓，本期不安排桌面开发、打包或验收 |
| Apple 风格 | 以 Apple 人机界面指南和 `uiui-apple-design` 为设计依据。玻璃用于导航与操作，金额、流水和图表保持清晰 |
| 延续旧库，同时方便新用户 | 保留旧交易库及周、月总结的接入方式，另提供可复制模板和连接向导 |
| 个人使用，离线可记 | 无需额外注册应用账号，不依赖自建同步服务。允许先在本地使用 |
| 收入、周期入账与到账确认 | 计划产生待确认项。实收才改变余额，可补记、编辑、撤销、筛选和统计 |
| 多币种账户、汇率与转账 | 保留原币和实际收付两端金额，分别计算历史收支与当前资产估值 |

本次仅更新方案，依据源码、发布记录和官方文档做静态分析。未运行旧版、未检查发布 APK 内容、未访问私人 Notion。下文为设计与验收要求，尚未制作原型或实施。示例数字均为模拟数据。

**阅读顺序**　先看第 5 节了解手机上的操作和两端分工。第 1 节列出旧版风险，第 2 至 4 节说明到账、换汇与旧库接入，第 6 至 7 节说明同步边界和验收方法。

## 1. 旧版实际能做什么

[发布版 v1.0](https://github.com/RichardLiuda/Notion-Accounting/releases/tag/v1.0) 提供 Android APK。[主界面](https://github.com/RichardLiuda/Notion-Accounting/blob/cfd84b5ee1c5aa1d95a9a23efef5e88ffeb34513/app/src/main/java/com/RichardLiu/notionaccounting/MainActivity.kt#L29-L100) 有添加、统计、记录和设置四个入口。可以沿用十个中文支出分类、日周月视角、日历、明暗主题、手动刷新和删除确认。以下问题决定重构先后顺序。

| 优先级 | 源码证据 | 影响与处理 |
| --- | --- | --- |
| 最高 | [表单](https://github.com/RichardLiuda/Notion-Accounting/blob/cfd84b5ee1c5aa1d95a9a23efef5e88ffeb34513/app/src/main/java/com/RichardLiu/notionaccounting/ui/AddTransactionScreen.kt#L266-L288) 传了收支类型和时间，[写入](https://github.com/RichardLiuda/Notion-Accounting/blob/cfd84b5ee1c5aa1d95a9a23efef5e88ffeb34513/app/src/main/java/com/RichardLiu/notionaccounting/data/NotionExtensions.kt#L63-L95) 只发 `Reminder / Amount / Tags`，[读回](https://github.com/RichardLiuda/Notion-Accounting/blob/cfd84b5ee1c5aa1d95a9a23efef5e88ffeb34513/app/src/main/java/com/RichardLiu/notionaccounting/data/NotionExtensions.kt#L97-L121) 固定为支出 | 选过收入也可能在刷新后变成支出。重做读写映射，明确存下类型和发生日期，历史缺失值须核对 |
| 最高 | [新增](https://github.com/RichardLiuda/Notion-Accounting/blob/cfd84b5ee1c5aa1d95a9a23efef5e88ffeb34513/app/src/main/java/com/RichardLiu/notionaccounting/data/NotionExtensions.kt#L63-L67) 用构建时 ID，[查询](https://github.com/RichardLiuda/Notion-Accounting/blob/cfd84b5ee1c5aa1d95a9a23efef5e88ffeb34513/app/src/main/java/com/RichardLiu/notionaccounting/data/TransactionRepository.kt#L164-L181) 用运行时设置 | 用户切换数据库后可能写入别处。所有操作绑定同一账本与目标数据源，切换连接时隔离待同步记录 |
| 最高 | [新增与总结关联](https://github.com/RichardLiuda/Notion-Accounting/blob/cfd84b5ee1c5aa1d95a9a23efef5e88ffeb34513/app/src/main/java/com/RichardLiu/notionaccounting/data/TransactionRepository.kt#L23-L161) 分多步执行，创建请求超时会重试，查总结失败也可能走创建分支 | 流水已经存在时仍可能提示失败，重试又产生重复页。交易保存和总结补关联分开恢复 |
| 最高 | [构建配置](https://github.com/RichardLiuda/Notion-Accounting/blob/cfd84b5ee1c5aa1d95a9a23efef5e88ffeb34513/app/build.gradle#L24-L36) 可把令牌编入应用，[设置](https://github.com/RichardLiuda/Notion-Accounting/blob/cfd84b5ee1c5aa1d95a9a23efef5e88ffeb34513/app/src/main/java/com/RichardLiu/notionaccounting/data/Settings.kt#L13-L29) 用普通偏好存储，[网络层](https://github.com/RichardLiuda/Notion-Accounting/blob/cfd84b5ee1c5aa1d95a9a23efef5e88ffeb34513/app/src/main/java/com/RichardLiu/notionaccounting/di/NetworkModule.kt#L21-L34) 开启完整请求日志 | 新版移除内置凭据与敏感日志。如果当年发布构建使用过真实令牌，建议撤销并更换。源码无法证明发布包中一定有令牌 |
| 高 | [查询模型](https://github.com/RichardLiuda/Notion-Accounting/blob/cfd84b5ee1c5aa1d95a9a23efef5e88ffeb34513/app/src/main/java/com/RichardLiu/notionaccounting/data/NotionModels.kt#L3-L13) 有返回游标但未传下一页，[仓库](https://github.com/RichardLiuda/Notion-Accounting/blob/cfd84b5ee1c5aa1d95a9a23efef5e88ffeb34513/app/src/main/java/com/RichardLiu/notionaccounting/data/TransactionRepository.kt#L164-L188) 失败时返回空列表，[统计](https://github.com/RichardLiuda/Notion-Accounting/blob/cfd84b5ee1c5aa1d95a9a23efef5e88ffeb34513/app/src/main/java/com/RichardLiu/notionaccounting/viewmodel/StatisticsViewModel.kt#L42-L152) 分别求和且不分类型 | 单次查询超过 100 笔可能漏算，断网也可能看见空账或零支出。统一从本地完整流水计算，并显示同步范围 |
| 高 | [金额模型](https://github.com/RichardLiuda/Notion-Accounting/blob/cfd84b5ee1c5aa1d95a9a23efef5e88ffeb34513/app/src/main/java/com/RichardLiu/notionaccounting/model/Transaction.kt) 使用 `Double`，[表单](https://github.com/RichardLiuda/Notion-Accounting/blob/cfd84b5ee1c5aa1d95a9a23efef5e88ffeb34513/app/src/main/java/com/RichardLiu/notionaccounting/ui/AddTransactionScreen.kt#L266-L288) 提交后立即清空，[分类](https://github.com/RichardLiuda/Notion-Accounting/blob/cfd84b5ee1c5aa1d95a9a23efef5e88ffeb34513/app/src/main/java/com/RichardLiu/notionaccounting/model/TransactionCategory.kt) 都是支出类 | 增加精确金额、分类归属、日期、账户和币种校验。本地保存成功才清空，失败保留草稿 |
| 一般 | [趋势图与日历](https://github.com/RichardLiuda/Notion-Accounting/blob/cfd84b5ee1c5aa1d95a9a23efef5e88ffeb34513/app/src/main/java/com/RichardLiu/notionaccounting/ui/StatisticsScreen.kt#L171-L235) 把有记录的日期按序号连线，点击日期尚未接通 | 无交易日会被压缩。改用连续日期，点击后进入当天流水 |
| 工程 | [Gradle Groovy](https://github.com/RichardLiuda/Notion-Accounting/blob/cfd84b5ee1c5aa1d95a9a23efef5e88ffeb34513/app/build.gradle#L8-L19) 与 [Kotlin DSL](https://github.com/RichardLiuda/Notion-Accounting/blob/cfd84b5ee1c5aa1d95a9a23efef5e88ffeb34513/app/build.gradle.kts#L9-L21) 并存，最低 Android 版本分别写 26 和 31。[本地测试](https://github.com/RichardLiuda/Notion-Accounting/blob/cfd84b5ee1c5aa1d95a9a23efef5e88ffeb34513/app/src/test/java/com/RichardLiu/notionaccounting/ExampleUnitTest.kt) 和[设备测试](https://github.com/RichardLiuda/Notion-Accounting/blob/cfd84b5ee1c5aa1d95a9a23efef5e88ffeb34513/app/src/androidTest/java/com/RichardLiu/notionaccounting/ExampleInstrumentedTest.kt) 仍是示例 | 收敛为一套构建配置，先补记账规则与同步测试。移除未接入导航的[烘焙示例](https://github.com/RichardLiuda/Notion-Accounting/blob/cfd84b5ee1c5aa1d95a9a23efef5e88ffeb34513/app/src/main/java/com/RichardLiu/notionaccounting/BakingViewModel.kt#L14-L25)及无关依赖 |

## 2. 用户怎样完成一笔账

### 日常收支

从任意主页面点「记一笔」，金额输入框获得焦点。用「支出 / 收入 / 转账」切换类型，默认沿用上次同类交易的账户与分类，日期默认今天，允许补记。切换时保留已输入的金额，清除不兼容的分类。收入预置工资、奖金、兼职、利息、礼金和其他，可新增或停用。旧分类如「谷子」保留原名。

- 普通收入可直接确认到账，也可先设为待到账。待到账不进入实际收支或余额。报表可以单独查看预计金额。
- 退款可关联原支出，默认在退款日冲减对应分类支出，避免抬高工资等收入。期初余额和内部转账本金也不计收入。
- 流水支持按期间、类型、分类、账户、币种、确认状态和备注查找。编辑、删除、撤销以后，余额、日历和统计使用同一份结果。删除有确认和恢复入口。
- 「已保存在本机」和「已同步」分别展示。已到账但还没同步的工资立即计入本机余额，网络故障不改变到账状态。

### 周期收入与到账确认

建立计划时填写名称、预计金额和币种、收款账户、频率、开始日、结束条件、提醒和账本时区。建议首版支持每周、每两周、每月、每年及每月最后一天。

| 用户遇到的情况 | 应用行为 |
| --- | --- |
| 月末发薪，设在 31 日 | 短月取当月末日，3 月仍回到 31 日。按照原计划推算每一期，避免逐月漂移 |
| 提前、延期或跨月收到 | 保留原计划所属期，用实际到账日计入收支。延期只移动提醒，不生成另一笔计划 |
| 实收金额有变化 | 确认时可修改实收、日期、账户和汇率，默认只影响本期。可以选择差额结清或保留未收余款 |
| 分两次发放 | 每次实收生成独立流水，关联同一期。用计划币种累计已收，剩余金额只在计划中显示 |
| 工资币种与收款账户不同 | 例如约定支付 500 USD，银行实际入账 3,580 CNY。计划减少 500 USD 待收，账户增加 3,580 CNY，只产生一笔收入 |
| 已经手工记过 | 选择「关联已有流水」，不再新建。相近金额和日期只用于提示，不能据此自动合并 |
| 漏发、停发、撤销确认 | 允许逾期、跳过本期或暂停后续。撤销时撤回对应实收，或仅解除与手工流水的关联，清楚提示余额影响 |
| 设备关机、通知被禁用 | 启动、回到前台和同步时补算遗漏期次，只补待确认项。通知不承担实际记账 |

**如何识别同一期工资**　每一期由账本 ID、计划 ID 和原定期次共同标识。改提醒、改实际日期、换时区都不改变该标识。整期确认沿用同一个标识，部分到账另有分笔 ID。重复点击复用同一操作。修改计划可以选择「仅本期」或「本期及以后」，已确认历史不被重算。

系统调度可能推迟后台任务，提醒尽量使用系统本地通知，用户打开应用即可看到完整待办。依据 [Apple 后台策略](https://developer.apple.com/documentation/BackgroundTasks/choosing-background-strategies-for-your-app) 和 [Android 周期任务](https://developer.android.com/reference/androidx/work/PeriodicWorkRequest)。

## 3. 多币种账本如何算清楚

### 三组金额分开保留

1. **交易原币**记录商户标价或工资约定的币种与金额。
2. **账户实收实付**决定余额。一个账户可有多个币种余额，每个余额独立计算。用人民币卡支付日元消费时，可以同时保留日元标价和银行实际扣除的人民币。
3. **报表本位币**用于跨币种汇总。建账时选择，建议默认值为 CNY，可调整。已有流水后更改本位币须先预览重算结果，保留原始金额和汇率记录。

金额按[币种最小单位](https://www.iso.org/iso-4217-currency-codes.html)用整数保存，不假设所有币种都保留两位小数。汇率采用精确十进制或分数，统一展示方向，例如「1 USD = 7.20 CNY」。按每笔交易在本位币最小单位上四舍五入，累计已经舍入的金额。撤销直接抵消该笔原金额，避免反向换算产生尾差。

### 汇率与转账

- **成交优先。** 转账填写转出本金与实际入账额，自动推算成交汇率。也可以输入一端金额及汇率，确认银行实收后修正。手续费需注明币种、扣款账户和是否已含在总扣款中，避免重复扣费。同币种转账同样支持手续费。
- **明确汇率用途。** 若用美元换欧元，账本以人民币汇总，美元兑欧元的成交价只解释两个账户的变动。手续费和资产估值所需的人民币报价另行保存，不能把一个币对的汇率用于另一币对。
- **历史固定。** 对每笔已折算收支保存原币、本位币金额、报价方向、来源和日期。实际账单优先，其次为手填、交易日参考价。修改已确认的历史汇率要显示差额。更新市场报价只改变资产估值。
- **离线不丢账。** 缺报价仍可保存原币流水，报表列出待折算笔数与分币种金额，不用零或 1∶1 补值。可明确选择上一个有报价日并标注日期。恢复联网后仅补缺失项，不替换用户确认值。
- **参考价可选。** 先提供手动输入、双金额反算和本地历史缓存，再接入可替换的报价服务。可评估[欧洲央行参考汇率](https://www.ecb.europa.eu/stats/policy_and_exchange_rates/euro_reference_exchange_rates/html/index.en.html)，仅作覆盖币种的参考。可按日期取整张报价表，不发送账户、工资、交易金额或备注。

### 一笔可以验算的示例

两个账户期初为零，报表本位币为人民币。假设工资和手续费按 1 USD = 7.20 CNY 折算，全程无其他交易。

| 发生的事 | 美元余额 | 人民币余额 | 报表影响 |
| --- | ---: | ---: | --- |
| 计划发薪 1,000 USD，尚未确认 | 0.00 | 0.00 | 预计收入，实际收入为零 |
| 确认收到 1,000 USD | 1,000.00 | 0.00 | 收入 7,200.00 元 |
| 换出 100 USD，实收 718 CNY，另扣 1 USD 手续费 | 899.00 | 718.00 | 本金不计收支，手续费支出 7.20 元 |
| 估值汇率后来变为 7.30 | 899.00 | 718.00 | 本期收支结余仍为 7,192.80 元 |

**为什么结余和资产变化差了 2 元？** 换汇成交价为 7.18。按 7.20 估值，资产共 7,190.80 元，与收支结余相差的 2 元来自成交价差。按 7.30 重新估值，资产为 7,280.70 元。账户页分别展示余额与估值，统计页单列换汇价差和重估变动，避免把它们计入工资或日常消费。

## 4. 旧库兼容与新模板

### 旧库接入

[重构前的 README](https://github.com/RichardLiuda/Notion-Accounting/blob/cfd84b5ee1c5aa1d95a9a23efef5e88ffeb34513/README.md#设置-notion-数据库) 留有模板待补项。以下来自读写代码，真实字段类型、公式和旧账约定要在连接时核验。

| 旧字段 | 原有用途 | 新版兼容方式 |
| --- | --- | --- |
| `Reminder`、`Description` | 标题和说明，旧版优先显示说明 | 原样保留两项及富文本，展示时按旧规则回退，不把空标题当作无效交易 |
| `Amount`、`Tags` | 金额、单选分类 | 原值不覆写。陌生分类保留原名，缺类型、币种或账户时列入核对清单 |
| `Real date`、`Month`、`Week` | 公式日期及周月分组 | 仅读取公式结果，排查其日期来源。补记使用可写的实际日期字段，不写公式本身 |
| `月度总结`、`周度总结` | 关联到标题为 `Month` 或 `Week` 的总结页 | 保留已有关系。找不到页面与查询失败分开处理。改日期时先验证新关系，再解除旧关系 |

建议连接向导按四步执行。

1. **只读检查。** 识别交易库、可选周月库及关联目标，检查权限、属性类型、可写日期、公式依赖、记录总数、空值和异常项。改名后优先复用稳定的[属性 ID](https://developers.notion.com/reference/page-property-values)。
2. **确认历史口径。** 若旧账全为人民币支出，可批量指定类型、币种和账户。若有混记，保留「待核对」，按日期或分类批量确认。旧版未写入的收支方向不能靠正负号可靠还原。未确认的数额单列。若以今天余额开始管理账户，区分历史统计与余额起算日，避免期初叠加历史。
3. **选接入方式。** 默认保留原库，在独立新版模板中接收新账，应用合并展示并继续同步旧库变化。每条旧账按来源库和页面 ID 识别，导入后不会重复计算。需要继续写同一个旧库时，先在副本试加类型、币种、实际日期、账户和稳定 ID 等字段，校验通过后才执行用户选择的扩展。
4. **验证与回退。** 先备份和试迁移，逐月、逐币种核对笔数、原币合计、缺失值和关系。确认后切换，保留来源映射和迁移批次。中断可续跑，重复执行不重复导入。回退时停写新库、保留新增记录以便导出或重放，旧库不删除。

**特别注意原总结公式。** 若旧库直接汇总 `Amount`，把收入或多种货币写进同一列会污染旧报表。未验证前只读旧库，明确告知原总结仍只覆盖旧账。选择原地扩展时保留旧支出口径，另设本位币收入、支出、结余列和对应汇总，转账本金排除，手续费只计一次。公式不兼容时继续使用并行模板，应用内可查看完整期间。

### 新用户接入

首选流程为「复制模板 → 授权个人 Notion 连接访问账本页 → 粘贴账本页链接 → 检查并启用」。每台设备在本机配置[个人工作区的内部连接](https://developers.notion.com/guides/authorization/overview)，凭据不随账本同步。也可以先离线记账，首次绑定时预览本地和远端笔数，区分加入已有账本与创建新账本。

| 模板内容 | 必要信息 |
| --- | --- |
| 账本信息 | 账本 ID、模板版本、本位币、时区、每周起始日、分类配置 |
| 账户 | 账户与币种余额标识、名称、币种、期初金额和日期、停用状态 |
| 交易 | 稳定交易 ID、类型、发生日、类别、原币、收付双方及金额、手续费、折算快照、备注、关联期次与修订信息 |
| 周期计划 | 计划 ID、金额、币种、收款账户、周期、起止、提醒、版本 |
| 期次处理 | 仅记录延期、跳过、差额结清等决定，已收金额从关联流水汇总，不另记一份收入 |
| 同步记录 | 保存旧页映射、人工核对结果、操作与删除标记。与日常流水分开，供新设备恢复，不含凭据 |

模板预设本月流水、收入、支出、转账和待核对视图。周期的未来待办可在设备上根据规则推算，无需预先在 Notion 创建大量空记录。新模板的周月统计直接从明细计算，旧版两个总结库可选。向导按模板标识发现数据源，若有多个候选项让用户选择，避免要求手填三组数据库 ID。

## 5. 手机界面与两端分工

### 首屏与导航

默认首页是「流水」。首屏依次展示所选月份、实际结余与收支、待处理的到账提醒和最近流水。没有到期事项时省略提醒。底部[标签栏](https://developer.apple.com/design/human-interface-guidelines/tab-bars)提供「流水、账户、计划、统计」四个入口，各自保留筛选条件、选中项和滚动位置。四页的顶部工具栏都提供「记一笔」，设置从「流水」页左上角进入。切回应用时恢复上次操作，点通知时进入对应期次。

首次打开可以直接创建本地账户并记第一笔，也可以连接已有账本。未连接 Notion 时不要求填写令牌。首次同步还未完成时显示已导入的范围和进度，避免将部分数据当作完整月报。

| 页面 | 优先展示 | 常用操作与返回位置 |
| --- | --- | --- |
| 流水 | 按日分组，金额右对齐。显示收支方向、账户与币种代码，区分 CNY 和 JPY | 搜索、筛选、进入详情，返回定位到原记录。改日期移出当前筛选时，提示新日期并提供「查看」 |
| 账户 | 分币种余额、折合估值、报价日期和缺失报价 | 选中账户后查看相关流水。发起换汇时预填转出账户，返回后显示更新的余额 |
| 计划 | 逾期、今天、未来三组。每期区分预计、实收与待收 | 点开本期确认到账、关联已有收入、延期或跳过。完成后回到原分组，已结清项可从历史查阅 |
| 统计 | 日、周、月、年或自选期间的收入、支出、结余，再展示分类、趋势与日历 | 点选某天或分类查看明细。返回保留原期间和选中的数据点。待折算金额单列 |

账户到交易详情的路径参考 [iPhone 钱包](https://support.apple.com/zh-cn/104954)，到期事项的组织参考 [iPhone 日历与提醒事项](https://support.apple.com/zh-cn/guide/iphone/iph14f1d32a5/27/ios/27)。工资到账需要核对金额和账户，轻点一行只打开确认面板。

### 从打开到返回

| 操作起点 | 编辑过程 | 何时生效、如何退出 |
| --- | --- | --- |
| 任意主页面 → 记一笔 | 从底部打开编辑面板。常用字段先显示，备注、汇率和手续费按需展开。键盘弹出或字号变大时允许全高滚动 | 点「保存」后校验并写入本地，成功才收起。失败保留所有输入并定位错误。取消不写账，有改动时可继续编辑、留草稿或放弃 |
| 到账提醒 → 本期工资 | 同一面板内核对实收金额、币种、账户和日期。如果已手动记账，点「关联已有流水」选择记录，返回时保留草稿 | 点「确认到账」或「关联」只提交一次。部分到账显示还差多少，结清后可查看实收流水。滑动收起不代表确认 |
| 账户 → 跨币种转账 | 依次展示实际扣除、实际到账、成交汇率与手续费。有可用汇率时标出另一侧的估算金额，允许按银行账单修正。缺少汇率时直接输入双方金额 | 保存前列出两边余额变化和费用归属。在本机一次更新两个账户和手续费。写入失败时两边余额均不变 |
| 流水 → 详情 → 编辑 | 详情整页进入，编辑面板使用独立草稿。删除与编辑分开，删除需要确认 | 返回手势中途取消时仍在原详情。完成返回时恢复原行和焦点。撤销删除后恢复同一条记录 |

**交互约定**　用[分段控件](https://developer.apple.com/design/human-interface-guidelines/segmented-controls)切换记账类型，用独立按钮保存。分段拖动中只预览，取消恢复原选项。编辑面板的标题、正文和操作随同一容器进退，背景随进度变化。面板换高度、切换输入法、旋转屏幕或暂时切到银行应用时，保留金额、币种、光标和草稿。遵循 [Apple 面板指南](https://developer.apple.com/design/human-interface-guidelines/sheets)，同一时间只展示一个主编辑面板。

### 视觉与可访问性

- **常驻导航。** 正常显示时，首屏底部标签栏浮在流水上方，静止时可分辨材质边界。工具栏已有系统玻璃时直接使用。滚到底时，最后一行与操作按钮都可完整露出。依据 [Apple 材质指南](https://developer.apple.com/design/human-interface-guidelines/materials)。
- **金额优先。** 结余使用最醒目的数字，收入与支出并列。金额采用等宽数字和明确的正负号，转账写明方向。正文、表单、统计图和账目行使用稳定底色。大额数字或大字模式下先换行，保留完整金额、币种与小数位。
- **触控和读屏。** 项目以 [iOS 44 × 44 pt](https://developer.apple.com/design/human-interface-guidelines/accessibility) 和 [Android 48 × 48 dp](https://developer.android.com/develop/ui/compose/accessibility/api-defaults) 为常用操作的触控目标。VoiceOver 与 TalkBack 能读出交易方向、金额、币种、账户和状态。图表提供可逐项读取的明细，侧滑命令也能从详情进入。
- **视觉降级。** 支持浅色、深色和跟随系统。减少透明度或对比度不足时使用实色栏，减少动态效果时简化转场。关闭特效后仍能区分选中状态、当前层级与返回入口。

### iOS 和 Android 各自负责什么

| 决策 | iOS | Android |
| --- | --- | --- |
| 导航与面板 | SwiftUI 管理标签、页面栈、工具栏和面板。iOS 26 及以上在支持的系统控件上使用原生 Liquid Glass | Compose 实现相同的栏目和操作路径，使用 Android 的系统返回、键盘和安全区处理 |
| 材质与手势 | 系统处理玻璃、侧滑返回和面板拖动。较早版本沿用系统自带的栏与材质 | 用 Compose 实现相近的层次、圆角和跟手反馈。背景效果影响可读性或滚动流畅度时使用实色或半透明栏 |
| 首轮兼容验证 | 建议先测 iOS 16 与 iOS 26 及以上版本。iOS 14、15 仍列入兼容评估，需额外验证导航方案 | 保留旧 README 的 Android 8.0 兼容目标，覆盖较低性能设备与支持预测性返回的近期系统 |

采用 [Kotlin 官方的 iOS 混合导航方案](https://kotlinlang.org/docs/multiplatform/ios-liquid-glass.html)，SwiftUI 管理导航，Compose 渲染共享页面。每个转场只有一个控制方，避免重复标题栏、双重返回和重复提交。[NavigationStack](https://developer.apple.com/documentation/swiftui/navigationstack) 自 iOS 16 可用，系统玻璃能力与最低安装版本分别评估。Android 遵循[预测性返回](https://developer.android.com/develop/ui/compose/system/predictive-back)和[键盘与系统栏避让](https://developer.android.com/develop/ui/compose/system/insets-ui)的行为。

**UiUi 的使用边界**　采用 `uiui-apple-design` 的设计评审方法，用 [UIKit Gallery](https://uikit.even.how/) 校准导航、分段选择、玻璃材质和取消手势。[UiUi](https://github.com/ktiays/UiUi/tree/02fb4205e49ebdb05eb595f1b6b293a667ec7e55) 提供 C++20 组件与移动端宿主。首版复用现有 Kotlin 技术栈，暂不引入整套 C++ 渲染依赖。若个别交互需要真实 UiUi 组件，先单独验证输入法、读屏、手势冲突、包体和耗电，再决定是否接入。

### 共享代码的边界

| 共享部分 | 职责 |
| --- | --- |
| Kotlin Multiplatform | 统一处理金额、日期、账户、周期、汇率与报表。使用可控时钟验证跨月、闰年和换时区 |
| [Room KMP 与 SQLite](https://developer.android.com/kotlin/multiplatform/room) | 同一事务保存交易、账户变动和待同步任务。界面读取本地数据，切换标签无需重新拉取全部流水 |
| [Ktor Client](https://ktor.io/docs/client-engines.html) | 旧库与新模板分别映射字段，共用分页、重试、冲突核对和连接校验 |
| Compose Multiplatform | 复用流水、账户、计划、统计和编辑表单的内容。共享层维护业务草稿，平台层处理导航、焦点、键盘、通知、后台任务与凭据 |

原工程的 Activity、Hilt 只在 Android 端按需使用。旧版 SharedPreferences 仅用于迁移已确认的设置，令牌单独处理。共享层通过平台接口申请授权，不依赖 Android 生命周期或 JVM 专属日期接口。

## 6. 离线与同步怎样避免重复、少算和覆盖

### 写入与恢复

1. **先提交本地。** 一笔转账在本地同时更新转出、转入和手续费，任一步失败则全部撤回。同步时把两端和费用写在同一张交易页，避免一端成功、一端丢失。周月关联可稍后补齐。
2. **每次操作有稳定标识。** 绑定账本、交易、操作、计划期次和远端页面 ID。创建超时先按稳定 ID 查证。结果不明时显示「待核对」，不反复新建。已拿到远端页面 ID 后只补未完成的步骤。
3. **同时编辑可追溯。** 保存上次同步内容与远端编辑时间。写前读取远端，写后核对。不同字段可以安全合并时合并，涉及金额、账户、币种、日期、确认或删除的分歧保留两份供选择。直接在 Notion 修改的内容也按此核对。写前检查不能锁住远端页面，仍需保留操作记录和可恢复的旧值。
4. **处理多端重复确认。** 两台设备都离线时，各自能立即确认工资。重新联网后先拉取同一期次的记录，再处理本机待传项。若同时创建了两张远端页，应用按期次标识和实收内容合并统计，保留原页供用户清理。不同金额或分笔冲突进入核对，不能按金额相近自动合并。
5. **保护删除与恢复。** 保存带版本的删除记录，防止旧设备把删除内容重新上传。权限不足、网络失败或部分分页缺失都不能推断远端已删除。支持本地完整备份和恢复演练，包含计划、汇率及关联映射，排除令牌。同步前后能查看最后成功时间、待传笔数与冲突详情。

**冲突示例**　iPhone 离线确认本期全额 1,000 USD，Android 手机离线确认同一期全额 980 USD。同步时列出两个版本的金额、日期和账户，不汇总为 1,980 USD。若此前有一致的已确认版本，暂保留该结果。若是首次确认，暂时移出已核对总额，并显示受影响的账户和笔数。用户选定 980 USD 后，选择结果与被替代的交易标识一并同步。这样可以在同步后统一应用内统计，无法保证 Notion 在两端并发写入的瞬间只出现一张页面。

### Notion 接口升级清单

| 事项 | 设计要求 |
| --- | --- |
| 兼容旧配置 | 旧版固定于 [2022-06-28](https://github.com/RichardLiuda/Notion-Accounting/blob/cfd84b5ee1c5aa1d95a9a23efef5e88ffeb34513/app/src/main/java/com/RichardLiu/notionaccounting/di/NetworkModule.kt#L23-L32)。新版先由数据库 ID 发现 `data_source_id`，再查字段和页面，参见 [Notion 数据源升级](https://developers.notion.com/guides/get-started/upgrade-guide-2025-09-03) |
| 明确读取的属性 | 按当前 [2026-12-01 指南](https://developers.notion.com/guides/get-started/upgrade-guide-2026-12-01)锁定接口版本，查询明确传 `filter_properties`，否则默认只返回标题。金额缺失报错，不能解释为零。回收站操作使用 [`in_trash`](https://developers.notion.com/guides/get-started/upgrade-guide-2026-03-11) |
| 首次完整读取 | 按[分页规则](https://developers.notion.com/reference/pagination)传递原始游标。逐页检查不完整标志，达到[单次查询一万条上限](https://developers.notion.com/guides/data-apis/query-large-data-sources)时按创建时间分段，边界按页面 ID 去重，单个时间段仍超限则再细分或明确中止 |
| 后续增量 | 末次成功同步时间向前留重叠范围，按编辑时间拉取变更，全部落库后才推进同步位置。定期按页面 ID 复核缺失记录。用户切换账本时旧队列只对原目标生效 |
| 限流与异常 | 收到 429 或 529 时按 [Notion 限流说明](https://developers.notion.com/reference/request-limits)处理 `Retry-After` 和停用状态。无权限、字段变更、服务过载、断网分别提示。失败不清空本地数据 |

### 凭据与隐私

每位用户使用自己的 Notion 连接，只授权所选账本所需的权限。iOS 通过 [Keychain](https://developer.apple.com/documentation/security/keychain-services) 保存令牌。Android 通过 [Keystore](https://developer.android.com/privacy-and-security/keystore) 保护用于加密令牌的密钥。系统凭据存储不可用时允许继续本地记账，恢复连接时再请求授权，禁止将令牌明文落盘。

按 [Notion 凭据安全指引](https://developers.notion.com/guides/authorization/credential-security)和 [Android 日志保护建议](https://developer.android.com/privacy-and-security/risks/log-info-disclosure)，发布包、诊断日志和备份都不含令牌。诊断只保留错误类型和必要的请求标识。通知默认隐藏金额。用户可断开同步，另行选择保留或清除本机副本，明确提示尚未上传的记录。

## 7. 移动端实施顺序与验收

下面列出正式开发后的交付条件。当前阶段只交付规划文档。

| 阶段 | 后续交付 | 通过条件 |
| --- | --- | --- |
| 1 · 验证两端基础能力 | iOS 原生导航、Android 导航、共享表单与本地账本、合成旧库样例 | 两端均能输入中文和小数金额、保存后重启读回、取消后保持原账。确认最低系统版本与材质降级方案 |
| 2 · 完成本地记账 | 账户、收支、汇率、转账、周期计划、到账确认、编辑与撤销 | 两端分别断网完成第 3 节算例，期末金额一致。重复点击、撤销再确认不产生额外流水 |
| 3 · 接通个人 Notion | 可复制模板、旧库只读预检、双向增量同步、冲突处理与迁移回退 | iOS 与 Android 互换发起端，逐笔核对余额与结余。断网、切换设备和重复导入后无重复统计，旧总结保持原口径 |
| 4 · 移动端发布准备 | 日历统计、搜索筛选、系统提醒、备份恢复、无障碍、iOS 签名构建和 Android APK / AAB | 两端完成安装与恢复验证。Android 用原包名和匹配签名验证旧版升级路径，iOS 验证真机签名、通知和返回手势 |

### 手机交互验收

| 场景 | 两端都要检查的结果 |
| --- | --- |
| 打开、关闭与反向拖动 | 检查静止、展开中、完全展开、反向取消和回落。标题、正文、工具与遮罩同步，返回后恢复原行和焦点。中途取消不改账 |
| 金额输入与应用切换 | 在小屏手机输入小数、中文备注和长金额，打开键盘后保存仍可达。切到银行应用再回来，草稿不丢失。切换类型后不误提交 |
| 低版本与辅助显示 | 在新旧系统、明暗背景、大字号、降低透明度和减少动效下核对。使用 VoiceOver、TalkBack 完成一笔收入及一次撤销 |
| 离线与提醒 | 不授予通知权限、跨月关机或中断网络后重新打开，待确认工资仍可找到。点通知只打开对应期次，已确认时显示原流水 |
| 同步状态 | 能分清「已保存在本机」「等待同步」「已同步」「需要核对」。本地保存失败保留表单，同步失败保留已入账数据并可重试 |

### 发布前必须复现的场景

- **金额精度**　0.10 加 0.20 得 0.30，日元无小数、三位小数币种按各自精度校验。空值、零金额、溢出和非法输入不会写入。
- **跨月工资**　1 月 31 日计划于 2 月 1 日到账。1 月显示计划完成，实收只计在 2 月。闰年二月有 29 日，3 月仍在 31 日提醒。
- **部分到账**　计划 1,000 USD，实收 600 后待收 400。再关联已有的 400 流水时，合计恰为 1,000。撤销关联不删除原手工收入。
- **跨币种转账**　示例中的「本金 100，另扣 1」与「总扣款 101，已含 1」得到相同余额。撤销后恢复两个账户，手续费同步撤销。
- **缺少汇率**　离线记外币收入只改变原币余额，显示待折算。补价一次完成本位币统计，多次刷新不改已确认汇率。
- **分页与异常**　分别导入 101 笔和 10,001 笔，校验总数和逐币种金额。中途断网、字段重命名或权限撤销不显示虚假零账。
- **重复和冲突**　模拟创建成功但响应丢失、周总结关联失败、两台设备离线确认同一期、Notion 改金额而本机删除。核对前不重复计入，核对后各端一致。
- **旧库与新设备**　旧记录缺类型、缺币种或分类未识别时原值可追溯。换设备后历史确认结果和期初设置可恢复。重复导入、切换账本与回退均不串账。

**正式开发前最有价值的验证**　取得一份仅含字段名、类型、公式和关联方向的脱敏旧库结构，确认 `Real date` 如何生成、周月总结是否直接汇总 `Amount`、历史记录有无区分收支的其他依据。无需真实账目或令牌。若没有旧库样本，可以先按源码创建合成样例，旧库写入兼容性留待副本验证。
