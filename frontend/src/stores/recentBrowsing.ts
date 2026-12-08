import {defineStore} from 'pinia'
import {onScopeDispose,ref} from 'vue'

type Visit={id:string;openedAt:number}
const KEY='cms.recent-browsing.v1',LIMIT=24
function read():Visit[]{
  try{
    const raw:unknown=JSON.parse(localStorage.getItem(KEY)??'[]')
    if(!Array.isArray(raw))return []
    const found=new Map<string,Visit>()
    for(const value of raw){
      if(!value||typeof value!=='object')continue
      const item=value as Partial<Visit>
      if(typeof item.id!=='string'||!item.id||item.id.length>100||typeof item.openedAt!=='number'||!Number.isSafeInteger(item.openedAt)||item.openedAt<=0||item.openedAt>Date.now()+60000)continue
      if(!found.has(item.id)||found.get(item.id)!.openedAt<item.openedAt)found.set(item.id,{id:item.id,openedAt:item.openedAt})
    }
    return [...found.values()].sort((a,b)=>b.openedAt-a.openedAt).slice(0,LIMIT)
  }catch{return []}
}

/** Only successful detail opens, local to this browser; no titles, text or reading progress. */
export const useRecentBrowsingStore=defineStore('recentBrowsing',()=>{
  const visits=ref<Visit[]>(read())
  function record(id:string){
    if(!id||id.length>100)return
    visits.value=[{id,openedAt:Date.now()},...read().filter(item=>item.id!==id)].slice(0,LIMIT)
    try{localStorage.setItem(KEY,JSON.stringify(visits.value))}catch{/* Browsing must work without storage. */}
  }
  function clear(){visits.value=[];try{localStorage.removeItem(KEY)}catch{/* Non-blocking. */}}
  const sync=(event:StorageEvent)=>{if(event.key===KEY||event.key===null)visits.value=read()}
  window.addEventListener('storage',sync)
  onScopeDispose(()=>window.removeEventListener('storage',sync))
  return {visits,record,clear}
})
