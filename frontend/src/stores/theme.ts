import { defineStore } from 'pinia'
import { ref, watch } from 'vue'
import {
  paletteWithAccent,
  legacyThemeVariables,
  resolveThemeMode,
  resolveThemeAccent,
  accentPresets,
  type ThemeMode,
  type ThemeAccent,
} from '../theme/palettes'

export type { ThemeMode, ThemeAccent } from '../theme/palettes'
export { accentPresets } from '../theme/palettes'
export const materials = ['classic', 'frosted', 'liquid'] as const
export type ThemeMaterial = typeof materials[number]

export const useThemeStore = defineStore('theme', () => {
  const mode = ref<ThemeMode>(resolveThemeMode(localStorage.getItem('theme')))
  const savedMaterial = localStorage.getItem('theme-material')
  const material = ref<ThemeMaterial>(
    materials.includes(savedMaterial as ThemeMaterial) ? savedMaterial as ThemeMaterial : 'classic',
  )
  const accent = ref<ThemeAccent>(resolveThemeAccent(localStorage.getItem('theme-accent')))

  function toggle() {
    mode.value = mode.value === 'dark' ? 'light' : 'dark'
  }

  function apply() {
    document.documentElement.setAttribute('data-theme', mode.value)
    document.documentElement.setAttribute('data-material', material.value)
    document.documentElement.setAttribute('data-accent', accent.value)
    const activePalette = paletteWithAccent(mode.value, accent.value)
    for (const [name, value] of Object.entries(legacyThemeVariables(activePalette))) {
      document.documentElement.style.setProperty(name, value)
    }
    localStorage.setItem('theme', mode.value)
    localStorage.setItem('theme-material', material.value)
    localStorage.setItem('theme-accent', accent.value)
  }

  apply()
  watch([mode, material, accent], apply)

  return { mode, material, accent, toggle }
})
