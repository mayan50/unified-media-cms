export const ORGANIZER_PREFERENCES_KEY = 'umcms.organizer.preferences.v1'
export interface RememberedLocation { storage_node_id: string; path: string }
export interface OrganizerPreferences {
  input: RememberedLocation
  paths: Record<'input', Record<string, string>>
  ai: boolean; jjwxc: boolean; douban: boolean
  sources?: Record<string, boolean>
  policyMode: 'inherit' | 'custom'; retries: number; exhausted: 'continue' | 'stop'
}
function location(value: unknown): value is RememberedLocation {
  if (!value || typeof value !== 'object') return false
  const v = value as Record<string, unknown>
  return typeof v.storage_node_id === 'string' && typeof v.path === 'string'
    && !/[\u0000-\u001f\u007f]/.test(v.path)
}
export function readOrganizerPreferences(): OrganizerPreferences | null {
  try {
    const v = JSON.parse(localStorage.getItem(ORGANIZER_PREFERENCES_KEY) ?? 'null')
    if (!v || !location(v.input)
      || !['ai', 'jjwxc', 'douban'].every(key => typeof v[key] === 'boolean')
      || !['inherit', 'custom'].includes(v.policyMode) || !['continue', 'stop'].includes(v.exhausted)
      || !Number.isSafeInteger(v.retries) || v.retries < 0) return null
    const paths: OrganizerPreferences['paths'] = { input: {} }
    const sources: Record<string, boolean> = {}
    if (v.sources && typeof v.sources === 'object' && !Array.isArray(v.sources)) {
      for (const [id, enabled] of Object.entries(v.sources)) {
        if (/^metadata\.[A-Za-z0-9][A-Za-z0-9._-]{0,1023}$/.test(id) && typeof enabled === 'boolean') sources[id] = enabled
      }
    }
    for (const role of ['input'] as const) {
      if (v.paths?.[role] && typeof v.paths[role] === 'object') {
        for (const [id, path] of Object.entries(v.paths[role])) {
          if (location({ storage_node_id: id, path }) && path) Object.defineProperty(paths[role], id, { value: path, enumerable: true, writable: true, configurable: true })
        }
      }
    }
    // Explicit allowlist: never restore arbitrary settings, credentials or execution state.
    return { input: { storage_node_id: v.input.storage_node_id, path: v.input.path },
      paths, ai: v.ai, jjwxc: v.jjwxc,
      douban: v.douban, policyMode: v.policyMode,
      retries: v.retries, exhausted: v.exhausted,
      ...(v.sources ? { sources } : {}) }
  } catch { return null }
}
export function saveOrganizerPreferences(value: OrganizerPreferences): boolean {
  try { localStorage.setItem(ORGANIZER_PREFERENCES_KEY, JSON.stringify(value)); return true }
  catch { return false }
}
