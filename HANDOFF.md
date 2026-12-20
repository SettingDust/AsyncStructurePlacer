# AsyncStructurePlacer 会话交接 · 2026-12-20

## 先读这里

默认 `worldgenSmoke` 保留调度、预测、边界、引用、查询、恢复和实际放置检查。实验代码已清理，旧 `-Pscenario`、`-Pstream` 等参数不再生效。历史结果见[原版拼图实验报告](docs/proposals/vanilla-jigsaw-limits.md)，请勿把旧命令跑出的默认回归当作实验复现。

当前优先级为普通 minecraft:jigsaw 半径 512，不改上限，暂停近似地形和放置修补，保留生产调度。[步行 JFR 对照](docs/proposals/vanilla-jigsaw-limits.md#半径-512-步行-jfr-对照) jfr37a–d 均提前完成。深栈样本中普通组样条映射约 6.41 GiB，占分配差额约 72%，执行样本仅 131/1895。历史 139 秒未复现。下一步先计数单列同 visitor 的样条重复子树，禁止跨列复用 NoiseChunk 绑定结果。

[512 高差细化对照](docs/proposals/vanilla-jigsaw-limits.md#半径-512按高差细化还是只补中心点)：原版双种子六起点，P95 ≤2 格的逐列回退需 3.59–26.39 秒，补中心点最大误差 44 格，均不接生产。下一步检查实际建筑入口和道路接缝，而非所有尝试列。

[512 已接受连接](docs/proposals/vanilla-jigsaw-limits.md#半径-512已接受连接的高度误差)：固定网格房屋/街道抽样超 3 格比例 10.2%/20.1%，细化 1.0%/1.5%。房屋组只占固定布局查询列约 6.5%。下一步试初筛后房屋连接精算、重验碰撞及实际方块验证；未证明放置质量。

[房屋定点精算](docs/proposals/vanilla-jigsaw-limits.md#半径-512房屋粗筛后定点精算)：homeB0/B1 房屋连接抽查零偏差，但 5.87–15.32 秒，五处房屋减少，街道超差 603/3072。仅 smoke，下一步优先核查实际门槛与道路和原算基准。

[实际门和土径](docs/proposals/vanilla-jigsaw-limits.md#半径-512features-后实际门和土径)：双种子各一个中心窗口，固定 32 的生成 2.93/2.78 秒、首次 FEATURES 等待 3.84/4.81 秒。门旁土径落差 >1 均与原算同数，未验证全范围或寻路。下一步测起伏远端与入口外侧通行，保留 smoke，不改调度。

[远端实际方块](docs/proposals/vanilla-jigsaw-limits.md#半径-512远端实际方块和门外通路)：加 `-PdoorWindows`，两种子八个远端窗口对照完成。种子 1 的 [7689,297] 固定网格底层下方空气 62/1527，原算 9/1458，房屋精算 6/752 但仅 8 扇门。下轮区分模板写入与天然地形，按建筑统计连续空洞及入口遮挡；不把空窗口计成无问题。暂不生产接入。

仓库 `E:/Projects/Minecraft/AsyncStructurePlacer`。本轮已删除 75 个实验场景、探针和相关测试文件，以及 5 个离线分析文件。保留默认回归、生产改动、历史报告、日志和 JFR。下文的实验步骤和后续建议反映各轮当时的状态。

当前优先收尾 `minecraft:jigsaw` 优化。生产调度隔离与近处 FEATURES 四段计时已完成。保持生产调度不变，保留完整 StructureStart、布局、随机序列和原版放置语义。默认中文交流。

先核对[原版优化优先级](docs/proposals/vanilla-jigsaw-limits.md#L50)和[四段计时](docs/proposals/vanilla-jigsaw-limits.md#L673)。重点量化完整规划的高度查询成本、真实间距下需要完整求解的候选数，以及普通和 C2ME 的首次等待、错误预测代价与内存。启动空档和邻区块依赖单独归因。

[原版地形规模匹配复测](docs/proposals/vanilla-jigsaw-limits.md#L807)已完成。独立 `-PliveRegions=scan`，种子 0、1 分别以 `21,22,18`、`11,10,13` 重放 P/A/B。普通和 C2ME 正反序共 16 次成功，一次近处超时另行重试。仅种子 1 B 复用 183 次，等待差反向，暂不生产接入。B 规划后中位数普通 646 ms、C2ME 1266 ms。[六次阶段复测](docs/proposals/vanilla-jigsaw-limits.md#近处请求最后一个直接依赖任务提交和执行入口)：普通慢样本首批任务提交到执行 7.68 s，另一次仅 2 ms。C2ME B 引用与 FEATURES 前主要等距离 6–8 的起点和距离 1 的 CARVERS。[邻区块回溯](docs/proposals/vanilla-jigsaw-limits.md#L878)表明种子 1 引用等到试炼密室，FEATURES 链上则是邻区块 NOISE，未汇聚。优先核算 ASP 各结构集的共享任务与执行成本，不接管 C2ME 调度；Tectonic 尚未按规模复测。生产调度未改。

[真实间距非起点实验](docs/proposals/vanilla-jigsaw-limits.md#真实间距的非村庄起点共享请求与远端求解)：每环境六个主样本 263 次请求、29 个独立键，未重复求解。两个未在中心放置且未被本窗口 Beardifier 读取的远端村庄占普通 12.875 CPU 秒。下一步按 prepareView 发起区块核对保守可达界，不可按中心距离直接剪枝。

[实际视图边界回放](docs/proposals/vanilla-jigsaw-limits.md#按实际视图回放根部件边界只诊断不裁剪)：原两个样本可排除 0/10、10/15，均仍需求解。刻意外移两区块后 5/5 可排除，使用的是事后根部件，不是生产优化。下一步验证求解前所有可能根部件的保守并集。

[求解前矩形并集](docs/proposals/vanilla-jigsaw-limits.md#求解前的根部件矩形并集仅烟测判定)：128 个候选矩形可在抽根前排除外层 5/5，原两例仅 0/10、5/15，仍需求解。仅诊断，下一步以 smoke 开关对新发现候选实际过滤，不能过滤恢复路径或按全局半径裁剪。

[实际过滤对照](docs/proposals/vanilla-jigsaw-limits.md#实际跳过新发现的村庄候选仅-smoke)已完成：`-PworkFilter` 仅 smoke。12 世界 10 对目标，引用、中心方块摘要及保留结构观测一致。外层少算 1667 件村庄，部分排除仍需求解。下一步测连续探索和延迟求解，不直接接生产。

## 已落地的设计

- Minecraft Fabric 1.21.1。扩展原版数据包 Jigsaw，size 0–256，距离 1–2048。远端结构引用通过 ASP 处理。预测不加载起点区块、不生成地形、不提前放置、不加 Chunk Ticket。只发布完整 StructureStart，每维度 `async_structure_placer/v2` 仅持久化实际消费的有效布局。
- [WorldPlans.kt](src/main/kotlin/settingdust/async_structure_placer/WorldPlans.kt) 每维度用 Default 的独立并发额度，实际规划 2，后台 1，查询交接另有 2。底层共享线程池。没有专用线程、抢占或固定延迟。
- [PlanCache.kt](src/main/kotlin/settingdust/async_structure_placer/PlanCache.kt) 的两个 scope 共享 SupervisorJob 和容量 256 的缓存。实际请求命中预测只提升需求标记，复用原 Deferred，继续在原调度器执行。取消单个等待者不取消共享工作。卸载时一起取消。
- [Predictions.kt](src/main/kotlin/settingdust/async_structure_placer/Predictions.kt) 串行选择目标、检查和展开。严格准入仍在，实际规划集合非空就暂停新预测。已运行的预测不占两路实际额度。持续需求可能导致预测饥饿，三路并行仍会争用 CPU、堆和内存带宽。
- [SplineMappings.java](src/main/java/settingdust/async_structure_placer/SplineMappings.java) 默认启用，限同步规划内同列、同 visitor、同源对象。用户接受省略图兼容性检查，有状态模组存在风险。关闭用 `-Dasp.disableSplineCache=true`，smoke 用 `-PdisableSplineCache`。C2ME 可绕过该路径。禁止跨布局共享可变 NoiseChunk。
- 保留原版路径的确定性和完整布局。新算法允许改变布局时独立验证种子确定性、覆盖、规模与放置。碰撞优化交给 SLO，通用噪声编译交给 C2ME。等高规划、按需分支、连接口重放等实验未接入生产。

## 最新证据

详见[调研报告](docs/proposals/vanilla-jigsaw-limits.md#L657)，前一节记录 20 组性能分析。Tectonic 3.0.28、Lithostitched 1.8.1、种子 0、半径 256、深度 24。先启动远处 P，再并发请求 A、B 的 FEATURES，最后消费 P。固定目标走 Predictions.update，未模拟玩家移动或错误预测。

| 运行 | A/B 排队 ms | 近处均返回 s |
| --- | ---: | ---: |
| prod1421 普通生产 | 165.45 / 4.92 | 14.88 |
| prod1422 C2ME 生产 | 1.79 / 2.62 | 8.63 |
| prod1423 普通共享对照 | 5503.10 / 64.80 | 18.39 |

生产两轮均验证 A、B、P 执行区间重叠。三轮均确认 P 起点未提前加载、消费复用同一对象。每组一次，无法推算稳定提速。构建、buildSrc 测试、普通与 C2ME 默认回归、`git diff --check` 通过。两次 Fabric Loader 重映射阶段 ClosedFileSystemException 在进入场景前失败，重试成功。

## 已执行的四段计时方案

此前普通环境慢轮 A 等待 22.44 s，规划执行 17.66 s，差额约 4.78 s 含排队 0.36 s。该样本来自之前的 smoke 隔离实验，成因未定。优先只改 smoke，先验证差额分布，再定位瓶颈。

1. 从 `DispatchTrial.java` 现有纳秒时间点按 A/B 分别输出 `submitted-issued`、`started-submitted`、`finished-started`、`returned-finished`，核对四段之和。P 可能在请求前完成，另算剩余等待。
2. 对照 [WorldgenTasks.java](src/main/java/settingdust/async_structure_placer/mixin/WorldgenTasks.java)、WorldPlans.prepareStarts/prepareView 和 `Scenario.java` 的放置回调。根据最慢区间再跟踪结构引用、邻区块依赖、地形与放置。异步阶段可能重叠，避免重复相加。FEATURES 返回也不等同客户端可见。
3. 普通与 C2ME 分开跑，比较 off、production，必要时加 shared。沿用布局规模 A/B/P 为 1784/825/1864 件，核验无重复生成、对象身份和放置。不要用单轮结果修改默认策略。

## 当前回归命令

在仓库根目录用 PowerShell 串行执行，逐条检查退出码。Gradle 优先 JBR 25，运行时遵从项目工具链。

```powershell
$env:JAVA_HOME='D:/Applications/Scoop/apps/intellij-jbr25-sdk-jcef/current'
$env:Path="$env:JAVA_HOME/bin;$env:Path"

./gradlew.bat build :buildSrc:test worldgenSmoke --offline --console=plain
./gradlew.bat worldgenSmoke -PtestC2me --offline --console=plain
git diff --check
```



## 续作记录 · 近处 FEATURES 计时已完成

上面的等待确认和下一步建议已执行。详见[四段等待和启动对照](docs/proposals/vanilla-jigsaw-limits.md#L673)。`parts1435` 至 `parts1442` 均通过。复用上面的场景命令并换新 runId，`-PsettleSpawn` 可选，先处理 5 秒服务端任务再开始实验。生产调度未改。

下一轮优先在普通慢轮跟踪初始加载结束至首个 `STRUCTURE_STARTS` 之间的生成任务就绪和出队。C2ME 重点区分邻区块依赖和调度延迟，尤其是 B 进入结构引用和 FEATURES 前的间隔。继续保留现有工作区。

## 局部生成原型 · district

District、Discovery 和分层 Jigsaw 属于独立新结构类型的 smoke 研究，暂缓推进。保留[街区与未知起点实验](docs/proposals/structure-types.md#L63)，运行编号 district04–07、lookup01–02。两组实验均未发布完整原版结构起点，耗时不能用来证明原版拼图提速。
