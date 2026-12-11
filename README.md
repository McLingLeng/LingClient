# LingClient 26.2

**LingClient** 是与 LengPer 服务端完全解耦的独立客户端仓库：
- **三加载器并肩兼容（Fabric + Forge + NeoForge）**：内置 `TriLoaderDeduplicator`，自动消解跨加载器重复 `modId` 冲突，杜绝重复模组报错；
- **多核并行计算引擎（`lengper-client`）**：`ForkJoinPool` 视锥剔除/网格构建/粒子步进 + Java 25 虚拟线程 CAS 资产热流 + `2.5ms` 帧预算主线程提交队列；
- **零重启进服热流同步**：对接 LengPer 26.2 服务端，自动缓存并热挂载服务端下发的插件资产与声明式玩法。
