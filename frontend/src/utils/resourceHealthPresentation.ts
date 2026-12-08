import type {ResourceItem,ResourceRef,ResourceResult,ResourceState} from '@/api/resourceHealth'
const priority:Record<ResourceState,number>={CORRUPT:5,MISSING:4,UNAVAILABLE:3,UNKNOWN:2,AVAILABLE:1}
export const resourceKey=(r:ResourceRef)=>`${r.kind}:${r.resourceId}:${r.versionId??''}`
export const resourceRole=(r:ResourceItem)=>r.kind==='IMAGE'&&r.format==='COVER'?'COVER':r.kind
export const resourcePriority=(r:ResourceItem)=>priority[r.state]??2
export function resourceSummary(items:ResourceItem[]) {
  const groups=new Map<string,{role:string;state:ResourceState;count:number}>()
  for(const item of items){
    const role=resourceRole(item),key=`${role}:${item.state}`,existing=groups.get(key)
    if(existing)existing.count++
    else groups.set(key,{role,state:item.state,count:1})
  }
  return [...groups.values()].sort((a,b)=>(priority[b.state]??2)-(priority[a.state]??2)||a.role.localeCompare(b.role))
}
/** Keep version identity; chunk the explicit selection without broadening it or retrying writes. */
export async function checkResourceBatches(items:ResourceItem[],
  send:(refs:ResourceRef[])=>Promise<ResourceResult[]>,completed:(results:ResourceResult[])=>void) {
  const refs=[...new Map(items.map(item=>[resourceKey(item),item])).values()]
    .map(({assetId,versionId,resourceId,kind})=>({assetId,versionId,resourceId,kind}))
  for(let offset=0;offset<refs.length;offset+=100)completed(await send(refs.slice(offset,offset+100)))
}
