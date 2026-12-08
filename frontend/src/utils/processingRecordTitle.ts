/** Shorten only the familiar generated-name pattern; the saved name remains unchanged. */
export function processingRecordTitle(name:string|null|undefined):string {
  if(!name)return ''
  const organize=/^小说整理 · (\d{4}-\d{2}-\d{2})[ T](\d{2}:\d{2}:\d{2}(?:\.\d{1,9})?)$/.exec(name)
  if(organize&&Number.isFinite(Date.parse(`${organize[1]}T${organize[2]}`)))return '小说整理'
  const match=/^((?:转换 EPUB|更新生成封面|更新文字封面) · .+) · (\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d{1,9})?)$/.exec(name)
  return match&&Number.isFinite(Date.parse(match[2]!))?match[1]!:name
}
