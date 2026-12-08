import type { FileDetailDTO } from '../../api/types'

const formats = new Set(['EPUB', 'PDF', 'TXT', 'CBZ'])

export function isOnlineReadingFormat(format: string | null): boolean {
  return !!format && formats.has(format)
}

export function preferredReadingFile(files: FileDetailDTO[]): FileDetailDTO | undefined {
  const readable = files.filter(file => isOnlineReadingFormat(file.mediaFormat))
  return readable.find(file => file.publicationPurpose === 'ORIGINAL_SOURCE'
    || (file.mediaDetails as { assetRole?: string } | null)?.assetRole === 'ORIGINAL_SOURCE')
    ?? readable.find(file => file.publicationPurpose === 'BOOK_DOCUMENT')
    ?? readable[0]
}
