import { ref } from 'vue'
import { searchKey } from '@/utils/librarySearch'

export const librarySearchQuery = ref<string | null>('')
export const searchFocusRequest = ref(0)

const HISTORY_KEY = 'library:search-history'
const HISTORY_LIMIT = 20

function historyQuery(value: unknown): string {
  const query=typeof value==='string'?value:value&&typeof value==='object'&&!Array.isArray(value)?(value as Record<string,unknown>).query:undefined
  return typeof query==='string'?query.trim():''
}

function readHistory(fallback: string[] = []): string[] {
  try {
    const value: unknown = JSON.parse(localStorage.getItem(HISTORY_KEY) || '[]')
    if (!Array.isArray(value)) return []
    const seen = new Set<string>(), result: string[] = []
    for (const item of value) {
      const query=historyQuery(item),key=searchKey(query)
      if(!key||seen.has(key))continue
      seen.add(key); result.push(query)
      if (result.length === HISTORY_LIMIT) break
    }
    return result
  } catch { return fallback }
}

export const searchHistory = ref<string[]>(readHistory())

function saveHistory(items: string[]) {
  searchHistory.value = items
  try {
    if (items.length) localStorage.setItem(HISTORY_KEY, JSON.stringify(items))
    else localStorage.removeItem(HISTORY_KEY)
  } catch { /* Search and in-memory history still work when storage is unavailable. */ }
}

export function rememberSearch(value: string) {
  const query=value.trim(),key=searchKey(query)
  if(!key)return
  saveHistory([query,...readHistory(searchHistory.value).filter(item=>searchKey(item)!==key)].slice(0,HISTORY_LIMIT))
}

export function removeSearchHistory(query: string) {
  saveHistory(readHistory(searchHistory.value).filter(item => searchKey(item) !== searchKey(query)))
}

export function clearSearchHistory() { saveHistory([]) }

export function refreshSearchHistory(event?: StorageEvent) {
  if (!event) saveHistory(readHistory(searchHistory.value))
  else if(event.key === HISTORY_KEY || event.key === null) searchHistory.value = readHistory(searchHistory.value)
}
