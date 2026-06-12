/**
 * 媒体相关常量 — 与后端枚举/数据库值一一对应。
 *
 * 枚举值定义保留（用于逻辑判断），中文标签/选项改从 DictStore 动态获取。
 * 使用方式：
 * - 逻辑判断：if (role === AssetRole.COVER)
 * - 展示翻译：dictStore.getLabel('AssetRole', role)
 * - 下拉选项：dictStore.getOptions('AssetRole')
 * - 属性判断：dictStore.getItem('AssetRole', role)?.ext?.isMainFile
 */

import { useDictStore } from '@/stores/dict'

// ─── 媒体类型 (Asset.mediaType / Category.mediaType / MediaCategory) ───
export const MediaType = {
  BOOK: 'BOOK',
  COMIC: 'COMIC',
  VIDEO: 'VIDEO',
  MUSIC: 'MUSIC',
  AUDIO: 'AUDIO',
  IMAGE: 'IMAGE',
  DOCUMENT: 'DOCUMENT',
  ARCHIVE: 'ARCHIVE',
  EXECUTABLE: 'EXECUTABLE',
  UNKNOWN: 'UNKNOWN',
} as const

export type MediaTypeValue = typeof MediaType[keyof typeof MediaType]

/** 媒体类型下拉选项 — 从 DictStore 动态获取 */
export function mediaTypeOptions(): string[] {
  return useDictStore().getOptions('MediaCategory').map(i => i.value)
}

/** 媒体大类+全部（含 ALL，供路由筛选使用） */
export function mediaCategoryOptionsWithAll(): string[] {
  return ['ALL', ...mediaTypeOptions()]
}

// ─── 存储节点类型 (StorageNode.providerType / StorageProviderType) ───
export const StorageProviderType = {
  LOCAL: 'LOCAL',
  MINIO: 'MINIO',
  S3: 'S3',
  WEBDAV: 'WEBDAV',
} as const

export type StorageProviderTypeValue = typeof StorageProviderType[keyof typeof StorageProviderType]

/** 存储类型下拉选项 — 从 DictStore 动态获取 */
export function storageProviderTypeOptions(): string[] {
  return useDictStore().getOptions('StorageProviderType').map(i => i.value)
}

// ─── 资产角色 (AssetRole) ───
// 统一使用后端 AssetRole，替代旧 AttachmentRole
export const AssetRole = {
  ORIGINAL_SOURCE: 'ORIGINAL_SOURCE',
  EPUB_CONVERTED: 'EPUB_CONVERTED',
  COVER: 'COVER',
  BACKDROP: 'BACKDROP',
  THUMBNAIL: 'THUMBNAIL',
  LOGO: 'LOGO',
  BANNER: 'BANNER',
  TRAILER: 'TRAILER',
  SUBTITLE: 'SUBTITLE',
  LYRIC: 'LYRIC',
  AUDIO_TRACK: 'AUDIO_TRACK',
  THEME_SONG: 'THEME_SONG',
  NFO_META: 'NFO_META',
  BOOKLET: 'BOOKLET',
  ATTACHMENT: 'ATTACHMENT',
} as const

export type AssetRoleValue = typeof AssetRole[keyof typeof AssetRole]

/** 附件角色（非 mainFile）下拉选项 — 从 DictStore 动态获取并过滤 */
export function attachmentRoleOptions() {
  return useDictStore().getOptions('AssetRole').filter(i => !i.ext?.isMainFile)
}

/** 附件角色下拉选项（含 ALL，供路由筛选使用） */
export function attachmentRoleOptionsWithAll() {
  return ['ALL', ...attachmentRoleOptions().map(i => i.value)]
}

/** 附件角色颜色映射（Vuetify 颜色名 — 纯前端 UI 关注点） */
const attachmentRoleColorMap: Record<string, string> = {
  [AssetRole.COVER]: 'success',
  OTHER: 'warning',
}

export function getAttachmentRoleColor(role: string): string {
  return role === 'ALL' ? 'grey' : attachmentRoleColorMap[role] || attachmentRoleColorMap.OTHER
}

// ─── 向后兼容别名（逐步废弃） ───
/** @deprecated 使用 AssetRole 代替 */
export const AttachmentRole = AssetRole
/** @deprecated 使用 AssetRoleValue 代替 */
export type AttachmentRoleValue = AssetRoleValue

// ─── 源文件处理方式 (PipelineJob.sourceFileAction / SourceFileAction) ───
export const SourceFileAction = {
  NONE: 'NONE',
  COPY: 'COPY',
  MOVE: 'MOVE',
  HARDLINK: 'HARDLINK',
  SYMLINK: 'SYMLINK',
} as const

export type SourceFileActionValue = typeof SourceFileAction[keyof typeof SourceFileAction]

/** 源文件处理方式下拉选项 — 从 DictStore 动态获取 */
export function sourceFileActionOptions() {
  return useDictStore().getOptions('SourceFileAction').map(i => ({
    title: i.label,
    value: i.value,
    desc: i.ext?.desc || '',
  }))
}
