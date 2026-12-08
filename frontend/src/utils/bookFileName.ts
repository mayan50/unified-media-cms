/** Generated storage names stay internal; original/user filenames are preserved. */
export function bookFileName(title: string | null | undefined, fileName: string, purpose?: string | null): string {
  if (purpose !== 'CONVERSION' || !/^book\.[a-z0-9]+$/i.test(fileName) || !title?.trim()) return fileName
  const safe = title.trim().replace(/[<>:"/\\|?*\u0000-\u001f\u007f]/g, '_').replace(/[. ]+$/g, '').slice(0, 120)
  return safe ? `${safe}.${fileName.split('.').pop()!.toLowerCase()}` : fileName
}
