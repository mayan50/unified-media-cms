// 三主题 token（决策 6：纸白/护眼/深色）。PDF/CBZ 只改容器与控件，不反转页面像素。
import { READER_THEMES, type ReaderTheme } from './types.ts'

export interface ReaderThemeTokens {
  name: ReaderTheme
  label: string
  bg: string
  surface: string
  text: string
  muted: string
  border: string
  accent: string
  overlay: string
}

export const READER_THEME_TOKENS: Record<ReaderTheme, ReaderThemeTokens> = {
  [READER_THEMES.paper]: {
    name: READER_THEMES.paper,
    label: '纸白',
    bg: '#f5f6f5',
    surface: '#ffffff',
    text: '#181b1a',
    muted: '#616866',
    border: '#dfe3e0',
    accent: '#0f766e',
    overlay: 'rgba(255,255,255,0.94)',
  },
  [READER_THEMES.sepia]: {
    name: READER_THEMES.sepia,
    label: '护眼',
    bg: '#f2e8d5',
    surface: '#fbf3e2',
    text: '#463724',
    muted: '#867255',
    border: '#ddcdb0',
    accent: '#9a6b2f',
    overlay: 'rgba(251,243,226,0.96)',
  },
  [READER_THEMES.dark]: {
    name: READER_THEMES.dark,
    label: '深色',
    bg: '#101214',
    surface: '#171a1e',
    text: '#e6e4de',
    muted: '#8b919c',
    border: '#272c34',
    accent: '#2ec4b6',
    overlay: 'rgba(23,26,30,0.96)',
  },
}

export const THEME_LIST: ReaderThemeTokens[] = [
  READER_THEME_TOKENS.paper,
  READER_THEME_TOKENS.sepia,
  READER_THEME_TOKENS.dark,
]
