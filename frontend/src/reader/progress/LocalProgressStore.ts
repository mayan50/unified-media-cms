// localStorage 实现；全部 try/catch，存储不可用时降级为内存态，绝不抛到 UI。
import type { SavedLocation } from '../model/types.ts'
import { isSavedLocation, progressStorageKey, type ProgressKey, type ReaderProgressStore } from './ReaderProgressStore.ts'

export class LocalProgressStore implements ReaderProgressStore {
  private readonly memory = new Map<string, SavedLocation>()

  async load(key: ProgressKey): Promise<SavedLocation | null> {
    const storageKey = progressStorageKey(key)
    try {
      const raw = localStorage.getItem(storageKey)
      if (!raw) return this.memory.get(storageKey) ?? null
      const location: unknown = JSON.parse(raw)
      return isSavedLocation(location) ? location : this.memory.get(storageKey) ?? null
    } catch {
      return this.memory.get(storageKey) ?? null
    }
  }

  async save(key: ProgressKey, location: SavedLocation): Promise<void> {
    const storageKey = progressStorageKey(key)
    this.memory.set(storageKey, location)
    try {
      localStorage.setItem(storageKey, JSON.stringify(location))
    } catch {
      // 隐私模式/配额失败：内存态仍可支撑当前会话。
    }
  }

  async clear(key: ProgressKey): Promise<void> {
    const storageKey = progressStorageKey(key)
    this.memory.delete(storageKey)
    try {
      localStorage.removeItem(storageKey)
    } catch {
      // ignore
    }
  }
}
