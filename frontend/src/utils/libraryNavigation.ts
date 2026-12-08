import type {LocationQuery} from 'vue-router'

/** Content-type navigation changes only scope; sorting and filters remain the user's. */
export function libraryLink(route:{path:string;query:LocationQuery},type?:string){
  const query:LocationQuery=route.path==='/'?{...route.query}:{}
  delete query.type
  delete query.page
  if(type)query.type=type
  return {path:'/',query}
}

/** 记住书架视口与本次打开的书卡：返回时既回滚动位置，也让键盘焦点落回原卡片。 */
export function rememberLibraryScroll(fullPath:string,focusId?:string){
  try{sessionStorage.setItem(`library-scroll:${fullPath}`,JSON.stringify({scroll:window.scrollY,focus:focusId??null}))}catch{/* Optional viewport memory. */}
}

interface LibraryEntry { scroll: number; focus: string | null }

export function takeLibraryEntry(fullPath: string): LibraryEntry | null {
  try {
    const key = `library-scroll:${fullPath}`
    const raw = sessionStorage.getItem(key)
    if (!raw) return null
    sessionStorage.removeItem(key)
    const value = JSON.parse(raw) as Partial<LibraryEntry> | null
    return typeof value?.scroll === 'number'
      ? { scroll: value.scroll, focus: typeof value.focus === 'string' ? value.focus : null }
      : null
  } catch {
    return null
  }
}
