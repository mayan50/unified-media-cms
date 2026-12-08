<script setup lang="ts">
import { computed, ref, useId, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import type { CoverStyleOptions } from '@/api/types'
import CoverThumbnail from './CoverThumbnail.vue'
import CoverChoiceRow from './CoverChoiceRow.vue'
import CoverBackgroundPicker from './CoverBackgroundPicker.vue'
import { paletteGroups, paletteSwatch, palettesInGroup } from './coverPalettes'
import { layerChoices, displayedLayers, selectLayer, type Layer, type LayerChoice } from './coverLayers'
const props=defineProps<{modelValue:CoverStyleOptions;disabled?:boolean;pluginId?:string;previewTitle?:string;previewAuthor?:string}>()
const emit=defineEmits<{'update:modelValue':[value:CoverStyleOptions]}>()
const {t}=useI18n(),id=useId()
const selection=computed(()=>displayedLayers(props.modelValue))
const decorationLayers=['composition','decoration'] as const
const layerLabel=(layer:Layer)=>t('coverStyle.'+(layer==='composition'?'shapes':layer==='decoration'?'accents':'layout'))
const layoutLabel=(value:string)=>t('coverStyle.'+(['TITLE_LEFT','TITLE_RIGHT','COLUMNS','VERTICAL_RIGHT','VERTICAL_LEFT'].includes(value)?value:'textLayouts.'+value))
function choose(layer:Layer,value:string){emit('update:modelValue',selectLayer(props.modelValue,layer,value as LayerChoice))}
const paletteGroup=ref(paletteSwatch(props.modelValue.palette).group)
watch(()=>props.modelValue.palette,value=>{if(value!=='RANDOM')paletteGroup.value=paletteSwatch(value).group})
const palettes=computed(()=>palettesInGroup(paletteGroup.value))
const fontGroups=[{label:'chineseFonts',fonts:['SANS','SERIF','WENKAI','MASHAN','XIAOWEI','HUANGYOU','SMILEY','KUAILE','MAIYUAN','YOZAI']},{label:'latinFonts',fonts:['BUBBLES','GLITCH','PIXEL','BUNGEE']}] as const
function fontChange(key:'titleFont'|'authorFont',event:Event){const value=(event.target as HTMLSelectElement).value;emit('update:modelValue',{...selectLayer(props.modelValue,'layout',selection.value.layout),[key]:value==='FOLLOW'?null:value})}
// Each catalogue illustrates only its own layer. Selection updates the composite preview,
// not every thumbnail; the real renderer still determines all text geometry.
function candidate(layer:Layer,choice:string):CoverStyleOptions{return {
 layout:'MINIMAL',palette:'INK',composition:'PLAIN',decoration:'NONE',
 titleFont:'SANS',authorFont:'SANS',[layer]:choice,
}}
</script>
<template>
 <div class="cover-style-fields">
  <fieldset class="template-picker" :disabled="disabled" data-testid="cover-palette-section">

   <div class="group-tabs">
    <button v-for="group in paletteGroups" :key="group" type="button" :aria-pressed="paletteGroup===group" @click="paletteGroup=group">{{t('coverStyle.'+group)}}</button>
   </div>
   <CoverChoiceRow :choices="palettes" :value="modelValue.palette" :title="t('coverStyle.palette')" :selected-label="t('coverStyle.'+modelValue.palette)" :disabled="disabled" @random="emit('update:modelValue',{...props.modelValue,palette:'RANDOM'})">
    <template #default="{choice:palette}"><label class="template-card palette-card" :class="{selected:modelValue.palette===palette}">
     <input type="radio" :name="id+'-palette'" :checked="modelValue.palette===palette" :aria-label="t('coverStyle.palette')+' · '+t('coverStyle.'+palette)" @change="emit('update:modelValue',{...props.modelValue,palette:palette as CoverStyleOptions['palette']})">
     <span class="color-swatch" :style="{background:paletteSwatch(palette as CoverStyleOptions['palette']).background,color:paletteSwatch(palette as CoverStyleOptions['palette']).text}" aria-hidden="true">Aa<span class="color-strips"><i :style="{background:paletteSwatch(palette as CoverStyleOptions['palette']).text}"></i><i :style="{background:paletteSwatch(palette as CoverStyleOptions['palette']).accent}"></i></span></span>
     <span class="template-name">{{t('coverStyle.'+palette)}}</span>
    </label>
    </template>
   </CoverChoiceRow>
  </fieldset>
  <fieldset class="template-picker" :disabled="disabled" data-testid="cover-layout-section">

   <CoverChoiceRow :choices="layerChoices.layout" :value="selection.layout" :title="t('coverStyle.layout')" :selected-label="selection.layout==='RANDOM'?t('coverStyle.RANDOM'):layoutLabel(selection.layout)" :disabled="disabled" @random="choose('layout','RANDOM')">
    <template #default="{choice}"><label class="template-card" :class="{selected:selection.layout===choice}">
     <input type="radio" :name="id+'-layout'" :checked="selection.layout===choice" :aria-label="layoutLabel(choice)" @change="choose('layout',choice)">
     <CoverThumbnail :plugin-id="pluginId||'text-cover'" :title="previewTitle??t('coverStyle.exampleTitle')" :author="previewAuthor??t('coverStyle.exampleAuthor')" :options="candidate('layout',choice)"/>
     <span class="template-name">{{layoutLabel(choice)}}</span>
    </label>
    </template>
   </CoverChoiceRow>
   <div class="font-row">
    <label>{{t('coverStyle.titleFont')}}<select :value="modelValue.titleFont??'AUTO'" :disabled="disabled" @change="fontChange('titleFont',$event)"><option value="AUTO">{{t('coverStyle.AUTO')}}</option><optgroup v-for="group in fontGroups" :key="group.label" :label="t('coverStyle.'+group.label)"><option v-for="font in group.fonts" :key="font" :value="font">{{t('coverStyle.'+font)}}</option></optgroup></select></label>
    <label>{{t('coverStyle.authorFont')}}<select :value="modelValue.authorFont??'FOLLOW'" :disabled="disabled" @change="fontChange('authorFont',$event)"><option value="FOLLOW">{{t('coverStyle.FOLLOW')}}</option><option value="AUTO">{{t('coverStyle.AUTO')}}</option><optgroup v-for="group in fontGroups" :key="group.label" :label="t('coverStyle.'+group.label)"><option v-for="font in group.fonts" :key="font" :value="font">{{t('coverStyle.'+font)}}</option></optgroup></select></label>
   </div>
  </fieldset>
  <fieldset class="template-picker" :disabled="disabled" data-testid="cover-decoration-section">
   <legend>{{t('coverStyle.decoration')}}</legend>

   <div v-for="layer in decorationLayers" :key="layer" class="decoration-layer">

    <CoverChoiceRow class="ornament-grid" :choices="layerChoices[layer]" :value="selection[layer]??(layer==='composition'?'PLAIN':'NONE')" :title="layerLabel(layer)" :selected-label="t('coverStyle.'+selection[layer])" :disabled="disabled" @random="choose(layer,'RANDOM')">
     <template #default="{choice}"><label class="template-card" :class="{selected:selection[layer]===choice}">
      <input type="radio" :name="id+'-'+layer" :checked="selection[layer]===choice" :aria-label="layerLabel(layer)+' · '+t('coverStyle.'+choice)" @change="choose(layer,choice)">
      <CoverThumbnail :plugin-id="pluginId||'text-cover'" :title="previewTitle??t('coverStyle.exampleTitle')" :author="previewAuthor??t('coverStyle.exampleAuthor')" :options="candidate(layer,choice)"/>
      <span class="template-name">{{t('coverStyle.'+choice)}}</span>
     </label>
     </template>
    </CoverChoiceRow>
   </div>
   <CoverBackgroundPicker :model-value="modelValue.backgroundId" :disabled="disabled" @update:model-value="value=>emit('update:modelValue',{...props.modelValue,backgroundId:value})"/>
  </fieldset>

 </div>
</template>
<style scoped>
.cover-style-fields { display:grid; gap:12px; padding-top:6px; margin-bottom:16px; }
.template-picker { border:0; padding:0; min-width:0; }
.template-picker legend { margin-bottom:6px; font-size:.875rem; font-weight:600; }
.template-picker + .template-picker { border-top:1px solid rgba(var(--v-theme-on-surface),.12);padding-top:12px; }
.decoration-hint { font-size:.8rem;opacity:.7;margin-bottom:16px; }
.decoration-layer { margin-bottom:10px; }
.decoration-layer h4 { font-size:.8rem;font-weight:500;margin-bottom:10px; }
.color-swatch { display:block; border-radius:5px; padding:8px; font-family:serif; font-size:22px; }
.color-strips { display:flex; height:7px; margin:5px -8px -8px; overflow:hidden; border-radius:0 0 5px 5px; }
.color-strips i:first-child { width:50%; }.color-strips i:last-child { flex:1; }
.random-option { font-size:.85rem; display:flex; align-items:center; gap:8px; margin-top:14px; }
.legacy-hint { font-size:.75rem; opacity:.65; margin-top:10px; }
@media(max-width:420px) { .template-grid,.palette-grid { grid-template-columns:repeat(2,minmax(0,1fr)); } }
.font-row{display:flex;gap:12px;margin-top:8px;flex-wrap:wrap}.font-row label{display:flex;align-items:center;gap:6px;font-size:.75rem;flex:1;white-space:nowrap}.font-row select{min-width:0;flex:1;padding:6px;border:1px solid rgba(var(--v-theme-on-surface),.2);border-radius:6px;color:inherit;background:rgb(var(--v-theme-surface))}

.group-tabs{display:flex;flex-wrap:wrap;gap:6px;margin-bottom:6px}
.group-tabs button{padding:5px 10px;border-radius:7px;font-size:.75rem;background:rgba(var(--v-theme-on-surface),.05)}
.group-tabs button[aria-pressed=true]{color:rgb(var(--v-theme-primary));background:rgba(var(--v-theme-primary),.12)}
.template-card{position:relative;padding:5px;border:1px solid rgba(var(--v-theme-on-surface),.15);border-radius:10px;cursor:pointer;text-align:center;min-width:0}
.template-card.selected{border-color:rgb(var(--v-theme-primary));background:rgba(var(--v-theme-primary),.09)}
.template-card:focus-within{outline:2px solid rgb(var(--v-theme-primary));outline-offset:2px}
.template-card input{position:absolute;inset:0;opacity:0;width:100%;height:100%;cursor:inherit;z-index:2}
.template-picker:disabled .template-card{opacity:.55;cursor:default}
.template-name{display:block;font-size:.7rem;margin-top:4px;white-space:nowrap}
</style>
