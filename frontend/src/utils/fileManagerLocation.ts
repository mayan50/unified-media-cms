import { isAxiosError } from 'axios'

// Tabs never subscribe to other tabs' updates. Persistent state is only a seed
// for a new tab; the URL and this tab's session always win.
export interface FileManagerLocation {nodeId:string;path:string}
const KEY='umcms.files.location.v1'
const PATHS='umcms.files.paths.v1'
function valid(value:unknown):value is FileManagerLocation {
 return !!value&&typeof value==='object'&&'nodeId' in value&&'path' in value
  &&typeof value.nodeId==='string'&&!!value.nodeId&&typeof value.path==='string'&&!!value.path
  &&!/[\u0000-\u001f\u007f]/.test(value.path)
}
export function readFileManagerLocation():FileManagerLocation|null {
 for(const kind of ['sessionStorage','localStorage'] as const)try{
  const value:unknown=JSON.parse(window[kind].getItem(KEY)??'null')
  if(valid(value))return value
 }catch{/* Optional browser storage must not block browsing. */}
 return null
}
export function lastFileManagerPath(nodeId:string):string {
 try{const paths=JSON.parse(sessionStorage.getItem(PATHS)??'{}');return typeof paths[nodeId]==='string'?paths[nodeId]:'/'}catch{return '/'}
}
export function rememberFileManagerLocation(value:FileManagerLocation):boolean {
 if(!valid(value))return false
 let saved=true
 try{
  sessionStorage.setItem(KEY,JSON.stringify(value))
  const paths=JSON.parse(sessionStorage.getItem(PATHS)??'{}')
  sessionStorage.setItem(PATHS,JSON.stringify({...paths,[value.nodeId]:value.path}))
 }catch{saved=false}
 try{localStorage.setItem(KEY,JSON.stringify(value))}catch{saved=false}
 return saved
}

/**
 * 目录浏览失败是否属于「明确不存在」。
 * 只有浏览接口给出 STORAGE_NOT_FOUND（HTTP 404）时才允许回退根目录；
 * 403/409/429/5xx 可能是权限、限流、网络或服务故障，不能当成目录消失。
 */
export function directoryMissing(failure: unknown): boolean {
  if (!isAxiosError(failure)) return false
  if (failure.response?.status !== 404) return false
  const body = failure.response.data as { code?: unknown } | undefined
  return body?.code === 'STORAGE_NOT_FOUND'
}
