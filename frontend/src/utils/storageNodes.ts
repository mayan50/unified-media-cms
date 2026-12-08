import type { StorageNode } from '../api/types'

type StorageNodeOrType =
  | string
  | Partial<Pick<StorageNode, 'providerType' | 'providerIcon' | 'providerLabel' | 'cloudStorage'>>
  | null
  | undefined

/**
 * 存储连接类型展示与图标（优先消费后端 StorageProviderDefinition 元数据，避免前端硬编码枚举）。
 */
export function storageProviderIcon(nodeOrType?: StorageNodeOrType): string {
  if (nodeOrType && typeof nodeOrType === 'object' && nodeOrType.providerIcon) {
    return nodeOrType.providerIcon
  }
  const providerType = typeof nodeOrType === 'string' ? nodeOrType : nodeOrType?.providerType
  switch ((providerType || '').toUpperCase()) {
    case 'LOCAL':
      return 'mdi-harddisk'
    case 'WEBDAV':
      return 'mdi-server-network'
    case 'S3':
    case 'MINIO':
      return 'mdi-bucket-outline'
    case 'QUARK':
      return 'mdi-cloud-sync-outline'
    case 'CLOUD115':
    default:
      return 'mdi-cloud-outline'
  }
}

export function storageProviderLabel(
  nodeOrType?: StorageNodeOrType,
  t?: (key: string) => string,
): string {
  const providerType = typeof nodeOrType === 'string' ? nodeOrType : nodeOrType?.providerType
  const backendLabel = nodeOrType && typeof nodeOrType === 'object' ? nodeOrType.providerLabel : null
  const code = (providerType || '').toUpperCase()
  const keyMap: Record<string, string> = {
    LOCAL: 'storage.typeLocal',
    CLOUD115: 'storage.typeCloud115',
    QUARK: 'storage.typeQuark',
    WEBDAV: 'storage.typeWebdav',
    S3: 'storage.typeS3',
    MINIO: 'storage.typeS3',
  }
  const fallbackMap: Record<string, string> = {
    LOCAL: '本地存储',
    CLOUD115: '115 云盘',
    QUARK: '夸克网盘',
    WEBDAV: 'WebDAV',
    S3: '对象存储',
    MINIO: '对象存储',
  }
  const key = keyMap[code]
  if (key && t) {
    const translated = t(key)
    if (translated && translated !== key) return translated
  }
  return backendLabel || fallbackMap[code] || code || '—'
}

export function isCloudProvider(providerType?: string | null): boolean {
  const code = (providerType || '').toUpperCase()
  return !!code && code !== 'LOCAL' && code !== 'WEBDAV'
}

/** 优先使用后端 SPI 声明的 cloudStorage 能力位；老数据或仅传类型时回退到 isCloudProvider。 */
export function isCloudStorageNode(
  node?: Partial<Pick<StorageNode, 'providerType' | 'cloudStorage'>> | null,
): boolean {
  if (!node) return false
  if (typeof node.cloudStorage === 'boolean') return node.cloudStorage
  return isCloudProvider(node.providerType)
}

export function storageNodeAvailability(
  node?: Partial<Pick<StorageNode, 'isReadonly' | 'isMaintaining'>> | null,
  t?: (key: string) => string,
): { text: string; color: 'warning' | 'error' } | null {
  if (!node) return null
  if (node.isMaintaining) {
    return {
      text: t ? t('storage.maintaining') : '维护中',
      color: 'error',
    }
  }
  if (node.isReadonly) {
    return {
      text: t ? t('storage.readonly') : '只读',
      color: 'warning',
    }
  }
  return null
}
