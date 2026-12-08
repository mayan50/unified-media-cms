<script setup lang="ts">
import {computed,ref,watch,onMounted,onBeforeUnmount} from 'vue'
import {useRoute,useRouter} from 'vue-router'
import {useI18n} from 'vue-i18n'
import {listMaintenance,requestMaintenance,previewWorkDeletion,deleteMaintenanceWorks,type MaintenanceWork,type DeletionTarget} from '@/api/workMaintenance'
import {extractApiError} from '@/utils/apiError'
import {usePageReturn} from '@/composables/usePageReturn'
const route=useRoute(),router=useRouter(),{t}=useI18n()
const {returnToSource}=usePageReturn('/workshop/files')
const rows=ref<MaintenanceWork[]>([]),total=ref(0),pending=ref(0),unconfirmed=ref(0),libraryIssues=ref(0),libraryUnconfirmed=ref(0),libraryCleanup=ref(0)
const selected=ref<string[]>([]),search=ref(''),loading=ref(false),busy=ref(false)
const error=ref(''),notice=ref(''),confirmation=ref(false),cleanupOnly=ref(false)
const targets=ref<DeletionTarget[]>([]),completed=ref(0)
const deletionFailures=ref<{assetId:string;title:string;message:string}[]>([])
const page=computed(()=>Math.max(1,Number(route.query.page)||1))
const size=computed(()=>[20,50,100].includes(Number(route.query.size))?Number(route.query.size):20)
const pages=computed(()=>Math.max(1,Math.ceil(total.value/size.value)))
/**
 * 全库动作的可用性只看全库状态：搜索零命中不代表全库没有待处理项。
 * libraryIssues 是全库已检查出问题的作品数（含「暂时无法确认」），pending 是已排队/处理中，
 * unconfirmed 是尚未检查。total 只统计当前搜索的命中项，仅用于列表和分页，不能拿来判断全库。
 */
const libraryHasWork=computed(()=>libraryIssues.value>0||pending.value>0||unconfirmed.value>0)
const searching=computed(()=>String(route.query.q??'').trim()!=='')
/** 操作范围写在动作旁边：所选、当前搜索命中与全库问题数分开写，数量都取全库真实数据。 */
const scopeHint=computed(()=>{
  const base=selected.value.length
    ?t('workMaintenance.scopeSelected',{count:selected.value.length})
    :searching.value
      ?t('workMaintenance.scopeSearch',{matched:total.value,library:libraryIssues.value})
      :t('workMaintenance.scopeLibrary',{count:libraryIssues.value})
  // 「暂时无法确认」单独说明：它们可以重试，但不是已确认不可用，也不会进入清理建议。
  if(selected.value.length||!libraryUnconfirmed.value)return base
  return base+' '+t('workMaintenance.scopeUnconfirmed',{count:libraryUnconfirmed.value})
})
/**
 * 清理入口只按「真的可清理」的数量判断：暂时无法确认、仍可恢复、已排队或占用的作品都不算，
 * 与清理预览和执行前的复核条件一致，用户在当前页就能知道有没有清理目标。
 */
const cleanupHint=computed(()=>libraryCleanup.value>0
  ?t('workMaintenance.cleanupScope',{count:libraryCleanup.value})
  :t('workMaintenance.cleanupNone'))
let sequence=0,abort:AbortController|undefined,timer:ReturnType<typeof setInterval>|undefined
async function update(values:Record<string,string|number>){await router.replace({query:{...route.query,...values}})}
async function load(quiet=false){
  const seq=++sequence;abort?.abort();abort=new AbortController()
  if(!quiet){loading.value=true;error.value=''}
  try{
    const {data}=await listMaintenance({search:String(route.query.q??''),page:page.value-1,size:size.value},abort.signal)
    if(seq!==sequence)return
    if(!Array.isArray(data?.items)||!Number.isSafeInteger(data.total)||data.total<0||!data.items.every(row=>typeof row.assetId==='string'&&['INCOMPLETE','UNUSABLE','UNCONFIRMED'].includes(row.state))||!Number.isSafeInteger(data.pending)||data.pending<0||!Number.isSafeInteger(data.unconfirmed)||data.unconfirmed<0||!Number.isSafeInteger(data.libraryIssues)||data.libraryIssues<0||!Number.isSafeInteger(data.libraryUnconfirmed)||data.libraryUnconfirmed<0||!Number.isSafeInteger(data.libraryCleanup)||data.libraryCleanup<0)throw new Error('Invalid maintenance response')
    rows.value=data.items;total.value=data.total;pending.value=data.pending;unconfirmed.value=data.unconfirmed;libraryIssues.value=data.libraryIssues;libraryUnconfirmed.value=data.libraryUnconfirmed;libraryCleanup.value=data.libraryCleanup
    selected.value=selected.value.filter(id=>rows.value.some(row=>row.assetId===id))
    if(page.value>pages.value)await update({page:pages.value})
  }catch(e){if(seq===sequence)error.value=extractApiError(e,t('workMaintenance.failed')).message}
  finally{if(seq===sequence)loading.value=false}
}
async function request(repair:boolean,ids=selected.value){
  if(busy.value)return
  busy.value=true;error.value='';notice.value=''
  try{await requestMaintenance(ids,ids.length===0,repair);notice.value=t('workMaintenance.queued');await load(true)}
  catch(e){error.value=extractApiError(e,t('workMaintenance.failed')).message}
  finally{busy.value=false}
}
async function preview(cleanup:boolean,ids=selected.value){
  if(busy.value)return
  busy.value=true;error.value='';notice.value=''
  try{
    targets.value=(await previewWorkDeletion(ids,cleanup)).data;cleanupOnly.value=cleanup;completed.value=0
    if(targets.value.length)confirmation.value=true
    else notice.value=t('workMaintenance.noCleanup')
  }catch(e){error.value=extractApiError(e,t('workMaintenance.failed')).message}
  finally{busy.value=false}
}
async function confirmDeletion(){
  if(busy.value||!targets.value.length)return
  busy.value=true;error.value='';notice.value='';completed.value=0;deletionFailures.value=[]
  let removed=0
  try{
    // Delete exact previewed IDs only. Never retry an uncertain response automatically.
    for(let offset=0;offset<targets.value.length;offset+=10){
      const {data}=await deleteMaintenanceWorks(targets.value.slice(offset,offset+10),cleanupOnly.value)
      removed+=data.filter(result=>result.removed).length;completed.value+=data.length
      deletionFailures.value.push(...data.filter(result=>!result.removed).map(result=>({...result,title:targets.value.find(target=>target.assetId===result.assetId)?.title??''})))
    }
    notice.value=t('workMaintenance.deleted',{removed,retained:targets.value.length-removed})
  }catch{error.value=t('workMaintenance.deleteUncertain',{count:completed.value})}
  finally{
    confirmation.value=false;await load(true)
    selected.value=deletionFailures.value.filter(result=>rows.value.some(row=>row.assetId===result.assetId)).map(result=>result.assetId)
    busy.value=false
  }
}
watch(()=>route.fullPath,()=>{search.value=String(route.query.q??'');selected.value=[];error.value='';void load()},{immediate:true})
onMounted(()=>{timer=setInterval(()=>{if(!document.hidden&&!busy.value&&!confirmation.value)void load(true)},15000)})
onBeforeUnmount(()=>{sequence++;abort?.abort();clearInterval(timer)})
</script>
<template>
  <section class="work-maintenance">
    <header class="page-heading"><div class="page-toolbar-left">
      <v-btn v-if="route.query.returnTo" icon="mdi-arrow-left" size="small" variant="text" :aria-label="t('resourceHealth.back')" @click="returnToSource"/>
      <div><h1>{{t('resourceHealth.title')}}</h1><p class="page-heading-description">{{t('workMaintenance.hint')}}</p></div>
    </div></header>
    <div class="maintenance-toolbar">
      <div class="search-box">
        <v-text-field v-model="search" :label="t('workMaintenance.search')" prepend-inner-icon="mdi-magnify" density="compact" variant="outlined" hide-details clearable :disabled="busy" @keyup.enter="update({q:search??'',page:1})"/>
        <v-btn variant="tonal" size="small" :disabled="busy" @click="update({q:search??'',page:1})">{{t('resourceHealth.find')}}</v-btn>
      </div>
      <div class="main-actions">
        <v-btn color="primary" size="small" :disabled="busy||(!selected.length&&!libraryHasWork)" :loading="busy&&!confirmation" @click="request(true)">{{selected.length?t('workMaintenance.repairSelected',{count:selected.length}):t('workMaintenance.repair')}}</v-btn>
        <v-btn variant="tonal" size="small" :disabled="busy" @click="request(false,[])">{{t('workMaintenance.check')}}</v-btn>
        <v-btn variant="outlined" size="small" :disabled="busy||!libraryCleanup" @click="preview(true)">{{t('workMaintenance.cleanup')}}</v-btn>
      </div>
    </div>
    <div class="scope-strip">
      <p class="scope-line" data-testid="maintenance-scope">{{scopeHint}}</p>
      <p class="scope-line cleanup-scope" data-testid="cleanup-scope">{{cleanupHint}}</p>
    </div>
    <v-alert v-if="error" type="warning" variant="tonal" class="notice">{{error}}<v-btn variant="text" :disabled="busy||loading" @click="load()">{{t('common.retry')}}</v-btn></v-alert>
    <p v-if="notice&&!pending&&!unconfirmed" class="notice" role="status">{{notice}}</p>
    <v-alert v-if="deletionFailures.length" type="warning" variant="tonal" class="notice"><p v-for="failure in deletionFailures" :key="failure.assetId">{{failure.title}} · {{failure.message}}</p></v-alert>
    <p v-if="pending||unconfirmed" class="pending-note" role="status">{{t('workMaintenance.pending',{count:Math.max(pending,unconfirmed)})}}</p>
    <v-progress-linear v-if="loading" indeterminate/>
    <div class="work-list" :aria-busy="loading">
      <div class="work-list-heading">
        <div class="work-select"><v-checkbox-btn :model-value="rows.length>0&&selected.length===rows.length" :indeterminate="selected.length>0&&selected.length<rows.length" :disabled="busy||!rows.length" :aria-label="t('resourceHealth.selectPage')" @update:model-value="selected=$event?rows.map(row=>row.assetId):[]"/></div>
        <span>{{t('workMaintenance.problemCount',{count:total})}}</span>
        <v-btn v-if="selected.length" class="selected-delete" variant="text" size="small" color="error" :disabled="busy" @click="preview(false)">{{t('workMaintenance.deleteSelected',{count:selected.length})}}</v-btn>
      </div>
      <article v-for="work in rows" :key="work.assetId" class="work-row" data-testid="resource-work">
        <div class="work-select"><v-checkbox-btn v-model="selected" :value="work.assetId" :disabled="busy" :aria-label="work.title"/></div>
        <router-link class="work-title" :to="{path:'/asset/'+work.assetId,query:{returnTo:route.fullPath}}">{{work.title||t('workMaintenance.untitled')}}</router-link>
        <div class="work-summary">
          <span class="work-status" :class="work.state.toLowerCase()">{{t('workMaintenance.'+work.state)}}</span>
          <span class="work-message">{{work.message}}</span>
          <span v-if="work.pending" class="pending-note">{{t('workMaintenance.processing')}}</span>
        </div>
        <div class="work-actions">
          <v-btn size="small" variant="tonal" color="primary" :disabled="busy||work.pending" @click="request(true,[work.assetId])">{{t('workMaintenance.repair')}}</v-btn>
          <v-btn size="small" variant="text" color="error" :disabled="busy" @click="preview(false,[work.assetId])">{{t('workMaintenance.delete')}}</v-btn>
        </div>
      </article>
      <div v-if="!rows.length&&!loading&&!error" class="empty-state">
        <v-icon :icon="pending||unconfirmed?'mdi-clock-outline':'mdi-check-circle-outline'" size="32"/>
        <p>{{t(pending||unconfirmed?'workMaintenance.waiting':route.query.q?'workMaintenance.noMatch':'workMaintenance.empty')}}</p>
      </div>
    </div>
    <footer v-if="total>0" class="list-footer">
      <div class="pagination-controls"><v-select :model-value="size" :items="[20,50,100]" :label="t('resourceHealth.worksPerPage')" hide-details density="compact" :disabled="busy" @update:model-value="update({size:$event,page:1})"/>
      <v-pagination v-if="pages>1" :model-value="page" :length="pages" :total-visible="5" density="compact" :disabled="busy||loading" @update:model-value="update({page:$event})"/></div>
    </footer>
    <v-dialog v-model="confirmation" max-width="560" :persistent="busy">
      <v-card :title="t('workMaintenance.confirmTitle',{count:targets.length})">
        <v-card-text>
          <p>{{t(cleanupOnly?'workMaintenance.cleanupConfirm':'workMaintenance.manualConfirm')}}</p>
          <ul class="deletion-names"><li v-for="target in targets.slice(0,8)" :key="target.assetId">{{target.title||t('workMaintenance.untitled')}}</li></ul>
          <p v-if="targets.length>8">{{t('workMaintenance.more',{count:targets.length-8})}}</p>
          <p class="deletion-warning">{{t('workMaintenance.filesWarning')}}</p>
          <p v-if="busy" role="status">{{t('workMaintenance.deleting',{count:completed,total:targets.length})}}</p>
        </v-card-text>
        <v-card-actions><v-spacer/><v-btn :disabled="busy" @click="confirmation=false">{{t('workMaintenance.cancel')}}</v-btn><v-btn color="error" :loading="busy" :disabled="busy" @click="confirmDeletion">{{t('workMaintenance.confirmDelete')}}</v-btn></v-card-actions>
      </v-card>
    </v-dialog>
  </section>
</template>
<style scoped>
.work-maintenance{flex:1;width:100%;padding:28px 32px;overflow-y:auto;overflow-x:hidden;min-width:0;box-sizing:border-box}h1{font-size:24px}
.maintenance-toolbar{display:flex;align-items:center;justify-content:space-between;flex-wrap:wrap;gap:12px;margin:18px 0 10px}
.search-box{display:flex;align-items:center;gap:8px;flex:1 1 280px;max-width:440px;min-width:0}
.search-box>.v-input{min-width:0}.main-actions{display:flex;gap:8px;flex-wrap:wrap}
.notice{margin:12px 0;font-size:14px}.pending-note,.list-footer{color:rgb(var(--v-theme-on-surface-variant));font-size:12px}.pending-note{margin:8px 0}
.scope-strip{display:flex;flex-wrap:wrap;align-items:baseline;gap:4px 16px;margin:0 0 14px}
.scope-line{margin:0;font-size:12px;color:rgb(var(--v-theme-on-surface-variant))}
.cleanup-scope{opacity:.82}
.work-list{border:1px solid rgb(var(--v-theme-border-color));border-radius:12px;overflow:hidden;background:rgb(var(--v-theme-surface))}
.work-list-heading{display:flex;align-items:center;gap:12px;padding:8px 16px;font-size:13px;color:rgb(var(--v-theme-on-surface-variant));background:rgba(var(--v-theme-on-surface),.025)}
.selected-delete{margin-left:auto}
.work-select{width:40px;min-width:40px;flex:0 0 40px;align-self:center}
.work-row{display:grid;grid-template-columns:40px minmax(180px,320px) minmax(260px,1fr) auto;grid-template-areas:"select title summary actions";align-items:center;gap:12px;min-height:62px;padding:12px 16px;border-top:1px solid rgb(var(--v-theme-border-color))}
.work-row>.work-select{grid-area:select}
.work-title{grid-area:title;min-width:0;overflow-wrap:anywhere;color:rgb(var(--v-theme-on-surface));font-size:14px;font-weight:600;line-height:1.6;text-decoration:none}
.work-title:hover{color:rgb(var(--v-theme-primary));text-decoration:underline}
.work-title:focus-visible{outline:2px solid rgb(var(--v-theme-primary));outline-offset:4px}
.work-summary{grid-area:summary;min-width:0;display:flex;align-items:baseline;gap:6px 12px;flex-wrap:wrap;font-size:13px;line-height:1.6}
.work-status{white-space:nowrap}.incomplete{color:rgb(var(--v-theme-warning))}.unusable{color:rgb(var(--v-theme-error))}.unconfirmed{color:rgb(var(--v-theme-info))}
.work-message{color:rgb(var(--v-theme-on-surface-variant));overflow-wrap:anywhere}
.work-actions{grid-area:actions;display:flex;justify-self:end;gap:4px}
.empty-state{padding:48px 24px;text-align:center;color:rgb(var(--v-theme-on-surface-variant));font-size:14px}.empty-state p{margin-top:12px}
.list-footer{display:flex;justify-content:flex-end;align-items:center;gap:16px;flex-wrap:wrap;margin-top:16px}
.pagination-controls{display:flex;align-items:center;gap:12px}.pagination-controls>.v-input{width:116px;flex:none}
.deletion-names{padding-left:20px;margin:16px 0;overflow-wrap:anywhere}.deletion-warning{color:rgb(var(--v-theme-on-surface-variant));font-size:13px;line-height:1.7}
@media(max-width:1100px){.work-row{grid-template-columns:40px minmax(0,1fr) auto;grid-template-areas:"select title actions" "select summary actions";row-gap:4px}}
@media(max-width:650px){.work-maintenance{padding:16px}.search-box{max-width:none}.work-row{grid-template-columns:40px minmax(0,1fr);grid-template-areas:"select title" ". summary" ". actions";gap:6px 8px;padding:12px}.work-actions{justify-self:start}.work-row>.work-select{align-self:start}.pagination-controls{gap:0;max-width:100%}.list-footer{justify-content:center}.work-list-heading{padding:8px 12px;gap:8px}}
</style>
