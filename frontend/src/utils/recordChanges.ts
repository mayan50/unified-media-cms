/** Local invalidation after acknowledged writes; polling is only a fallback. */
const changes=new EventTarget()
export function notifyRecordChange(){changes.dispatchEvent(new Event('changed'))}
export function onRecordChange(listener:()=>void){
  changes.addEventListener('changed',listener)
  return ()=>changes.removeEventListener('changed',listener)
}
