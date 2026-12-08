/**
 * LIBRARY-01 第六轮 UX 整改：资源库枚举值的人读标签集中映射。
 * 内部枚举字符串（BOOK/LONG_TERM/SYNCED…）只留在 API 契约里，
 * 界面统一经这里取中文文案，避免原始技术词直接出现在用户页面。
 */
type Translate = (key: string) => string

const MEDIA_TYPE_KEYS: Record<string, string> = {
  BOOK: 'resourceLibraries.mediaTypeBook',
  COMIC: 'resourceLibraries.mediaTypeComic',
  VIDEO: 'resourceLibraries.mediaTypeVideo',
  MUSIC: 'resourceLibraries.mediaTypeMusic',
  AUDIO: 'resourceLibraries.mediaTypeAudio',
  IMAGE: 'resourceLibraries.mediaTypeImage',
}
const ORG_KEYS: Record<string, string> = {
  CHAPTERS: 'resourceLibraries.orgCHAPTERS',
  PARTS: 'resourceLibraries.orgPARTS',
  VOLUMES: 'resourceLibraries.orgVOLUMES',
  OMNIBUS: 'resourceLibraries.orgOMNIBUS',
  SINGLE: 'resourceLibraries.orgSINGLE',
}
const GROUP_STATUS_KEYS: Record<string, string> = {
  ACTIVE: 'resourceLibraries.groupStatusACTIVE',
  PARTIAL: 'resourceLibraries.groupStatusPARTIAL',
}
const SYNC_KEYS: Record<string, string> = {
  SYNCED: 'resourceLibraries.syncSYNCED',
  PENDING_SYNC: 'resourceLibraries.syncPENDING',
  SYNC_FAILED: 'resourceLibraries.syncFAILED',
  CONFLICT: 'resourceLibraries.syncCONFLICT',
}
const SCAN_STATUS_KEYS: Record<string, string> = {
  PENDING: 'resourceLibraries.scanPENDING',
  RUNNING: 'resourceLibraries.scanRUNNING',
  SUCCESS: 'resourceLibraries.scanSUCCESS',
  PARTIAL: 'resourceLibraries.scanPARTIAL',
  FAILED: 'resourceLibraries.scanFAILED',
  CANCELLED: 'resourceLibraries.scanCANCELLED',
}
const ITEM_STATE_KEYS: Record<string, string> = {
  PENDING: 'resourceLibraries.itemPENDING',
  PROCESSED: 'resourceLibraries.itemPROCESSED',
  SKIPPED_UNCHANGED: 'resourceLibraries.itemSKIPPED',
  FAILED: 'resourceLibraries.itemFAILED',
  CANCELLED: 'resourceLibraries.itemCANCELLED',
}
const INGEST_KEYS: Record<string, string> = {
  IN_PLACE: 'resourceLibraries.ingestIN_PLACE',
  COPY: 'resourceLibraries.ingestCOPY',
  MOVE: 'resourceLibraries.ingestMOVE',
  RESTORE: 'resourceLibraries.ingestRESTORE',
}
const TRIGGER_KEYS: Record<string, string> = {
  MANUAL: 'resourceLibraries.triggerMANUAL',
  RESCAN: 'resourceLibraries.triggerRESCAN',
  RESTORE: 'resourceLibraries.triggerRESTORE',
}

function translateOrValue(t: Translate, map: Record<string, string>, value: string): string {
  const key = map[value]
  if (!key) return value
  const translated = t(key)
  // i18n 缺键时 vue-i18n 会回显键路径，此时原样展示枚举值而不是泄露键名。
  return translated === key ? value : translated
}

export const mediaTypeLabel = (t: Translate, value: string) => translateOrValue(t, MEDIA_TYPE_KEYS, value)
export const organizationModeLabel = (t: Translate, value: string) => translateOrValue(t, ORG_KEYS, value)
export const groupStatusLabel = (t: Translate, value: string) => translateOrValue(t, GROUP_STATUS_KEYS, value)
export const syncStateLabel = (t: Translate, value: string) => translateOrValue(t, SYNC_KEYS, value)
export const scanStatusLabel = (t: Translate, value: string) => translateOrValue(t, SCAN_STATUS_KEYS, value)
export const itemStateLabel = (t: Translate, value: string) => translateOrValue(t, ITEM_STATE_KEYS, value)
export const ingestModeLabel = (t: Translate, value: string) => translateOrValue(t, INGEST_KEYS, value)
export const triggerKindLabel = (t: Translate, value: string) => translateOrValue(t, TRIGGER_KEYS, value)

export const policyName = (t: Translate, retention: string) =>
  retention === 'CACHE_ONLY'
    ? t('resourceLibraries.policyNameCacheOnly')
    : t('resourceLibraries.policyNameLongTerm')

const ROLE_KEYS: Record<string, string> = {
  SOURCE: 'resourceLibraries.roleSource',
  TARGET: 'resourceLibraries.roleTarget',
  MEDIA_FORMAL: 'resourceLibraries.roleMediaFormal',
}
export const directoryRoleLabel = (t: Translate, role: string) => translateOrValue(t, ROLE_KEYS, role)

export const MEDIA_TYPE_VALUES = ['BOOK', 'COMIC', 'VIDEO', 'MUSIC', 'AUDIO', 'IMAGE']
