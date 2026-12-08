import type { FileDetailDTO } from '@/api/types'
import { isOnlineReadingFormat } from '@/reader/model/readingFiles'

/** 文件格式图标（详情页与版本面板共用）。 */
export function fileFormatIcon(fmt: string | null): string {
  if (!fmt) return 'mdi-file-question'
  const m: Record<string, string> = {
    EPUB: 'mdi-book-open-blank-variant',
    PDF: 'mdi-file-document-outline',
    TXT: 'mdi-text-box-outline',
    MOBI: 'mdi-book-open-variant',
    AZW3: 'mdi-book-open-variant',
    CBZ: 'mdi-image-multiple',
    CBR: 'mdi-image-multiple',
    MP4: 'mdi-filmstrip',
    MKV: 'mdi-filmstrip',
    MP3: 'mdi-music-note',
    FLAC: 'mdi-music-note',
    JPG: 'mdi-image',
    PNG: 'mdi-image',
  }
  return m[fmt] || 'mdi-file-document-outline'
}

/** 通过 VFS proxy 构造下载地址；节点或路径缺失时返回空串（如实显示不可直接下载）。 */
export function fileDownloadUrl(f: FileDetailDTO): string {
  const node = f.storageNode
  if (!node || !f.remotePath) return ''
  const schemeMap: Record<string, string> = { local: 'local', minio: 'minio', s3: 's3', webdav: 'webdav' }
  const scheme = schemeMap[node.providerType.toLowerCase()] || node.providerType.toLowerCase()
  return `/api/vfs/proxy?uri=${encodeURIComponent(`${scheme}://${node.id}/${f.remotePath}`)}`
}

/** 提取来源节点名；文件就在当前存储节点时不重复显示。 */
export function fileSourceLabel(f: FileDetailDTO): string {
  const details = f.mediaDetails as Record<string, unknown> | undefined
  if (!details) return ''
  const sourceNodeName = details.sourceNodeName as string | undefined
  if (sourceNodeName) {
    if (f.storageNode?.name && sourceNodeName === f.storageNode.name) return ''
    return sourceNodeName
  }
  const src = details.source as string | undefined
  if (!src) return ''
  const m = src.match(/^(\w+):\/\//)
  if (!m) return ''
  const providerMap: Record<string, string> = { webdav: 'WebDAV', local: 'Local', minio: 'MinIO', s3: 'S3' }
  if (m[1].toLowerCase() === 'sandbox') return ''
  const provider = providerMap[m[1].toLowerCase()] || m[1].toUpperCase()
  if (f.storageNode?.providerType && provider.toUpperCase() === f.storageNode.providerType.toUpperCase()) return ''
  return provider
}

/** 在线阅读只放行阅读器已适配的格式，且要有可下载地址。 */
export function canReadFileOnline(f: FileDetailDTO): boolean {
  return isOnlineReadingFormat(f.mediaFormat) && !!fileDownloadUrl(f)
}
