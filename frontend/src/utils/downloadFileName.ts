/** Server-provided UTF-8 name wins: work metadata may change while a conversion is queued. */
export function downloadFileName(header: unknown, fallback: string): string {
  let name = fallback
  if (typeof header === 'string') {
    const encoded = /filename\*=UTF-8''([^;]+)/i.exec(header)?.[1]
    if (encoded) {
      try { name = decodeURIComponent(encoded.trim()) } catch { /* Use the safe fallback. */ }
    }
  }
  const safe = name.replace(/[\u0000-\u001f\u007f/\\:*?"<>|]/g, '_').trim()
  return safe || 'book.epub'
}
