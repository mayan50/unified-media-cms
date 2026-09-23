# REQ-202606-FULL-E2E: WebDAV书籍全流程E2E测试

## 需求背景
用户要求使用 WebDAV 下的"已整理txt文件"和"蓝汐"两个目录的真实数据，进行全流程E2E测试。
测试流程需覆盖：章节解析、刮削（豆瓣/JJWXC）、刮削不到时AI智能识别、转EPUB、写入保存到MinIO。

## 测试数据源
- **输入**：WebDAV-只读源 (`f206fd5d-6e21-4a9e-aef7-e31a40c619a3`)
  - `/已整理txt文件/` — 9个TXT文件
  - `/蓝汐/` — 6个TXT文件
- **输出**：MinIO-输出 (`0f1f18a7-39e3-4c29-bec5-feeb7115ed7a`)
- **LLM**：Ollama @ 192.168.0.121:11434，模型 qwen2.5-coder:32b

## 测试流水线设计
```
Source(WebDAV) → TxtExtractor → ChapterParser → BookTextAnalyzer → DoubanScraper → JjwxcScraper → FormatConverter(TXT→EPUB) → ArchiveNode(MinIO)
```

## 修改范围预估
- 无需修改源代码（纯测试）
- 创建 Playwright E2E 测试脚本
- 需要通过前端 UI 创建模板和Job

## 关键配置
- 后端: http://localhost:8090
- 前端: http://localhost:5173
- Ollama: http://192.168.0.121:11434
- MinIO: http://localhost:9000

## 实际修改文件清单
（待填充）
