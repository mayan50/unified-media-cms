<script setup lang="ts">
import {ref} from 'vue'
import {useI18n} from 'vue-i18n'
import {browseStorageNode} from '../../api/endpoints'
import {extractApiError} from '../../utils/apiError'
import type {BrowseEntry} from '../../api/types'
defineOptions({name:'FileDirectoryBranch'})
const props=defineProps<{nodeId:string;path:string;label:string;current:string;depth?:number}>()
const emit=defineEmits<{navigate:[path:string]}>(),{t}=useI18n()
const open=ref(false),loading=ref(false),error=ref(''),children=ref<BrowseEntry[]>([]),loaded=ref(false)
async function expand(){
  open.value=!open.value
  if(!open.value||loaded.value)return
  loading.value=true;error.value=''
  try{children.value=(await browseStorageNode(props.nodeId,props.path)).data.filter(item=>item.is_dir);loaded.value=true}
  catch(e:unknown){error.value=extractApiError(e,t('fileManager.treeFailed')).message}finally{loading.value=false}
}
async function retry(){open.value=false;await expand()}
</script>
<template>
  <div class="directory-branch">
    <div class="directory-row" :style="{paddingLeft:(Math.min(depth??0,5)*12)+'px'}">
      <v-btn :icon="open?'mdi-chevron-down':'mdi-chevron-right'" size="x-small" variant="text" :aria-label="t('fileManager.expand',{name:label})" :aria-expanded="open" :loading="loading" @click="expand"/>
      <button class="directory-name" :class="{active:current===path}" :title="path" @click="emit('navigate',path)"><v-icon size="18">mdi-folder-outline</v-icon><span>{{label}}</span></button>
    </div>
    <template v-if="open">
      <p v-if="error" class="text-error text-caption">{{error}} <v-btn size="x-small" variant="text" @click="retry">{{t('common.retry')}}</v-btn></p>
      <FileDirectoryBranch v-for="child in children" :key="child.path" :node-id="nodeId" :path="child.path" :label="child.name" :current="current" :depth="(depth??0)+1" @navigate="emit('navigate',$event)"/>
    </template>
  </div>
</template>
<style scoped>
.directory-row{display:flex;align-items:center;min-width:0}.directory-name{display:flex;align-items:center;gap:7px;min-width:0;text-align:left;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;padding:8px;border-radius:6px;flex:1}.directory-name.active{color:rgb(var(--v-theme-primary));background:rgba(var(--v-theme-primary),.1)}
.directory-row>.v-btn,.directory-name .v-icon{flex-shrink:0}.directory-name span{min-width:0;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
</style>
