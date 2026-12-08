import type { CoverStyleOptions } from '@/api/types'

export const layers = ['layout', 'composition', 'decoration'] as const
export type Layer = typeof layers[number]
export const layerChoices = {
  layout: ['CLASSIC', 'MINIMAL', 'TOP_CENTER', 'EDITORIAL', 'VERTICAL', 'STACKED', 'PICTURE', 'FRAME', 'SPLIT', 'GEOMETRIC', 'BOOKMARK', 'LABEL', 'TITLE_LEFT', 'TITLE_RIGHT', 'COLUMNS', 'VERTICAL_RIGHT', 'VERTICAL_LEFT'],
  composition: ['PLAIN', 'SPLIT', 'SIDE', 'DIAGONAL', 'CIRCLES', 'ARCH', 'WINDOW', 'HORIZON', 'QUIET_CIRCLES', 'WAVES', 'ORBIT', 'STEPS', 'DIAMOND', 'GRID'],
  decoration: ['NONE', 'FRAME', 'RULES', 'BOOKMARK', 'CORNERS', 'DOTS', 'SINGLE', 'ROUNDED', 'BROKEN', 'ORNAMENT', 'SEAL'],
} as const
export type LayerChoice = typeof layerChoices[Layer][number] | 'RANDOM'
type Layers = Required<Pick<CoverStyleOptions, Layer>>
const legacy: Record<CoverStyleOptions['layout'], Layers> = {
  CLASSIC: {layout:'CLASSIC',composition:'PLAIN',decoration:'RULES'},
  MINIMAL: {layout:'MINIMAL',composition:'PLAIN',decoration:'NONE'},
  TOP_CENTER: {layout:'TOP_CENTER',composition:'PLAIN',decoration:'NONE'},
  EDITORIAL: {layout:'EDITORIAL',composition:'PLAIN',decoration:'RULES'},
  FRAME: {layout:'FRAME',composition:'PLAIN',decoration:'FRAME'},
  SPLIT: {layout:'SPLIT',composition:'SPLIT',decoration:'NONE'},
  GEOMETRIC: {layout:'GEOMETRIC',composition:'CIRCLES',decoration:'NONE'},
  VERTICAL: {layout:'VERTICAL',composition:'PLAIN',decoration:'RULES'},
  BOOKMARK: {layout:'BOOKMARK',composition:'SIDE',decoration:'BOOKMARK'},
  LABEL: {layout:'LABEL',composition:'WINDOW',decoration:'NONE'},
  STACKED: {layout:'STACKED',composition:'PLAIN',decoration:'RULES'},
  PICTURE: {layout:'PICTURE',composition:'PLAIN',decoration:'NONE'},
  TITLE_LEFT:{layout:'TITLE_LEFT',composition:'PLAIN',decoration:'NONE'},
  TITLE_RIGHT:{layout:'TITLE_RIGHT',composition:'PLAIN',decoration:'NONE'},
  COLUMNS:{layout:'COLUMNS',composition:'PLAIN',decoration:'NONE'},
  VERTICAL_RIGHT:{layout:'VERTICAL_RIGHT',composition:'PLAIN',decoration:'NONE'},
  VERTICAL_LEFT:{layout:'VERTICAL_LEFT',composition:'PLAIN',decoration:'NONE'},
  RANDOM: {layout:'RANDOM',composition:'RANDOM',decoration:'RANDOM'},
}
// Opening/browsing never rewrites a historical recipe. Normalize only on an explicit layer choice.
export function displayedLayers(value: CoverStyleOptions): Layers {
  if(value.composition || value.decoration) return {layout:value.layout,composition:value.composition??'PLAIN',decoration:value.decoration??'NONE'}
  return legacy[value.layout]
}
export function selectLayer(value: CoverStyleOptions, layer: Layer, choice: LayerChoice): CoverStyleOptions {
  return {...value,...displayedLayers(value),[layer]:choice}
}

