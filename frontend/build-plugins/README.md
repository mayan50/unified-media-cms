# build-plugins — Vite 构建插件源码目录

本目录存放参与 Vite 构建管线的项目自有插件源码，是**有效源码**，不是构建输出，禁止按目录名清理。

## vue-pdfz-wasm-patch.ts

P2a 阅读器扫描件（pdfjs 6.x JBIG2/OpenJPEG）所需的 wasmUrl 透传补丁，锚定 vue-pdfz@1.0.3。
由 `frontend/vite.config.ts` 同时挂载到主构建管线与 `optimizeDeps.rolldownOptions`，
保证 dev/build/preview 行为一致；设计依据见 `docs/plans/READER-SHELL-DESIGN-D1-20261105.md` §14.3。

迁移记录：2026-11-07 自 `frontend/build/` 迁入本目录（原目录名易被误判为构建产物，见
`docs/reviews/LIBRARY-RESET-PREPARATION-REVIEW-20261107.md` P1），Vite 引用已同步。
