# 用 Android Studio 排查 UiUi 切页卡顿

适用于 Android 2.2.4 的正式覆盖包。直接打开原来的账本即可，无需安装调试版或重配 Notion。日志只写入 Android Logcat。应用不生成日志文件，也不上传日志。

## 先看默认日志

1. 手机连接 Android Studio，选择该手机，打开 **Logcat**。在「设置」中确认已开启「液态玻璃」。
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
```

## 怎么读

`NAGlass` 的 `Us` 后缀表示微秒，除以 1,000 得到毫秒。汇总脚本以毫秒显示。`budgetUs` 按报告的屏幕刷新率估算，实际刷新率可能动态变化。先看 `end` 的 `firstUs` 和 `peakUs`，再按阶段找出耗时高的环节。

| 阶段 | 重点字段 | 排查方向 |
| --- | --- | --- |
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
| `end` | `reason`、`frames`、`slow`、`firstUs`、`peakUs` | 切页统计截至空闲、后续切页接替、窗口关闭或两秒采样上限。`firstUs=-1` 表示没有观测到该请求完成应用的帧 |

`firstUs` 计到第一次已处理目标页面的原生 tick 结束。`hostUs` 包含更新、布局、渲染和可能的等待，`layoutUs` 与 `planUs` 有嵌套，不能把所有字段相加。`slow` 是应用侧的超预算样本数。单次切页包含的样本从应用原生快照后开始统计。要核对屏幕实际呈现间隔，可配合[帧采样工具](移动端验证.md#在-android-手机上复测)。

`IPR_ANDROID_FRAME` 的计时单位为毫秒。`acq`、`ren`、`sub`、`pres` 分别帮助定位图像获取、渲染、提交和呈现调用。`rp`、`draws`、`allocMpx`、`poolHit`、`poolAlloc` 可用来观察渲染通道、绘制规模和资源复用。按同一进程、同一渲染线程的相邻时间对照两组日志。IPR 只对实际绘制计数，两种 `seq` 各自独立。

为控制开销，默认只记录切页开头、首个已应用帧、限频的慢帧及结束汇总。导出汇总中 `-` 代表缺少对应记录，`partial` 代表当前日志片段缺少结束行。明细分项取已记录样本的最大值。应用日志使用固定页面名称、计数和耗时，不记录路由参数、账目文本、金额、日期、输入值、令牌或触摸坐标。若需分享，建议只导出相应时间段的这两个标签。
