# LingClient 26.2

**LingClient** 是与 LengPer 服务端解耦的独立客户端实验项目：
- **三加载器元数据去重骨架（`TriLoaderDeduplicator`）**：提供 Fabric / Forge / NeoForge 元数据扫描与 `modId` 冲突消解（当前为元数据与事件桥接骨架，完整运行时兼容仍需对应加载器实现）；
- **后台计算与帧预算队列（`lengper-client`）**：将视锥剔除、网格数据准备、粒子步进与资产解压等可并行工作卸载至 `ForkJoinPool` 与 Java 25 虚拟线程，通过 `2.5ms` 主线程预算队列提交，减少主渲染线程阻塞。
