# AsyncStructurePlacer 会话交接 · 2026-12-20

## 先读这里

默认 `worldgenSmoke` 保留调度、预测、边界、引用、查询、恢复和实际放置检查。实验代码已清理，旧 `-Pscenario`、`-Pstream` 等参数不再生效。历史结果见[原版拼图实验报告](docs/proposals/vanilla-jigsaw-limits.md)，请勿把旧命令跑出的默认回归当作实验复现。

新烟测 `-Proute=on|off|long` 见[大范围提前规划的连续移动对照](docs/proposals/vanilla-jigsaw-limits.md#大范围提前规划的连续移动对照)。平坦世界短路线两环境均有 17/20 个普通和 5/7 个扩展需求提前就绪，终点未观察到提速。长路线普通组和 C2ME 的未用淘汰分别为 56/320、58/319，扩展任务占未用淘汰累计历时的 97% 以上。C2ME 首次长路线覆盖不足，复跑通过。先验证转弯、折返与侧向预测成本，生产策略未调。
连续移动对照之后补测了 `expiry50b`。普通/C2ME 均通过高速、瞬移、折返和离开场景。瞬移和离开将旧 512/48 村庄预测在约 1–24 ms 内取消，瞬移新区域首次执行从 13.36–32.90 s 降至 1.24–3.41 ms。折返会丢弃已完成工作，普通回程 49.94→66.34 s，C2ME 18.64→24.80 s。保留 8 区块滞回，暂不调整生产策略。

旧转弯和折返基线误开预测，折返记录取自掉头点，已撤回。

[trace61 逐起点重测](docs/proposals/vanilla-jigsaw-limits.md#trace61-逐起点重测) 已补齐直行、转弯、折返。`-ProuteOff` 关闭预测，`-PkeepPredictions` 仅禁止出界取消。默认六组 126/156 就绪，30 次未命中全部早于首次范围内位置快照。507/633 个预测截止未用且仍在缓存，消耗约 33.69 秒同步生成线程 CPU。19 次均无出界取消或重算，无法量化取消效果。优先单独对照首次快照时机。

[join62 首次采样](docs/proposals/vanilla-jigsaw-limits.md#join62-玩家加入后立即采样) 已用 `-Proute=on` 对照额外加 `-PpredictOnJoin`。四对首批 20 次需求从全未中变为 7 就绪、7 在途、6 未中。起始区块均更快，但 C2ME 前九区块全部完成晚了 216 和 221 ms。仅烟测，保留生产周期采样，先追踪前九区块的最晚依赖。

[chain63 首九区块的最晚依赖](docs/proposals/vanilla-jigsaw-limits.md#chain63-首九区块的最晚依赖) 已完成 12 次。C2ME 全量立即组最晚直接依赖完成到 FEATURES 入口相隔 108、536 ms，未汇聚到昂贵结构起点。补测首次限距 21 复用两个扩展起点，九块齐备 906、1229 ms。19 组漏掉一个起点。21 是已知路线事后选值，暂不进入生产。后续换起点测首次候选预算与第八、九块的请求时机。

[budget64 首次候选预算](docs/proposals/vanilla-jigsaw-limits.md#budget64-首次候选预算与静止恢复) 共 20 次主对照、3 次 C2ME 复跑、2 次静止恢复。预算 2 两点均漏扩展需求，4 只在新起点漏。8 与全量立即在新起点都有五秒级慢样本。静止恢复依赖烟测去重重置。先保留生产周期采样，追踪 C2ME 最晚直接依赖完成至 FEATURES 入口的间隔。

[queue65 C2ME 写锁与重排等待](docs/proposals/vanilla-jigsaw-limits.md#queue65-c2me-写锁与重排等待) 八轮 72 个首批区块，依赖完成至 FEATURES 入口的累计间隔中锁重试占 94.5%。关闭预测仍有 1.28 秒锁重试。旧 3.22 秒间隔未复现。先查冲突锁坐标、持锁任务阶段和持锁时长，保留生产策略。

[owner66 区域锁持有者与结构放置](docs/proposals/vanilla-jigsaw-limits.md#owner66-区域锁持有者与结构放置) 六轮 54 个目标，192 次冲突均定位。持锁阶段为 FEATURES 或 INITIALIZE_LIGHT，无直接 ASP 准备等待。按等待累计约 94.8%–95.9% 与 placeInChunk 墙钟重叠。继续按结构 ID、起点拆解放置阶段和线程 CPU，保持生产调度。

[place67 持锁结构放置分段](docs/proposals/vanilla-jigsaw-limits.md#place67-持锁结构放置分段) 八轮 C2ME 平坦路线通过。细分批 108 次持锁放置中 placeEntities 占 84.8% 墙钟，12 次放置贡献实体阶段 99.3%。关闭预测也出现。下一步按实体类型、首次加载和线程栈拆解创建、finalizeSpawn、加入世界及等待。生产策略不变。

[entity68 同进程首批村民与后续起点](docs/proposals/vanilla-jigsaw-limits.md#entity68-同进程首批村民与后续起点) 两轮 97/97，31 个摘要匹配。首批村民创建 374–575 ms，JFR 指向 AI 初始化期间的类加载与监视器竞争。后续十个起点各 132 次，最大 8.75/17.87 ms。保留生产调度，优先同 JVM 新世界同起点复核冷启动。

[entity69 同 JVM 新世界复测](docs/proposals/vanilla-jigsaw-limits.md#entity69-同-jvm-新世界复测) 两种预测模式各连续重建三个独立世界，31 个共同需求布局一致。相同小结构六实体首轮累计 902/1015 ms，后两轮 4–10 ms，近九块锁重试也明显缩短。冷启动单列，生产不变。下一步优先用普通噪声地形评估预热后持续探索。

[noise70 正常地形持续探索](docs/proposals/vanilla-jigsaw-limits.md#noise70-正常地形持续探索) 四组各预热一次后换新世界，均覆盖 97/97。预测使普通组到达慢 24.92 秒，C2ME 快 8.48 秒但迟到块数增加。四个共同有效小结构均就绪，两座共同大村庄均未提前完成。普通组 `[10896,2]` 进入范围到提交相隔约 85 秒。生产策略不变，下一步拆分候选排序、并发占用与需求准入。

[gate72 候选刷新与预测名额](docs/proposals/vanilla-jigsaw-limits.md#gate72-候选刷新与预测名额) 普通复测 B 从范围内到提交 46.94 秒，旧候选等名额占 46.49 秒，B 初始未进前 64。C2ME 等名额 23.15 秒，随后准入挂起 27.19 秒，其中仅 3.20 秒在 B 由真实需求启动前。上一轮 85 秒无法回填。生产不变，下一步可对照方向排序并检查后方需求。

[dispatch73 独立刷新与按容量准入](docs/proposals/vanilla-jigsaw-limits.md#dispatch73-独立刷新与按容量准入) 已修改生产调度。两组正式轮双名额占用期间均刷新 13 次，C2ME 的 B 提前 3.50 秒启动。普通累计停走增加，尚未证明稳定提速，优先复查普通组生成 CPU。

[cost74 普通地形交替对照](docs/proposals/vanilla-jigsaw-limits.md#cost74-普通地形交替对照) 新减旧停走 +5.10/−57.87 秒。刷新累计低于 136 ms，高度查询占计时布局执行样本约 91%。新版两次均有未消费的 D 与 B 的需求等待重叠约 35–39 秒，旧版无重叠。下一步固定刷新，仅对照准入。

[admission75 固定刷新只切换准入](docs/proposals/vanilla-jigsaw-limits.md#admission75-固定刷新只切换准入) 隔离对照 16 轮全覆盖，正式轮有限减严格停走普通 +12.86/+32.83 秒，C2ME −1.14/+1.29 秒。后续 7 个有效需求均就绪。有限准入使未消费的 D 与 B 等待重叠，因果未定。生产仍为有限准入，建议多起点复核严格基线。

[admission76 两个起点复核准入](docs/proposals/vanilla-jigsaw-limits.md#admission76-两个起点复核准入) 16 轮覆盖 97/97。严格准入在 `[10176,2]` 两环境均缩短停走，在 `[10765,2]` 均延长停走。后一路线 D 先于 B 占用名额，严格组还需等 A 完成。普通 B 提前量由有限的 11.36 秒缩短至严格的 4.05 秒。保留独立刷新与有限准入。四个正式 b 世界在 D 提交前的最新候选列表中都没有 B。D 提交后 4.07–6.05 秒，B 才首次入选，均排第 64。后续先区分搜索范围和候选截断，再评估排序。

[candidates77 搜索范围与候选截断](docs/proposals/vanilla-jigsaw-limits.md#candidates77-搜索范围与候选截断) 村庄搜索半径为 34+64=98。普通和 C2ME 正式轮在 D 提交时，B 已在范围内，排 84/189，D 排 64。B 进入前 64 后又等 26.20/10.99 秒才提交。优先验证截断前的排序能否改变名额分配。临时探针已移除，生产策略未改。

[rank78 方向排序回放与真实路线](docs/proposals/vanilla-jigsaw-limits.md#rank78-方向排序回放与真实路线) 两环境直行均让 B 先于 D 提交，B 需求等待普通 40.21→9.34 秒、C2ME 18.83→3.23 秒。但转向和折返都提前启动了未消费的 A，普通转向移动停走增加 15.95 秒。保留生产排序，下一步回放只在原有待提交任务之间引入替换机会的方案。实验代码及日志在本地 build 目录。

[rank79 同组受限替换](docs/proposals/vanilla-jigsaw-limits.md#rank79-同组受限替换) 隔离实测直行 B 先于 D，需求等待普通 40.21→7.83 秒，C2ME 18.83→4.02 秒。转向和折返未提前启动 A。D 仍在 A 完成后提交，未证明 CPU 节省。保持生产策略。下一步换起点交替对照，检查已缓存或在途的替入目标是否延误其他真实需求。

[rank80 双起点复测](docs/proposals/vanilla-jigsaw-limits.md#rank80-双起点复测) 16 世界通过。10176 无替换仍有明显计时波动，10765 复现 B 优先。系统满载样本仅用于行为核对，未覆盖已完成缓存占位。生产排序保持不变。

[rank81 静止后的候选占位](docs/proposals/vanilla-jigsaw-limits.md#rank81-静止后的候选占位) 历史快照中 12 次已缓存替入均在转向，原目标收到需求时已就绪。方向加权、受限替换和条件回退实验暂停。

生产预测继续按距离减影响半径排序，单人和全局各限 64 个候选。单人排序与多人轮询已分开。PlanCache 无需引用 Predictions。保留三个并发控制点。调度器限制同时执行的协程，缓存根据 pending 决定能否接纳预测，信号量限制已提交且尚未结束的预测。取消后键可立即复用，旧任务完成前仍占名额。默认 smoke 的 ASP_EXPIRY_PERMITS_OK 覆盖这一时间窗口和同键重入。

默认 worldgenSmoke 由 [SmokeMixins](src/smoke/java/test/SmokeMixins.java) 选择测试注入，启动时输出 ASP_SMOKE_MIXINS。普通和 -PtestC2me 默认均只启用 EnableStructures、DelayView、ObserveLayout、PauseExpansion。-Proute 开启路线记录，-PexpiryTrial 单独使用取消实验挂钩。普通噪声路线开启预测时才需要 RouteGate。-ProuteStages 开启阶段记录，配合 -PtestC2me 时附加队列、区域锁和放置计时。-PentityTrace 独立启用实体计时。所有诊断仍随 smoke 源集编译。

首次预测半径和候选预算已[归档](docs/experiments/join-filter.md)。现行路线保留立即采样、起点静止和折返停留，不再重置位置去重字段。`ASP_JOIN` 记录 hold，`ASP_EARLY` 保留任务数和 CPU 统计。

路线通用 JFR 用 `worldgenSmoke -Proute=on -ProuteTrace=profile -ProuteWorlds=2 -ProuteCost`，输出 `build/profile-1.jfr`、`build/profile-2.jfr`，可用 `java src/smoke/java/test/RouteProfile.java build/profile-2.jfr` 分析。通用模式不加载实体探针。需要实体阶段时改用 `-PentityTrace=profile`，兼容 `-PentityWorlds=2`。两个录制名参数互斥，世界数参数可独立于录制使用，单世界输出无编号。默认平坦路线一轮、噪声路线两轮，旧实体录制默认一轮。

check90 普通与 C2ME 默认回归通过。平坦路线普通通用录制和 C2ME 旧实体录制各两轮，均覆盖 97/97。通用录制未出现 asp.EntityPhase，旧实体录制每轮 1815 条；仅验证功能。生产静态审查待复现的边界包括损坏布局在起点与远端回退不一致、扩展预测晋升后异常向需求传播，以及自定义模板的 48 格估算可能低估实际范围。建议先用隔离世界核对损坏存档，不改调度参数。

已[复现存档分歧](docs/proposals/vanilla-jigsaw-limits.md#recovery92-存档恢复与共享失败)并[修复不可读布局的起点回退](docs/proposals/vanilla-jigsaw-limits.md#skip93-不可读布局的起点过滤)。`worldgenSmoke -PrecoveryTrial` 与 `-PtestC2me` 各八个临时世界。截断和模板缺失均在两端跳过对应集合，同区块独立小型结构正常生成。完整和缩小组复用 1696 个部件。保留原文件，不回填已生成区块。默认 `ASP_PROMOTION_FAILURE_OK` 验证缓存失败后下次请求可重试，已晋升任务的现有等待者仍收到同一失败。

当前定位为大范围提前规划 Jigsaw 结构，同时支持超大结构。随机扩散放置且成员均为原版 JigsawStructure 的集合可提前规划。普通集合在起点生成时复用已完成或进行中的预测，未命中或预测失败交给原版。影响半径超过 8 区块时整组按需规划，扩展引用并持久化实际消费的有效布局。范围缩小后仍恢复已有存档。下文实验优先级和 [步行 JFR 对照](docs/proposals/vanilla-jigsaw-limits.md#半径-512-步行-jfr-对照) 属于历史记录。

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
- [WorldPlans.kt](src/main/kotlin/settingdust/async_structure_placer/WorldPlans.kt) 每维度用 Default 的独立并发额度，实际规划 2，后台 2，查询交接另有 2。底层共享线程池。没有专用线程、抢占或固定延迟。
- [PlanCache.kt](src/main/kotlin/settingdust/async_structure_placer/PlanCache.kt) 的两个 scope 共享 SupervisorJob 和容量 256 的缓存。实际请求命中预测只提升需求标记，复用原 Deferred，继续在原调度器执行。取消单个等待者不取消共享工作。卸载时一起取消。
- [Predictions.kt](src/main/kotlin/settingdust/async_structure_placer/Predictions.kt) 每 20 tick 检查玩家区块集合。位置变化后按玩家周围 64 区块加结构集影响半径选择目标，多人轮询去重，最多 64 个。候选刷新和提交分用查询调度器上的两个协程，过期列表跳过。最多两个预测，只有缓存中未完成布局少于两个时才接纳新预测。真实需求直接请求，晋升不重复占用。所有玩家距起点均超过结构集影响半径加 72 区块时，取消仍在排队或执行的纯预测。空玩家集合和资源失效也取消纯预测。已提升任务和已完成缓存保留。
- [JigsawCancellation.java](src/main/java/settingdust/async_structure_placer/mixin/JigsawCancellation.java) 在 `tryPlacingChildren` 入口检查 [当前同步生成任务](src/main/kotlin/settingdust/async_structure_placer/PlanningCancellation.kt)。每次展开父部件时检查一次，单次高度查询不会被强制中断。取消的任务退出后释放并发名额，折返重新完整计算。默认烟测 `ASP_CANCEL_OK` 在影响半径 18 的村庄验证距离 90、91 及空玩家集合，普通和 C2ME 均加载 SLO 1.0.13 通过（cancel49）。8 区块缓冲为初值，未测量高速移动下的净收益。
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
