import type { CoverStyleOptions } from '@/api/types'

export const paletteGroups = ['classicColors', 'softColors', 'boldColors'] as const
type Group = typeof paletteGroups[number]
type Palette = CoverStyleOptions['palette']
type Swatch = { group: Group; background: string; text: string; accent: string }
// Saved identifiers are stable; grouping is presentation-only.
export const coverPalettes: Record<Exclude<Palette, 'RANDOM'>, Swatch> = {
  NAVY_COPPER: {group:'classicColors',background:'#182d42',text:'#f4e9d6',accent:'#be8555'},
  GREEN_GOLD: {group:'classicColors',background:'#193d33',text:'#f0e6ce',accent:'#c5a267'},
  BURGUNDY_GOLD: {group:'classicColors',background:'#712e3a',text:'#f3e9d8',accent:'#ad8b51'},
  CLAY_SAND: {group:'classicColors',background:'#ad503f',text:'#fff3df',accent:'#e8d4b2'},
  DUST_BLUE: {group:'softColors',background:'#7795a4',text:'#172d37',accent:'#f4e9db'},
  SAGE_CLAY: {group:'softColors',background:'#a0b09b',text:'#243528',accent:'#c67856'},
  ROSE_CREAM: {group:'softColors',background:'#f1d4dc',text:'#642d48',accent:'#fff5e4'},
  LILAC_PLUM: {group:'softColors',background:'#ded5e8',text:'#493451',accent:'#b68a56'},
  IVORY_RED: {group:'boldColors',background:'#f6f0e5',text:'#242424',accent:'#c74436'},
  MIDNIGHT_BLUE: {group:'boldColors',background:'#111821',text:'#a9b5c1',accent:'#347ff5'},
  INK: {group:'classicColors',background:'#1f2a3d',text:'#f1e8d0',accent:'#f1e8d0'},
  FOREST: {group:'classicColors',background:'#20463b',text:'#f1e8d0',accent:'#f1e8d0'},
  PLUM: {group:'classicColors',background:'#4d2a42',text:'#f1e8d0',accent:'#f1e8d0'},
  TERRACOTTA: {group:'classicColors',background:'#9b412d',text:'#f1e8d0',accent:'#f1e8d0'},
  CHARCOAL: {group:'classicColors',background:'#272a2e',text:'#f1e8d0',accent:'#f1e8d0'},
  WINE: {group:'classicColors',background:'#612435',text:'#f1e8d0',accent:'#f1e8d0'},
  DUSK: {group:'classicColors',background:'#504869',text:'#f1e8d0',accent:'#f1e8d0'},
  SAND: {group:'softColors',background:'#e7dbc0',text:'#3a3025',accent:'#3a3025'},
  PAPER: {group:'softColors',background:'#f3efe5',text:'#3a3025',accent:'#3a3025'},
  MIST: {group:'softColors',background:'#ccdbe5',text:'#3a3025',accent:'#3a3025'},
  CELADON: {group:'softColors',background:'#cfdece',text:'#3a3025',accent:'#3a3025'},
  WARM_GREY: {group:'softColors',background:'#dcd7cf',text:'#3a3025',accent:'#3a3025'},
  CORAL: {group:'softColors',background:'#e99887',text:'#49312b',accent:'#fff0c7'},
  PURPLE_GOLD: {group:'boldColors',background:'#352449',text:'#e8e0f1',accent:'#e2b55e'},
  NAVY_CYAN: {group:'boldColors',background:'#14213d',text:'#b5d8e9',accent:'#3ee0cd'},
  GRAPHITE_YELLOW: {group:'boldColors',background:'#282d31',text:'#f6f3ea',accent:'#f5c842'},
}
export function paletteSwatch(value: Palette): Swatch {
  return coverPalettes[value === 'RANDOM' ? 'INK' : value]
}
export function palettesInGroup(group: Group) {
  return (Object.keys(coverPalettes) as Exclude<Palette, 'RANDOM'>[]).filter(value => coverPalettes[value].group === group)
}
