# 用 Android Studio 排查 UiUi 切页卡顿

Android 2.2.4 起可以用 `tag:NAGlass` 查看切页日志。排查 2.3.6 时，建议先用 [Dev 包](../README.md#android-build)的示例账本复现。下文标注了旧版本的问题特征和修复版本，[验证记录](移动端验证.md)列出了各次测量的设备与范围。应用只写入 Android Logcat，不生成或上传日志文件。

<a id="rapid-report"></a>

## 连点统计周期后画面停止更新

在独立 Dev 的示例账本打开「统计」，快速点日、周、月、年，再反向点几次。对照选中的周期、下方日期和图表。接着在切换动画中点一次「记录」，再返回「统计」。检查日期是否保留、收支选项是否还在原位，以及底栏能否响应第一次点击。

在 Android Studio 的 Logcat 选择本次启动的应用进程，同时看 `tag:NAGlass` 和 `tag:IPR`。同页改周期不会为每次点击分配新的 `nav`。需要跟踪每次输入时，按下文开启逐帧日志。

| 观察到的日志 | 如何判断 |
| --- | --- |
| `page=report` 和 `stage=frame` 的序号增长，偶尔出现 `submitted=0` | UiUi 可以只推进动画时钟或检查上一帧，单个零值不足以判断卡死。检查操作后是否仍有新的非零提交编号。 |
| `Frame tick failed: frame can only be set with an identity transform` 连续出现，期间没有新帧提交 | 2.3.1 的复现特征。动画中的内容块仍带有平移，下一次布局却调用了要求变换为单位矩阵的 `setFrame`。触摸和布局可能同时报错。 |
| `stage=renderer reason=frameContract` 后出现 `mode=compose fallback=true` | 2.3.2 起，Android 宿主遇到帧处理逻辑异常时退出本次渲染会话。主界面保留导航和表单，使用 Compose 继续操作。可在「设置 → 液态玻璃」重试。正常连点不应走到这里。 |

[内容布局](../app/src/main/cpp/GlassLedger.cpp)在有变换时更新基础尺寸和中心，保留控件自己的动画。新的切换只结束上一次内容区的位移和淡入，切页前也会结束它们。[Android 帧异常处理](../app/src/main/cpp/UiUiFrameFailure.cmake)将逻辑异常交给已有的 JNI 失败回调，不记录异常正文。更新 UiUi 时需复核宿主的异常处理和 CMake 替换位置。

自动回归可运行 [WindowFlowTest.rapidReportRangesKeepRenderingAndAcceptTheNextTap](../app/src/androidTest/java/com/RichardLiu/notionaccounting/WindowFlowTest.kt)。仅在支持 UiUi 的专用设备上用 `-e rangeRounds 10` 连续切换 80 次。另用 [rapidSections](../app/src/main/cpp/tests/ReleaseChecks.h) 检查连续触摸之间只推进 1 到 4 帧、途中刷新数据以及恢复缓存页面时的位置。参见[2.3.2 验证记录](移动端验证.md#android-232)。

### 画面仍在更新，最后一次选择没有生效

在「统计」先选支出，紧接着连点「收入 → 支出 → 收入」。等报表稳定，检查镜片、选中状态和图表内容是否都指向收入。把同样的往返动作换成「周 → 日 → 周」。尽量让两次触摸落在同一帧内。

开启逐帧日志后，在同一进程和同一段时间内对照 `stage=touchUp`、`stage=pointer phase=2` 和 `stage=input`。对于位置明确、每次都切换到另一项的这组动作，每次抬手应该对应一次被接受的操作。手指在原选项上重按、拖动取消和打开自选期间需要分开看。主线程可能把两次状态变化合并到一帧，不能把 `stage=model` 的行数当作点击次数。

2.3.3 中，[UiUi 分段控件](../app/src/main/cpp/LedgerRows.h)在选项改变时记录顺序号。[主线程](../app/src/main/java/com/RichardLiu/notionaccounting/GlassBridge.kt)将已处理的序号和本帧数据一起交给渲染线程。某个控件有更新的操作时，旧帧不能改回它的选中项。已处理完这些操作后，程序仍能主动切换选项。用 [delayedSegmentSelection](../app/src/main/cpp/tests/ReleaseChecks.h) 重现同一组手势，另用 [LedgerFlowTest](../app/src/androidTest/java/com/RichardLiu/notionaccounting/LedgerFlowTest.kt) 验证同帧切换记录筛选和编辑交易类型。[实测结果](移动端验证.md#android-233)。

## 在 Android Studio 排查控件和转场

### 分段文字、松手回弹和记录菜单

**分段切换**　从「添加」开始，依次点收入、支出，再慢慢拖过中线。观察中间帧里的两个标题。在 Android Studio 中按当前应用进程筛选 `tag:IPR level:ERROR`。如果两边同时空白且每帧出现两次 `content has no Vulkan implementation`，先检查 [过渡图像的 Vulkan 注册](../app/src/main/cpp/IPRInterpolatedText.cmake)。UiUi 在选中状态变化时混合两种字重，Vulkan 需要绘制混合中的图像。保留镜片边缘的正常折射，不要为规避错误把标题固定成无动画的位图。

**松手回弹**　在「记录」长按上月箭头后松手，重复下月、回到本月和隐藏金额。再检查「详细记账」中的到账开关和保存按钮。用 [ReleaseChecks](../app/src/main/cpp/tests/ReleaseChecks.h) 在抬手后立即传入新模型，核对控件实例、按压缩放、镜片进度、回到静止和只触发一次。若只检查最终画面，会错过中途重建控件的故障。切换账本、外观或页面时仍要丢弃不属于当前页面的内容。

**更多操作**　打开菜单后，点空白处收起，立刻点一次搜索。再试系统返回和在关闭中重新点「更多操作」。选择排序或筛选时，下面的流水不能收到这次触摸。在 `stage=begin` 日志中同时查找 `page=book`、`fromLayer=root` 和 `layer=overlay`，即可定位菜单的打开事件。收起时两个层级的值互换。按同一 `nav` 查找带有 `stage=frame` 和 `first=true` 的首帧。首帧的 `elapsedUs` 包含应用处理和提交，不能当作屏幕显示延迟。两次手势靠得很近时，旧版延迟派发的返回事件可能会取到下一次抬手的时间，不能只靠 `inputUs` 判断是否吞点。

2.3.4 起，菜单、文字和材质都使用 UiUi 的帧时间。核对时分开看三件事。

- **动作节奏**　[原生场景测试](../app/src/main/cpp/tests/LedgerSceneTests.cpp)用 60、90、120 Hz 的时间戳检查首帧，再比较 100 毫秒时的真实弹簧进度。在第一帧补时间或乘倍速会让控件提前跳出起点。
- **取消后能否接着点**　空白处取消或系统返回后，检查下一次搜索的 `stage=touchUp`、`accepted=true` 和搜索面板。返回记录页的首个 `first=true` 可以早于玻璃收起。选择具体命令时仍须防止触摸穿透，确认只触发一次。
- **画面是否流畅**　单独看开合期间的 `workUs`、`gapUs`、GPU 耗时和 SurfaceFlinger 显示间隔。刷新率可能随手势改变，按当时的 `budgetUs` 评估。录屏与计时分开采集。见[2.3.4 真机对照](移动端验证.md#android-234)。

在隔离 Dev 上运行 `WindowFlowTest.cancellingRecordMenuAcceptsTheFirstNewTouch`。它按两种方式关闭菜单，150 毫秒后直接点搜索，期间不等待无障碍树刷新。用 `-e menuRounds 6` 交替跑六轮。`WindowFlowTest.segmentedTitlesSurviveVulkanWeightChanges` 检查转场中两侧的文字像素。更多背景见[本轮实测](移动端验证.md#android-231)。

### 面板里的下一层

打开「详细记账」，依次进入账户、分类和日期。每次点返回都应回到同一张表单，金额、备注和滚动位置保留。日期是独立的单日选择器。检查进出时标题和内容能一起移动，收起后表单可立即继续输入。系统开启减少动态效果时应直接到达目标。

在测试账本运行 `WindowFlowTest.recreatedDatePickerReturnsThroughTheReviewAndNeverPostsTheException`，检查「旧账核对 → 核对流水 → 日期」重建窗口后仍能逐层退回。模拟连接可运行 `WindowFlowTest.originalConnectionPreviewsBeforeWritingAndCanReturnToReadOnly`，验证原库预览、返回和确认。确认层用虚构数据，连接表单保持安全窗口。请勿为录屏关闭凭据保护。

如果界面仍然瞬间跳到下一页，先排除系统关闭动画的情况，再按操作类型定位。

- 进入核对详情、备份预览或同步预览时，检查 `GlassPage.step` 是否在第一行控件生成前调用。父页和子页需要独立的控件标识，UiUi 的导航控制器才能保留父页并推入子页。
- 在详情中打开日期时，面板应依次保留列表、详情、选择器三层。用 `LedgerSceneTests` 的 `sheetSteps` 检查转场中间位置、取消返回和窗口重建。取消后应仍能选择日期。
- 只在兼容界面快速返回时出现误触，检查 `SheetStep` 的转场状态。移动中的两页都应暂停点击与无障碍操作，停稳后只允许当前页响应。

### 滚动到标题下方

在「设置」上滑，让第一组内容从标题下面经过。标题收小居中，经过导航栏的那部分逐渐模糊。手指停在中间时应能看清下面一行。切去「统计」再回来，位置不应跳动。下拉回顶，检查第一行与初始位置一致，顶部没有残留色块。高对比度下使用实色保护标题。

在原生测试的 `scrollWindow` 中，先检查 UiUi 的 `ScrollEdgeEffectView` 在顶部透明、滚动后可见。内容原点采用 `minimumContentOffset()`，保存的滚动距离是当前位置减去原点。在首次布局时就固定视口原点，才能让导航控制器按实际栏高设置模糊范围。只把模糊开关打开，同时把整个视口裁在栏下面，会让可模糊范围缩为零。

### 日历与关闭弹窗

在 Dev 版打开「统计 → 自选」。翻到下月并点 1 日，检查上方分段控件是否显示新日期。快速反向翻页时，只读出已经落定的日期。日期格随页面移动期间，翻月键和快捷选项仍可用。复现时可以运行 `WindowFlowTest.uiuiCalendarCanReopenAfterCancellationAndKeepsOnlyConfirmedDates`。它会从闰年二月切换到三月，并检查日期更新后再继续测试退出。

选择一个新日期后轻轻下拉，再做一次完整下拉。前者应回弹，后者应显示一个包含三项操作的 UiUi 弹窗。在「继续编辑」后，已选日期和按钮状态应保持一致。不要在日志中输出日期、金额或备注。

### 预测返回与菜单

使用开启手势导航的 Android 14 或更新版本，在示例账本里依次打开「记录」和一笔流水。在 Logcat 里过滤 `tag:NAGlass message:predictiveBack`。启用下文的 DEBUG 级别后，记录手势的开始、撤销和提交。应用不逐帧打印手指位置。

| 字段 | 读法 |
| --- | --- |
| `phase` | 0 开始、2 撤销、3 提交。阶段 1 是渲染线程消费的跟手进度，日志略过。普通返回键可能只有阶段 3。 |
| `edge` | 0 为左边，1 为右边。没有滑动方向时可以是 2。 |
| `native` | `true` 表示 UiUi 消费了本次操作，含返回菜单上一级。`false` 允许宿主在提交时处理，例如窗口刚重建、还没有可显示的父页。 |

先拖到一半停住，比较详情标题和正文的位移方向。撤销后应能继续操作原页，且不应出现第二次导航。再从另一侧松手完成，底栏随父页出现。打开「… → 排序方式」后按返回应先退到菜单首页。读屏检查时选择可点击的「更多操作」按钮，菜单容器也有相同的无障碍标题。

先读 [2.2.5 的真机对照数据](移动端验证.md#android-225-真机切页)。付款提醒设置页在日志里标为 `paymentAlerts`，从控制中心打开的独立 UiUi 小窗标为 `quickTile`。它与主界面可能同时存在，按 `nav` 区分访问。不要收集整机通知日志或用真实交易复现故障。

### 检查返回动画中的底栏

在未连接 Notion、当月无流水的模拟器中，打开「记录 → 连接 Notion」，分别点左上角返回和按系统返回。2.2.6 上首个标签的加号和文字可能消失，点击区域和无障碍节点却仍然存在。仅检查导航状态、节点数量和帧耗时都会漏掉这个现象。

短页面会复用底部控件的玻璃画面。导航移动的是整页，底栏子控件本身没有变化。页面还在屏幕外时生成的缓存可能缺少左侧图标和文字，之后父层移动不会触发底栏的更新监听。等导航结束才刷新，仍能看到一块空白跟着页面滑入。

[页面控制器](../app/src/main/cpp/GlassLedger.cpp)在 `viewWillDisappear` 释放底栏离屏输出，在转场中随整页实时合成。只有 `viewDidAppear` 确认页面完全显示后，才允许在短页的纯色背景上重新缓存。取消侧滑时，仍被覆盖的页面也不保留这次过渡的图像。长列表继续实时折射。

复测时，拖住返回手势，确认「添加」在滑入屏幕的过程中就能显示加号和文字。取消侧滑，再检查左上角返回和系统返回。录屏只保留底栏区域，用邻近的「统计」定位随页面移动的「添加」。比较图标和文字时排除按钮尚在屏幕外的帧，另行检查首帧可见的部分。不要用静止截图推断动画中间帧。

[窗口测试](../app/src/androidTest/java/com/RichardLiu/notionaccounting/WindowFlowTest.kt)使用隔离空账本检查滑动中的图标和文字，回到原位后对比四个标签的像素并点按「添加」。[原生测试](../app/src/main/cpp/tests/LedgerSceneTests.cpp)逐帧检查进入和退出动画的合成路径，另检查侧滑取消、重新返回及静止后复用缓存。

在 Android Studio 选择已启用 UiUi 的测试模拟器，单独运行 `WindowFlowTest.shortBookTabBarRecoversItsPixelsAfterSyncNavigation`。如果日志显示跳过，请确认模拟器具有 Vulkan 驱动并打开了液态玻璃。在 `checkInteractiveBack` 里，`dx` 表示底栏离最终位置还有多远。`ink` 比较同一区域内图标或文字的前景像素数。若位移为零，应先检查手势是否真正进入交互转场。

模拟器忙时，一帧可能长于固定的截图延时。测试会按住手势，在选中的蓝色「记录」图标滑入取样区域的第一帧，检查同一张画面中的「统计」和「添加」。即使动画结束后图标恢复，手势中途缺失的像素也会让测试失败。

### 选择调试进程

选择 **Notion Accounting Dev**，在 Logcat 输入以下条件。若应用已运行，可在 Android Studio 选择 **Attach Debugger to Android Process** 并选中 `com.RichardLiu.notionaccounting.dev`。正式版与 Dev 数据独立，Dev 会显示自己的本机账本。

```text
package:com.RichardLiu.notionaccounting.dev tag:NAGlass level:INFO
```

当 Studio 构建成功但在流式安装时断连，可从项目根目录指定设备安装 Dev。该命令保留 Dev 的应用数据，正式包不变。

```sh
adb devices -l
export ANDROID_SERIAL='填写上一步列出的目标设备序列号'
adb -s "$ANDROID_SERIAL" install --no-streaming -r -t app/build/outputs/apk/debug/app-debug.apk
```

运行 `adb server-status` 可检查当前占用 ADB 服务端口的程序。无须停止其他正在连接手机的服务。

Debug 对 UiUi、IPR、Typeset 启用原生编译优化，应用自己的 JNI 和场景代码保留调试符号。设置 CMake 参数 `-DLEDGER_OPTIMIZE_DEBUG_RENDERER=OFF` 可对照未优化依赖的耗时。

复现有数据的切换时，在 Android Studio 运行 [WindowFlowTest.revisitTabsAfterLargeImport](../app/src/androidTest/java/com/RichardLiu/notionaccounting/WindowFlowTest.kt)。它在独立临时数据库创建 1,959 笔当月支出和 10 笔待处理旧账，自动点按「统计 → 记录 → 设置 → 添加」。默认两轮，可在运行配置的 Instrumentation arguments 中设置 `tabRounds=4`。返回时测试会关闭临时账本。运行设备用例会重启 Dev 进程，请先保存草稿。

## 先看默认日志

1. 手机连接 Android Studio，选择该手机，打开 **Logcat**。在「设置」中确认已开启「液态玻璃」。检查正式版时使用下方的包名。
2. 使用下面的[日志查询语法](https://developer.android.com/studio/debug/logcat)。在「添加 → 统计 → 记录 → 设置 → 添加」先各停留一秒，再连续切几次，最后打开并关闭「详细记账」。

```text
package:com.RichardLiu.notionaccounting tag:NAGlass level:INFO
```

3. 找到 `stage=begin` 的 `nav` 编号。过滤 `tag:NAGlass message:"nav=27 "` 可追踪单次切页。将 27 换成实际编号。`stage=input` 属于原页面，通过 `event` 和目标页面的 `begin` 对应。连续操作可能让旧页的结束日志出现在新页开始之后。
4. 对照第二次相同路径，区分首次建立图形资源与每次都会发生的工作。关闭液态玻璃再重复一轮，可用 `stage=renderer mode=compose` 确认已经切换。Compose 不输出 UiUi 帧数据。

## 需要逐帧细节时

在 Android Studio 的 Terminal 运行以下命令。若连接多台设备，在每条 `adb` 后加 `-s 设备序列号`。先记录两项原值，方便还原。

```sh
adb shell getprop log.tag.NAGlass
adb shell getprop debug.uiui.frame_log
adb shell setprop log.tag.NAGlass VERBOSE
adb shell setprop debug.uiui.frame_log 1
```

将 Logcat 查询改为

```text
package:com.RichardLiu.notionaccounting (tag:NAGlass | tag:IPR_ANDROID_FRAME) level:VERBOSE
```

`VERBOSE` 开启触摸、指针排队、每帧和主线程回调明细。`debug.uiui.frame_log` 是 UiUi 自带的设备级开关，可能影响其他使用相同库的应用。UiUi 每 32 次 tick 检查一次，继续滚动或切页直到出现 `IPR_ANDROID_FRAME`。某些系统可能拒绝设置该属性，应用的默认日志仍然可用。逐帧采样本身也会增加开销，建议只开十几秒。完成后恢复原值。若两项原先均为空，可执行

```sh
adb shell "setprop debug.uiui.frame_log ''"
adb shell "setprop log.tag.NAGlass ''"
```

终端也可直接[筛选 logcat 标签](https://developer.android.com/tools/logcat)。先启动应用，在项目目录执行以下命令，可用[本地汇总脚本](../tools/android-glass-report.py)将当前进程的切页按首帧耗时降序排列。也可把 Android Studio 导出的文件传给脚本。脚本仅用 Python 标准库在本机读取文本。

```sh
adb logcat -d --pid="$(adb shell pidof -s com.RichardLiu.notionaccounting | tr -d '\r')" -s NAGlass:V '*:S' | python3 tools/android-glass-report.py
python3 tools/android-glass-report.py ~/Downloads/glass.log --top 10
python3 tools/android-glass-report.py ~/Downloads/glass.log --routes
python3 tools/android-glass-report.py ~/Downloads/glass.log --graphics --top 10
```

`--routes` 按起止页面分组，列出有就绪时间的次数、日志中第一次出现的耗时、其余有效样本的中位数和最长耗时。首次样本不一定来自冷启动。2.2.5 的 `--graphics` 选取一次切换中日志里 `hostUs` 最大的已提交帧，各列来自同一帧。没有采集到的字段显示为 `-`。

## 怎么读

`NAGlass` 的 `Us` 后缀表示微秒，除以 1,000 得到毫秒。汇总脚本以毫秒显示。`budgetUs` 按报告的屏幕刷新率估算，实际刷新率可能动态变化。先看 `end` 的 `firstUs` 和 `peakUs`，再按阶段找出耗时高的环节。

| 阶段 | 重点字段 | 排查方向 |
| --- | --- | --- |
| `pipelines` | `loaded`、`durationUs` | 在 `surface op=attach` 前加载编译好的 Vulkan 管线。首次安装、缓存清理、驱动或设备变化、校验失败时会重新生成。只在本机代码缓存目录存储驱动数据 |
| `frame` | `responding`、`submitted`、`acquireUs`、`submitUs`、`presentUs` | 首次提交、获取图像、提交命令与请求呈现。未提交时 `submitted=0`，不会沿用上一帧耗时 |
| `frame` | `iprSeq`、`analysisUs`、`resourceUs`、`atlasUs`、`compositeUs`、`finalEncodeUs` | 开启 IPR 逐帧记录后，按 `iprSeq` 对照同进程的 `IPR_ANDROID_FRAME seq`，依次排查场景分析、资源、图集、合成和命令编码。应用的 `seq` 和 IPR 的计数相互独立 |
| `frame` | `rasters`、`rasterPixels`、`poolAlloc` | 图集栅格化尝试次数、像素总数和临时纹理池分配次数。若复访标签时仍很高，检查内容或样式是否变化 |
| `renderer`、`surface` | `mode`、`fallback`、`op`、`durationUs` | 确认启用 UiUi、建立 Vulkan 或回退 Compose，以及窗口挂载、释放的代价 |
| `touchUp`、`pointer`、`input` | `systemDelayMs`、`renderQueueUs`、`handleUs`、`mainQueueUs`、`targetTab` | 系统触摸分发、UiUi 等待渲染线程、事件回主线程。标签 0 到 3 对应添加、统计、记录、设置。`phase` 为 0 按下、2 松开、3 取消。`coalesced` 表示多次操作在重建页面前合并 |
| `begin` | `from`、`page`、`fromLayer`、`layer`、`depth`、`event` | 查看起止页、导航层和关联输入。`inputUs` 估计松手至原生回调间隔，没有可匹配的触摸时从回调开始计时 |
| `model` | `scheduleUs`、`presenterUs`、`encodeUs`、`windowDiffUs`、`same` | 等候主线程更新、组装页面、生成行数组、比较窗口及页面状态。`same=true` 的快照无需再交给原生层 |
| `update` | `renderQueueUs`、`jniUs` | 新页面快照等候渲染线程、跨 JNI 解码并暂存 |
| `frame` | `seq`、`gapUs`、`vsyncAgeUs`、`queueUs`、`workUs`、`totalUs` | 帧时钟间隔、开始处理时帧时间戳已有多旧、绘制任务排队和执行耗时。`late=true` 标记超预算或连续时钟间隔偏长的样本 |
| `frame` | `sceneUs`、`bindUs`、`pending`、`reconcileAgain` | 导航栈与场景协调、绑定页面、请求是否仍在等候应用、是否还需下一轮协调 |
| `frame` | `hostUs`、`layoutUs`、`planUs`、`measured`、`reused`、`cachedGroups` | UiUi 主循环、内容布局、列表测量、实际测量与复用行数、从标签缓存取回的分组数 |
| `frame` | `mount`、`unmount`、`mountUs`、`unmountUs`、`backdrop` | 分组实际创建与移除次数和耗时。玻璃背景缓存 1 为启用，0 为实时，-1 表示本帧没有重算缓存策略 |
| `frame`、`feedback` | `geometryUs`、`nodesUs`、`nodes`、`vsyncsWhileBusy`、`dirty`、`mainQueueUs` | 输入框定位、无障碍快照、渲染期间经过的刷新回调，以及回主线程等待时间。`nodes=-1` 表示本帧跳过快照 |
| `end` | `reason`、`frames`、`slow`、`responseUs`、`firstUs`、`peakUs` | 切页统计截至空闲、后续切页接替、窗口关闭或两秒采样上限。`-1` 表示本次没有观测到对应事件 |

2.2.5 的 `responseUs` 计到本次导航更新后第一次有新帧提交的原生 tick 结束。关闭面板时，收起动画已经开始，`firstUs` 可能还要等动画结束才能记录。两者都不等同于实际屏幕呈现时间。只有 `frame` 没有 `end` 时，脚本从 `responding=true`、`first=true` 取对应的 `elapsedUs`，仍标为 `partial`。

`firstUs` 计到第一次已处理目标页面的原生 tick 结束。`hostUs` 包含更新、布局、渲染和可能的等待，`layoutUs` 与 `planUs` 有嵌套，不能把所有字段相加。`slow` 是应用侧的超预算样本数。单次切页包含的样本从应用原生快照后开始统计。要核对屏幕实际呈现间隔，可配合[帧采样工具](移动端验证.md#在-android-手机上复测)。

`IPR_ANDROID_FRAME` 的计时单位为毫秒。`acq`、`ren`、`sub`、`pres` 分别帮助定位图像获取、渲染、提交和呈现调用。`rp`、`draws`、`allocMpx`、`poolHit`、`poolAlloc` 可用来观察渲染通道、绘制规模和资源复用。按同一进程、同一渲染线程的相邻时间对照两组日志。IPR 只对实际绘制计数，两种 `seq` 各自独立。

为控制开销，默认只记录切页开头、首个已应用帧、限频的慢帧及结束汇总。导出汇总中 `-` 代表缺少对应记录，`partial` 代表当前日志片段缺少结束行。明细分项取已记录样本的最大值。应用日志使用固定页面名称、计数和耗时，不记录路由参数、账目文本、金额、日期、输入值、令牌或触摸坐标。若需分享，建议只导出相应时间段的这两个标签。
