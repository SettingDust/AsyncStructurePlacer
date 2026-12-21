# 首次预测筛选实验归档

[还原补丁](join-filter.patch) 保存了 chain63、budget64 和 queue65 使用的首次筛选代码，包括两个原先未跟踪的测试文件中被移除的逻辑。它以此次清理后的工作树为基准。复现时需包含完整的 smoke 源集及其未跟踪文件，单独检出旧 HEAD 不够。补丁只恢复这三个文件的差异，不包含历史 JVM、依赖缓存或当时的生产调度器。

## 恢复和运行

在包含当前改动的独立项目副本根目录执行。先确认以下三个文件没有后续改动。

- `build.gradle.kts`
- `src/smoke/java/test/Route.java`
- `src/smoke/java/test/mixin/RoutePrediction.java`

```powershell
git apply --check docs/experiments/join-filter.patch
if ($LASTEXITCODE) { throw "请先核对基准版本" }
git apply docs/experiments/join-filter.patch
if ($LASTEXITCODE) { throw "恢复失败" }
```

按需逐条运行。第一条是全范围立即采样对照，第二条按距离筛选，第三条按数量截断并检查静止恢复。普通环境与 C2ME 串行运行，C2ME 各加 `-PtestC2me`。

```powershell
./gradlew.bat worldgenSmoke -Proute=on -ProuteStages -PpredictOnJoin
./gradlew.bat worldgenSmoke -Proute=on -ProuteStages -PpredictOnJoin -PjoinNear=21
./gradlew.bat worldgenSmoke -Proute=on -ProuteStages -PpredictOnJoin -ProuteStart=8192 -PjoinBudget=4 -PholdTicks=60
```

半径组还使用过 19。预算组比较 2、4、8 个候选和起点 X 为 4096、8192 的路线。两种筛选互斥。预算组会重置 `WorldPlans.previous`，以便玩家静止时在下一周期恢复候选。查看 `ASP_BUDGET`、`ASP_EARLY`、`ASP_JOIN` 和 `ASP_ROUTE_OK`。历史数据与限制见 [chain63](../proposals/vanilla-jigsaw-limits.md#chain63-首九区块的最晚依赖)、[budget64](../proposals/vanilla-jigsaw-limits.md#budget64-首次候选预算与静止恢复) 和 [queue65](../proposals/vanilla-jigsaw-limits.md#queue65-c2me-写锁与重排等待)。

如需撤销恢复，先运行 `git apply -R --check docs/experiments/join-filter.patch`，通过后执行 `git apply -R docs/experiments/join-filter.patch`。后续版本若变更了候选排序或位置去重字段，需先复核补丁与对应注入点。
