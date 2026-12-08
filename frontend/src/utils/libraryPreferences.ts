export const libraryFields=['author','words','category','status'] as const
export const librarySorts=['default','title','author','words'] as const
export type LibraryPreferences={view:'poster'|'list';size:'small'|'medium'|'large';fields:Record<typeof libraryFields[number],boolean>}
export const libraryPreferencesKey='library-display-v1'
export function libraryPreferences(value:unknown):LibraryPreferences{
  const input=value&&typeof value==='object'?value as Record<string,unknown>:{}
  const fields=input.fields&&typeof input.fields==='object'?input.fields as Record<string,unknown>:{}
  return {view:input.view==='list'?'list':'poster',size:input.size==='small'||input.size==='large'?input.size:'medium',fields:Object.fromEntries(libraryFields.map(key=>[key,typeof fields[key]==='boolean'?fields[key]:true])) as LibraryPreferences['fields']}
}

/** 卡片/列表显示偏好：按浏览范围独立保存（库ID前缀 `lib:`、设置资源库管理页 `admin`）。
 * 仅在用户显式切换视图时写入；URL 显式定位参数只影响本次上下文，不改写这里。 */
export const rlViewPreferencesKey='rl-view-prefs-v1'
export type RlViewPreferences=Record<string,'card'|'list'>
export function loadRlViewPreferences():RlViewPreferences{
  try{const raw=localStorage.getItem(rlViewPreferencesKey);const v=raw?JSON.parse(raw):null
    return v&&typeof v==='object'?v as RlViewPreferences:{}}catch{return{}}
}
export function getRlViewPreference(scope:string):'card'|'list'{return loadRlViewPreferences()[scope]==='list'?'list':'card'}
export function setRlViewPreference(scope:string,view:'card'|'list'):void{
  try{const prefs=loadRlViewPreferences();if(prefs[scope]===view)return
    prefs[scope]=view;localStorage.setItem(rlViewPreferencesKey,JSON.stringify(prefs))}catch{/* 偏好不可写时静默降级为默认卡片 */}
}
