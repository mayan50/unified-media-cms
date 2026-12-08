import api from '@/api'
import type { CoverStyleOptions } from '@/api/types'

const cache=new Map<string,Promise<string>>()
const queue:Array<()=>void>=[]
let active=0
function run(){while(active<2&&queue.length){active++;queue.shift()!()}}
export function coverThumbnail(pluginId:string,title:string,author:string,options:CoverStyleOptions):Promise<string>{
 const body={title,author,versionId:'9c8c8bf7-c0e8-448b-9ec7-558f70fa4d80',options}
 const key=JSON.stringify([pluginId,body])
 const existing=cache.get(key)
 if(existing){cache.delete(key);cache.set(key,existing);return existing}
 const task=new Promise<string>((resolve,reject)=>{
  queue.push(()=>{api.post<Blob>(`/plugins/${pluginId}/cover-thumbnail`,body,{responseType:'blob'}).then(response=>new Promise<string>((res,rej)=>{
   const reader=new FileReader();reader.onload=()=>res(reader.result as string);reader.onerror=()=>rej(reader.error);reader.readAsDataURL(response.data)
  })).then(resolve,error=>{cache.delete(key);reject(error)}).finally(()=>{active--;run()})})
 })
 cache.set(key,task);while(cache.size>96)cache.delete(cache.keys().next().value!)
 run();return task
}
