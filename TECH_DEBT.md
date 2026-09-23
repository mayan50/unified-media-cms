# Tech Debt & Known Issues

## Stub / Placeholder Implementations

| # | File | Status | Notes |
|---|---|---|---|
| 1 | `plugins/video-frame/.../VideoFrameNode.java` | 空壳 | 无 FFmpeg 集成，`execute()` 只设 `FRAME_COUNT=0`，含 `// TODO: FFmpeg integration`。需删除模块或接入 FFmpeg |
| 2 | `pipeline-core/.../BaseInputNode.java` | 无用基类 | 0 个子类，`JobSourceScannerNode` 直接实现 `PipelineNode`。等价于 dead code |

## Removed (已删除)

| # | File | Reason |
|---|---|---|
| 1 | `backend/.../nodes/scraper/TmdbScraperNode.java` | 纯空壳，TODO 占位，已于 2026-05 移除 |
| 2 | `backend/.../nodes/io/FileSnifferNode.java` | 已拆分为 `JobSourceScannerNode` + `FetchSandboxNode` |
| 3 | `backend/.../pipeline/core/PipelineEngine.java` | 被 `PipelineOrchestrator` 替代 |
| 4 | `backend/.../pipeline/core/StandardTaskContext.java` | 被 `PipelineTaskContext` 替代 |
| 5 | `backend/.../config/DataInitializer.java` | 种子数据，非运行时依赖 |

## Future Work

- `VideoFrameNode`：接入 FFmpeg 或删除插件模块
- `pipeline-core` stub 类（`entity/Asset.java`、`entity/StorageNode.java`）：评估是否可通过接口彻底消除
