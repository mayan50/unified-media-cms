/** Tab-local presentation state only; storage failure must never block a workflow. */
export function readPageViewState(key:string):Record<string,unknown>{
  try{const value:unknown=JSON.parse(sessionStorage.getItem('view:'+key)||'{}');return value&&typeof value==='object'&&!Array.isArray(value)?value as Record<string,unknown>:{}}catch{return {}}
}
export function savePageViewState(key:string,value:Record<string,unknown>){
  try{sessionStorage.setItem('view:'+key,JSON.stringify(value))}catch{/* Private mode or exhausted quota: keep the page usable. */}
}
