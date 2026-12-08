/**
 * 元数据缓存设置的未保存草稿。
 *
 * 缓存管理页按页签切换面板，切走会卸载设置面板；草稿放在模块级，
 * 回来时继续用用户填的值，不会被服务端读数覆盖。只在内存中，不落盘。
 */
export type MetadataCacheDraft = { enabled: boolean; hours: string | number }

let draft: MetadataCacheDraft | null = null

export const readMetadataCacheDraft = () => draft

export const writeMetadataCacheDraft = (value: MetadataCacheDraft | null) => { draft = value }
