# MAM 物料总管（AssetInspectorModal）— 功能设计文档

> 版本：1.0  
> 日期：2026-06-08  
> 状态：开发中

---

## 一、组件定位与架构原则

### 1.1 核心定位

`AssetInspectorModal.vue` 是一个独立的大型全局弹窗组件，专门用于统管当前资产（Asset）下所有的非纯文本附属媒介（封面、背景图、字幕、音轨、NFO 描述文档等）。

### 1.2 架构原则

- **展示与操作彻底分离**：严禁在 AssetDetailView.vue 主界面上直接放置任何附件上传、删除表单。主界面只做信息呈现。
- **收敛底层 I/O**：该组件是全站唯一允许触发附件类 VfsSaveCommand 的前端入口。
- **大一统模型**：无论前端呈现的是海报画廊还是字幕列表，底层数据结构必须统一映射到后端的 `AssetAttachment` 实体。
- **前端显示的来源是后端**：角色标签、Tab 分类等显示文本由后端接口提供，前端不做硬编码，方便后续扩展。

---

## 二、交互入口设计（Entry Points）

该组件在资产详情页中拥有两个标准触发入口：

### 2.1 直达视觉中心

- 触发方式：鼠标悬停在 Hero 区的 3D 悬浮封面上时，显示编辑图标（`mdi-image-edit`），点击图标打开物料总管。
- 默认状态：弹窗打开后默认激活「视觉与美术」Tab，选中 COVER 类别。

### 2.2 全局管理入口

- 触发方式：在 Hero 区的操作行（与"想看"、"编辑元数据"、"删除"并列），增加标准按钮「📦 物料管理」。
- 默认状态：弹窗打开后默认激活第一个 Tab。

---

## 三、弹窗内部布局与视图体系

### 3.1 弹窗规格

- 类型：大型对话框（Large Dialog）
- 尺寸：80vw × 80vh
- 布局：左侧垂直导航（`<v-tabs vertical>`）+ 右侧多态工作区（`<v-window>`）

### 3.2 Tab 体系

#### 🎨 Tab 1: 视觉与美术（Artwork）

- **涵盖角色**：COVER（封面）、BACKDROP（背景图）、LOGO（徽标）、BANNER（横幅）
- **视图形态**：画廊模式（Gallery Grid View）
- **交互核心**：
  1. 左侧二级菜单：列出当前支持的图像角色（封面、背景等）
  2. 网格展示：右侧将该角色下的所有历史图片以网格平铺
  3. 主图状态：当前生效的主图右上角带有醒目的 [主图/Primary] 角标
  4. 悬浮操作：鼠标悬停于非主图上，呈现 [设为主图] 与 [删除] 操作区
  5. 上传区：画廊首位或末位固定一个虚线 [+ 上传图片] 拖拽区
- **二期占坑**：预留裁切图标，点击提示 "该功能正在疯狂开发中，敬请期待"

#### 💬 Tab 2: 字幕与音轨（Subtitles & Audio）

- **涵盖角色**：SUBTITLE（字幕）、LYRIC（歌词）、AUDIO_TRACK（外挂音轨）、THEME_SONG（主题曲）
- **视图形态**：高级列表模式（Advanced Data Table）
- **交互核心**：
  1. 格式徽章：清晰展示后缀名（如 .srt, .ass, .vtt, .lrc）的 Badge
  2. 语言选择器：列表每行包含下拉选框，允许用户标记语种（zh-CN, en-US 等），与后端 `language` 字段挂钩
  3. 强制默认标记：提供 Radio 按钮，允许用户将某一条字幕设为 [默认/Forced]
  4. 上传表单：列表上方提供上传按钮，上传时可让用户预选语言

#### 📄 Tab 3: 文档与元数据（Docs & Meta）

- **涵盖角色**：NFO_META（NFO 描述文件）、BOOKLET（电子小册）
- **视图形态**：极简资源列表（Minimal Resource List）
- **交互核心**：
  1. 基础操作：仅提供 [上传]、[下载到本地]、[删除] 三大金刚按键
  2. 代码预览（二期占坑）：对 NFO 文件保留 [预览] 眼睛图标，点击提示 "Coming soon"
  3. 防误删提示：对 NFO_META 删除时，弹出高亮警告（"这可能导致第三方刮削器无法识别该资产"）

---

## 四、前后端数据交互契约

### 4.1 获取物料列表

- 接口：`GET /api/attachments/asset/{assetId}`
- 前端处理：拿到所有附件 JSON 数组后，利用 computed 属性根据 `attachmentRole` 自动过滤并分发到对应 Tab（一次调用，全 Tab 共享）。

### 4.2 提交新增物料

- 接口：`POST /api/attachments/upload`
- 必传参数：`assetId`、`file`、`role`
- 可选参数：`language`（字幕/音轨类附件的语种标记）

### 4.3 更新物料属性

- 设为主图：`POST /api/attachments/{id}/set-primary`
- 修改字幕语言（新增接口）：`PUT /api/attachments/{id}`，body `{ "language": "zh-CN" }`

### 4.4 删除物料

- 接口：`DELETE /api/attachments/{id}`

### 4.5 角色元数据接口（新增）

- 接口：`GET /api/attachments/roles`
- 返回值：所有角色定义列表，包含 `role`、`label`、`tab`、`icon` 等字段
- 目的：前端显示文本由后端驱动，方便后续扩展新角色时只需改后端

---

## 五、后端改动清单

### 5.1 AssetRole 枚举扩展（pipeline-core 模块）

新增枚举值：

| 枚举值 | label | mainFile |
|--------|-------|----------|
| LOGO | 徽标 | false |
| BANNER | 横幅 | false |
| LYRIC | 歌词 | false |
| AUDIO_TRACK | 外挂音轨 | false |
| THEME_SONG | 主题曲 | false |
| BOOKLET | 电子小册 | false |

### 5.2 AssetAttachment 实体新增 language 字段

- 字段：`language VARCHAR(16)`
- 含义：字幕/音轨附件的语种标记（如 `zh-CN`、`en-US`），与 `languages` 表的 `code` 对应
- 可为 null，非字幕类附件此字段为空

### 5.3 AssetAttachmentDTO 新增 language 字段

### 5.4 AssetAttachmentController 改动

- upload 接口新增 `@RequestParam(value = "language", required = false) String language`
- 新增 `PUT /api/attachments/{id}` 接口，支持更新 `language` 字段
- 新增 `GET /api/attachments/roles` 接口，返回角色元数据列表

### 5.5 AssetFileDbHandler switch 补丁

- `resolveMediaFormat` 方法的 switch 语句加 default 分支，防止新增枚举值导致编译失败

---

## 六、前端改动清单

### 6.1 新增组件

- `AssetInspectorModal.vue`：物料总管弹窗主体

### 6.2 修改组件

- `AssetDetailView.vue`：
  - 封面加 hover 遮罩 + `mdi-image-edit` 图标，点击打开物料总管
  - Hero 操作行新增「物料管理」按钮
- `api/types.ts`：`AssetAttachmentDTO` 新增 `language` 字段
- `api/modules.ts`：
  - `uploadAttachment` 函数新增 `language` 可选参数
  - 新增 `updateAttachment`、`getAttachmentRoles` 函数

### 6.3 复用组件

- `AttachmentSlotPicker.vue`：保留不动，物料总管独立实现，不依赖此组件

---

## 七、二期功能（占坑但不实现）

| 功能 | 占坑方式 | 提示语 |
|------|----------|--------|
| 图片裁切 | 画廊悬浮裁切图标 | "该功能正在疯狂开发中，敬请期待" |
| NFO 预览 | NFO 行的预览眼睛图标 | "该功能正在疯狂开发中，敬请期待" |
| 视频抽帧 | 右键菜单项 | "该功能正在疯狂开发中，敬请期待" |

---

## 八、落地执行顺序

| Step | 内容 | 依赖 |
|------|------|------|
| 1 | 后端：AssetRole 枚举扩展 + AssetFileDbHandler switch 补丁 | 无 |
| 2 | 后端：AssetAttachment 加 language 字段 + DTO 同步 | Step 1 |
| 3 | 后端：Controller 新增 language 参数 + PUT 接口 + roles 接口 | Step 2 |
| 4 | 前端：API 类型与函数同步 | Step 3 |
| 5 | 前端：新建 AssetInspectorModal 基础结构 | Step 4 |
| 6 | 前端：AssetDetailView 集成入口 | Step 5 |
