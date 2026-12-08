/**
 * "墨卷 / Folio & Slate" design system palette with customizable accent colors.
 * One palette supplies both Vuetify components and CSS-variable surfaces.
 */
export interface AppPalette {
  dark: boolean
  colors: Record<string, string>
  accentOpacity: number
  shadows: { card: string; float: string; cover: string }
}

export interface AccentPreset {
  id: string
  label: string
  swatch: string
  dark: { primary: string; hover: string; onPrimary: string }
  light: { primary: string; hover: string; onPrimary: string }
}

export const accentPresets = [
  {
    id: 'amber',
    label: '琥珀金',
    swatch: '#e5a00d',
    dark: { primary: '#e5a00d', hover: '#f2b733', onPrimary: '#15120a' },
    light: { primary: '#b45309', hover: '#92400e', onPrimary: '#ffffff' },
  },
  {
    id: 'ocean',
    label: '海蓝',
    swatch: '#3b82f6',
    dark: { primary: '#4f9cf9', hover: '#74b3ff', onPrimary: '#091322' },
    light: { primary: '#2563eb', hover: '#1d4ed8', onPrimary: '#ffffff' },
  },
  {
    id: 'celadon',
    label: '青瓷',
    swatch: '#2ec4b6',
    dark: { primary: '#2ec4b6', hover: '#48d6c8', onPrimary: '#0c1514' },
    light: { primary: '#0f766e', hover: '#0d625b', onPrimary: '#ffffff' },
  },
  {
    id: 'violet',
    label: '紫藤',
    swatch: '#8b5cf6',
    dark: { primary: '#9b7bf7', hover: '#b297fa', onPrimary: '#140f24' },
    light: { primary: '#6d28d9', hover: '#5b21b6', onPrimary: '#ffffff' },
  },
  {
    id: 'crimson',
    label: '绯红',
    swatch: '#f43f5e',
    dark: { primary: '#f45c76', hover: '#f77a90', onPrimary: '#1f0b0f' },
    light: { primary: '#be123c', hover: '#9f1239', onPrimary: '#ffffff' },
  },
  {
    id: 'slate',
    label: '素墨',
    swatch: '#94a3b8',
    dark: { primary: '#94a3b8', hover: '#cbd5e1', onPrimary: '#0f1318' },
    light: { primary: '#334155', hover: '#1e293b', onPrimary: '#ffffff' },
  },
] as const satisfies readonly AccentPreset[]

export type ThemeAccent = typeof accentPresets[number]['id']

export function resolveThemeAccent(value: string | null): ThemeAccent {
  return accentPresets.some(p => p.id === value) ? value as ThemeAccent : 'amber'
}

export function getAccentPreset(id: ThemeAccent): AccentPreset {
  return accentPresets.find(p => p.id === id) ?? accentPresets[0]
}

export const palettes = {
  dark: {
    dark: true,
    colors: {
      background: '#101214',
      surface: '#171a1e',
      'surface-variant': '#1e2329',
      'surface-bright': '#232931',
      'surface-hover': '#222830',
      'surface-active': '#2a313b',
      'legacy-elevated': '#1d2228',
      primary: '#e5a00d',
      'primary-hover': '#f2b733',
      secondary: '#6b7280',
      error: '#e85d75',
      warning: '#d4a259',
      success: '#34c38f',
      info: '#4e9af1',
      arbitration: '#d4a259',
      'on-background': '#eceae4',
      'on-surface': '#eceae4',
      'on-surface-variant': '#949aa4',
      'on-primary': '#15120a',
      'border-color': '#272c34',
      'status-neutral': '#828a96',
      'book-completed': '#34c38f',
      'book-ongoing': '#5aa9e6',
    },
    accentOpacity: 0.14,
    shadows: {
      card: '0 2px 12px rgba(0, 0, 0, 0.34)',
      float: '0 14px 40px rgba(0, 0, 0, 0.52)',
      cover: '0 14px 32px rgba(0, 0, 0, 0.55), 0 2px 6px rgba(0, 0, 0, 0.35)',
    },
  },
  light: {
    dark: false,
    colors: {
      background: '#f5f6f5',
      surface: '#ffffff',
      'surface-variant': '#edf0ef',
      'surface-bright': '#ffffff',
      'surface-hover': '#e8eceb',
      'surface-active': '#dce3e1',
      'legacy-elevated': '#ffffff',
      primary: '#b45309',
      'primary-hover': '#92400e',
      secondary: '#6e7776',
      error: '#d6455d',
      warning: '#b07d2b',
      success: '#1c9c6b',
      info: '#2f78c4',
      arbitration: '#b07d2b',
      'on-background': '#181b1a',
      'on-surface': '#181b1a',
      'on-surface-variant': '#56605e',
      'on-primary': '#ffffff',
      'border-color': '#dce1e0',
      'status-neutral': '#7c8584',
      'book-completed': '#157f57',
      'book-ongoing': '#2366ad',
    },
    accentOpacity: 0.1,
    shadows: {
      card: '0 1px 4px rgba(15, 23, 22, 0.06), 0 4px 14px rgba(15, 23, 22, 0.03)',
      float: '0 12px 34px rgba(15, 23, 22, 0.12)',
      cover: '0 10px 24px rgba(15, 23, 22, 0.16), 0 2px 6px rgba(15, 23, 22, 0.08)',
    },
  },
} satisfies Record<string, AppPalette>

export type ThemeMode = keyof typeof palettes
export function resolveThemeMode(value: string | null): ThemeMode {
  return value && Object.hasOwn(palettes, value) ? value as ThemeMode : 'dark'
}

export function paletteWithAccent(mode: ThemeMode, accent: ThemeAccent): AppPalette {
  const base = palettes[mode]
  const preset = getAccentPreset(accent)[mode]
  return {
    ...base,
    colors: {
      ...base.colors,
      primary: preset.primary,
      'primary-hover': preset.hover,
      'on-primary': preset.onPrimary,
    },
  }
}

export const appThemes = Object.fromEntries(Object.entries(palettes).map(([name, palette]) => [name, {
  dark: palette.dark, colors: { ...palette.colors },
}]))

const legacyRoles = {
  'bg-base': 'background', 'bg-surface': 'surface', 'bg-elevated': 'legacy-elevated',
  'bg-hover': 'surface-hover', 'bg-active': 'surface-active', 'border-color': 'border-color',
  'text-primary': 'on-surface', 'text-secondary': 'on-surface-variant', 'text-muted': 'secondary',
  accent: 'primary', 'accent-hover': 'primary-hover', danger: 'error', success: 'success',
  warning: 'warning', info: 'info', 'status-grey': 'status-neutral', rating: 'warning',
} as const

export function legacyThemeVariables(palette: AppPalette): Record<string, string> {
  const color = palette.colors.primary!
  const rgb = [1, 3, 5].map(offset => parseInt(color.slice(offset, offset + 2), 16)).join(',')
  return {
    ...Object.fromEntries(Object.entries(legacyRoles).map(([name, role]) => [`--${name}`, palette.colors[role]!])),
    '--accent-soft': `rgba(${rgb},${palette.accentOpacity})`,
    '--font-serif': "'Noto Serif SC', 'Songti SC', 'STSong', 'Source Han Serif SC', Georgia, serif",
    '--font-sans': "'Inter', 'PingFang SC', 'Hiragino Sans GB', 'Microsoft YaHei', -apple-system, sans-serif",
    '--font-mono': "'JetBrains Mono', ui-monospace, SFMono-Regular, monospace",
    '--brass': palette.dark ? '#d4a259' : '#b07d2b',
    '--shadow-card': palette.shadows.card, '--shadow-float': palette.shadows.float, '--cover-shadow': palette.shadows.cover,
  }
}
