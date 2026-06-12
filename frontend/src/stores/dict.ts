import { defineStore } from 'pinia'
import { ref } from 'vue'
import { getDictionaries } from '@/api/endpoints'

export interface DictItem {
  value: string
  label: string
  ext?: Record<string, any> // 扩展属性：icon, desc, isMainFile, isTerminal, isError, tab 等
}

export const useDictStore = defineStore('dict', () => {
  const dictionaries = ref<Record<string, DictItem[]>>({})
  const loaded = ref(false)

  async function fetchAll() {
    if (loaded.value) return
    try {
      const { data } = await getDictionaries()
      dictionaries.value = data || {}
      loaded.value = true
    } catch (e) {
      if (import.meta.env.DEV) console.error('[DictStore] Failed to load dictionaries', e)
    }
  }

  /** 翻译展示：根据类型和枚举值获取中文标签 */
  function getLabel(type: string, value: string): string {
    const item = dictionaries.value[type]?.find(d => d.value === value)
    return item ? item.label : value
  }

  /** 下拉框选项：根据类型获取 [{value, label, ext}] */
  function getOptions(type: string): DictItem[] {
    return dictionaries.value[type] || []
  }

  /** 获取单个字典项（含 ext） */
  function getItem(type: string, value: string): DictItem | undefined {
    return dictionaries.value[type]?.find(d => d.value === value)
  }

  /** 强制刷新（语言切换时调用） */
  async function refresh() {
    loaded.value = false
    await fetchAll()
  }

  return { dictionaries, loaded, fetchAll, getLabel, getOptions, getItem, refresh }
})
