/** Preserve user-defined states, but never show placeholder values as a book badge. */
export function completionStatusLabel(value:string|null|undefined,t:(key:string)=>string):string {
  const status=value?.trim()??''
  const key=status.toLowerCase()
  if(['','unknown','null','undefined','none','n/a'].includes(key))return ''
  if(key==='completed' || key==='hoàn' || key==='hoan')return t('library.completionCompleted')
  if(key==='ongoing')return t('library.completionOngoing')
  return status
}

/** Only known book states get semantic colors; custom values remain neutral. */
export function completionStatusTone(value:string|null|undefined):'completed'|'ongoing'|'neutral' {
  const status=value?.trim().toLowerCase()
  if(status==='completed' || status==='已完结' || status==='完结' || status==='hoàn' || status==='hoan')return 'completed'
  if(status==='ongoing' || status==='连载中' || status==='连载')return 'ongoing'
  return 'neutral'
}
