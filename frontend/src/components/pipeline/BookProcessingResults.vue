<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import type { PipelineTask } from '@/api/types'
import { formatFileSize } from '@/utils/format'
import { isOpaqueNumericLocator } from '@/utils/locators'
import { isReadingNote } from '@/utils/taskOutcomeNotices'
const props=defineProps<{task:PipelineTask; awaitingRetry?:boolean}>()
const {t,te}=useI18n()
const result=computed(()=>props.task.organizationOutcome)
const targetNodeId=computed(()=>{
  const stages=result.value?.archiveStages
  if(!stages)return ''
  return stages.originalTransfer?.targetNodeId||stages.workMetadata?.targetNodeId||stages.localIndex?.targetNodeId||''
})
const resolvedDirs=ref<Record<string,string>>({})
const isNumericLocator=isOpaqueNumericLocator
function parentLocator(path:string){const clean=path.replace(/\/+$/,'');const idx=clean.lastIndexOf('/');return idx>0?clean.slice(0,idx):''}
watch([()=>result.value?.publication?.files,targetNodeId],([files,nodeId])=>{
  if(!nodeId||!files?.length)return
  const parents=[...new Set(files.filter(f=>f.path&&isNumericLocator(f.path)).map(f=>parentLocator(f.path)).filter(Boolean))]
  if(!parents.length)return
  void import('@/utils/directoryDisplay').then(({cachedDirectoryDisplay,resolveDirectoryDisplayPath})=>{
    for(const parent of parents){
      const hit=cachedDirectoryDisplay(nodeId,parent)
      if(hit){resolvedDirs.value={...resolvedDirs.value,[parent]:hit};continue}
      void resolveDirectoryDisplayPath(nodeId,parent).then(dir=>{
        if(dir)resolvedDirs.value={...resolvedDirs.value,[parent]:dir}
      })
    }
  }).catch(()=>{})
},{immediate:true})
function savedFileDisplayPath(file:{role:string;path:string}){
  const raw=file.path||''
  if(!isNumericLocator(raw))return raw
  const parent=parentLocator(raw)
  const dir=parent?resolvedDirs.value[parent]:undefined
  const originalName=props.task.resultSummary?.fileName||props.task.displayFileName||props.task.filePath?.split('/').pop()||''
  if(dir){
    if(file.role==='ORIGINAL_SOURCE'&&originalName)return `${dir}/${originalName}`
    return dir
  }
  // 目录名还在解析中：不显示「暂不可用」这种像故障的结论，先给不含目录的名字。
  // 只有解析确实失败（不在解析中、也没命中）才说明目录名不可用。
  const pending = Boolean(parent) && !resolvedDirs.value[parent]
  if(file.role==='ORIGINAL_SOURCE'&&originalName)return originalName
  return pending ? t('common.loading') : t('resourceLibraries.directoryNameUnavailable')
}
const internetVisible=computed(()=>!!result.value?.metadata?.internet&&!['DISABLED','SOURCE_MATCHED'].includes(result.value.metadata.internet))
function fieldList(fields:string[]=[]){return fields.map(field=>te(`bookResults.fields.${field}`)?t(`bookResults.fields.${field}`):'').filter(Boolean).join('、')}
function sourceStatus(status:string){return te(`bookResults.sources.${status}`)?t(`bookResults.sources.${status}`):t('bookResults.sources.UNKNOWN')}
function providerName(provider:string){return ({'brave-search':'Brave Search','serpapi-search':'SerpApi'} as Record<string,string>)[provider]||provider}
function supplementStatus(status:string){return te(`bookResults.supplementStates.${status}`)?t(`bookResults.supplementStates.${status}`):t('bookResults.supplementStates.UNKNOWN')}
function roleName(role:string){return te(`bookResults.roles.${role}`)?t(`bookResults.roles.${role}`):t('bookResults.file')}
function clock(value?:string){if(!value||!Number.isFinite(Date.parse(value)))return '';return new Date(value).toLocaleTimeString([], {hour:'2-digit',minute:'2-digit',second:'2-digit'})}
function elapsed(start?:string,end?:string){if(!start||!end)return '';const ms=Date.parse(end)-Date.parse(start);return Number.isFinite(ms)&&ms>=0?`${(ms/1000).toFixed(1)}s`:''}
const aiVisible=computed(()=>result.value?.information?.assistance&&te(`bookResults.aiStates.${result.value.information.assistance}`))
/** 纠正归档的阶段记录；没有这一段说明这次不是纠错运行，不显示任何相关内容。 */
const correction=computed(()=>result.value?.archiveStages?.archiveCorrection??null)
const correctionStatusKey=computed(()=>{
  const status=correction.value?.status
  // 只翻译后端实际写入的三态；未知值回落到「待处理」，不猜成已完成。
  return status==='COMPLETED'?'completed':status==='SKIPPED'?'skipped':'pending'
})
</script>
<template>
  <div v-if="result" class="book-results" :class="{'warnings-acknowledged':task.warning?.acknowledgedAt}" data-testid="book-processing-results">
    <!-- 扫描页进度已上移到「处理进度」卡（同一字段，只在一处说明进度）。 -->
    <section v-if="result.current === 'LIBRARY_SCAN_LIBRARY' && result.result" class="timeline-step" data-testid="library-scan-progress" aria-live="polite">
      <h3>{{ t('resourceLibraries.scanPackageTitle') }}</h3>
      <div class="d-flex flex-wrap ga-3 my-2">
        <span v-for="key in (['scanned','manifests','restored','skipped','missing','failed'] as const)" :key="key">{{ t(`resourceLibraries.scanCounts.${key}`) }} {{ result.result[key] ?? 0 }}</span>
      </div>
      <p v-for="(count,type) in result.result.types" :key="type">{{ type }} · {{ count }}</p>
      <p v-for="error in result.result.errors" :key="error" class="warning">{{ error }}</p>
    </section>
    <p v-if="result.reused">{{ t('bookResults.reused') }}</p>
    <section v-if="result.information" class="timeline-step" :class="{problem:result.information.assistanceFailed||['FAILED','CONFLICT'].includes(result.information.assistance||'')}">
      <header><h3>{{ t('bookResults.read') }}</h3><time :datetime="result.information.finishedAt">{{ clock(result.information.finishedAt) }} <span>{{ elapsed(result.startedAt,result.information.finishedAt) }}</span></time></header>
      <p>{{ result.information.format }} · {{ formatFileSize(result.information.bytes) }} · {{ t('bookResults.chapters',{count:result.information.chapters}) }}</p>
      <p v-if="result.information.fields.length" class="secondary">{{ t('bookResults.extracted',{fields:fieldList(result.information.fields)}) }}</p>
      <p v-if="aiVisible" :class="['secondary',{warning:['FAILED','CONFLICT'].includes(result.information.assistance!)}]">{{ t(`bookResults.aiStates.${result.information.assistance}`) }}</p>
      <p v-else-if="result.information.assistanceFailed" class="warning">{{ t('bookResults.identityFailed') }}</p>
      <p v-if="result.information.readWarnings?.some(warning => !isReadingNote(warning))"
         class="secondary" data-testid="book-results-ocr-pointer">{{ t('bookResults.readIssuesPointer') }}</p>
      <details v-if="Object.keys(result.information.identityReview??{}).length" class="secondary identity-review">
        <summary>{{t('identityReview.title')}}</summary>
        <dl><template v-for="(status,field) in result.information.identityReview" :key="field"><dt>{{fieldList([String(field)])}}</dt><dd>{{t(`identityReview.states.${status}`)}}</dd></template></dl>
      </details>
    </section>
    <section v-if="result.metadata" class="timeline-step" :class="{active:task.status==='RUNNING'&&!result.metadata.finishedAt,problem:result.metadata.internet==='ERROR'||result.metadata.partialSearchFailure||result.metadata.details?.failed||result.metadata.details?.unavailable||result.metadata.sources?.some(source=>source.status==='ERROR'||source.partial)}">
      <header><h3>{{ t('bookResults.lookup') }}</h3><time :datetime="result.metadata.finishedAt">{{ clock(result.metadata.finishedAt) }} <span>{{ elapsed(result.information?.finishedAt,result.metadata.finishedAt) }}</span></time></header>
      <p v-if="result.metadata.selected">{{ t('bookResults.selected') }}</p>
      <div v-for="source in result.metadata.sources" :key="source.source" class="source-row">
        <div class="source-heading"><strong>{{ source.name || source.source }}</strong><span>{{ source.partial?t('bookResults.partialSource'):sourceStatus(source.status) }}</span></div>
        <p v-if="source.fields.length" class="secondary">{{ t('bookResults.provided',{fields:fieldList(source.fields)}) }}</p>
        <p v-if="source.partial" class="secondary">{{ t('bookResults.partialSourceDetail') }}</p>
      </div>
      <p v-if="!result.metadata.selected&&!result.metadata.sources?.length&&!internetVisible&&!result.metadata.supplements.length">{{ t('bookResults.noLookup') }}</p>
      <p v-if="internetVisible">{{ t('bookResults.internet') }} · {{ sourceStatus(result.metadata.internet!) }}</p>
      <p v-if="result.metadata.internetFailure&&te(`internetExtraction.errors.${result.metadata.internetFailure}`)" class="warning">{{ t(`internetExtraction.errors.${result.metadata.internetFailure}`) }}</p>
      <p v-for="(search,index) in result.metadata.searches" :key="index" class="secondary">{{ t('bookResults.searchCount',{provider:providerName(search.provider),count:search.count}) }}<span v-if="!['FOUND','EMPTY'].includes(search.status)" class="warning"> · {{ te(`internetMetadata.status.${search.status}`)?t(`internetMetadata.status.${search.status}`):sourceStatus('ERROR') }}</span></p>
      <p v-if="result.metadata.internetFields?.length" class="secondary">{{ t('bookResults.internetPrepared',{fields:fieldList(result.metadata.internetFields)}) }}</p>
      <template v-if="result.metadata.details">
        <p v-if="result.metadata.details.unavailable" class="secondary">{{ t('bookResults.detailsUnavailable') }}</p>
        <p v-if="result.metadata.details.attempted>result.metadata.details.failed" class="secondary">{{ t('bookResults.detailsChecked',{count:result.metadata.details.attempted-result.metadata.details.failed}) }}</p>
        <p v-if="result.metadata.details.failed" class="secondary">{{ t('bookResults.detailsFailed',{count:result.metadata.details.failed}) }}</p>
        <p v-if="result.metadata.details.covers" class="secondary">{{ t('bookResults.detailCovers',{count:result.metadata.details.covers}) }}</p>
      </template>
      <p v-if="result.metadata.partialSearchFailure" class="secondary">{{ t('bookResults.partialSearch') }}</p>
      <div v-for="(extension,index) in result.metadata.supplements" :key="index" class="source-row">
        <p v-if="extension.status==='FAILED'" class="warning">{{ extension.name || extension.extension }} · {{ t('bookResults.supplementFailed') }}</p>
        <p v-else-if="extension.fields.length">{{ extension.name || extension.extension }} · {{ t('bookResults.supplemented',{fields:fieldList(extension.fields)}) }}</p>
        <p v-else class="secondary">{{ extension.name || extension.extension }} · {{ supplementStatus(extension.status) }}</p>
      </div>
    </section>
    <section v-if="result.covers?.unreadable || result.covers?.rejectedQuality" class="timeline-step">
      <h3>{{ t('bookResults.sourceCovers') }}</h3>
      <p v-if="result.covers.unreadable" class="secondary">{{ t('bookResults.sourceCoverFailed',{count:result.covers.unreadable}) }}</p>
      <p v-if="result.images?.['text-cover']==='KEPT_EXISTING'" class="secondary" data-testid="cover-kept">{{ t('bookResults.coverKept') }}</p>
      <p v-if="result.covers.rejectedQuality" class="secondary">{{ t('bookResults.coverQualityRejected',{count:result.covers.rejectedQuality}) }}</p>
    </section>
    <section v-if="result.content||result.publication" class="timeline-step" :class="{active:task.status==='RUNNING',problem:result.publication?.failed||Object.values(result.images||{}).includes('FAILED')}">
      <header><h3>{{ t('bookResults.saved') }}</h3><time :datetime="result.finishedAt">{{ clock(result.finishedAt) }} <span>{{ elapsed(result.metadata?.finishedAt,result.finishedAt) }}</span></time></header>
      <p v-if="result.content">{{ t('bookResults.bodySaved',{count:result.content.chapters}) }}</p>
      <p v-if="Object.values(result.images||{}).includes('FAILED')" class="warning">{{ t('bookResults.coverFailed') }}</p>
      <p v-for="(failure,index) in result.publication?.failures" :key="index" class="warning" data-testid="publication-failure">
        {{ t('bookResults.failureRole',{role:roleName(failure.role),reason:failure.reason||''}) }}
      </p>
      <div v-for="(file,index) in result.publication?.files" :key="index" class="saved-file">
        <strong>{{ roleName(file.role) }}</strong><span :title="file.path">{{ savedFileDisplayPath(file) }}</span>
      </div>
      <p v-if="result.archiveStages?.originalTransfer?.status==='SKIPPED'" class="secondary" data-testid="original-transfer-skipped">
        {{ t('bookResults.originalSkipped') }}<span v-if="result.archiveStages.originalTransfer.error"> · {{ result.archiveStages.originalTransfer.error }}</span>
      </p>
      <p v-if="result.archiveStages?.oldOriginalCleanup?.status==='KEPT_OLD'" class="warning" data-testid="old-original-kept">
        {{ t('taskNotices.oldOriginalKept') }}<span v-if="result.archiveStages.oldOriginalCleanup.error"> · {{ result.archiveStages.oldOriginalCleanup.error }}</span>
      </p>
      <!-- 纠正归档的结果：完成、待处理、已跳过三态分开，原因取该项的 error -->
      <div v-if="correction" class="correction-result" :data-status="correction.status" data-testid="archive-correction">
        <p :class="correction.status==='COMPLETED' ? 'secondary' : 'warning'">
          <strong>{{ t(`bookResults.correction.${correctionStatusKey}`) }}</strong>
          <span v-if="correction.error"> · {{ correction.error }}</span>
        </p>
      </div>
      <p v-if="result.publication?.failed" class="warning">{{ t('bookResults.saveFailed',{count:result.publication.failed}) }}</p>
    </section>
    <p v-if="result.purposeReview?.decision==='SKIP'" class="secondary">{{ t('documentPurpose.skipped') }}</p>
    <p v-if="result.waiting && result.waiting.kind!=='DOCUMENT_PURPOSE'" class="warning">{{ t('bookResults.needsChoice') }}</p>
    <p v-if="result.dispatchFailed" class="warning">{{ t('bookResults.dispatchFailed') }}</p>
    <!-- 重试跟进期间不展示上一轮的错误原文，避免把旧结论当成这一次的结果。 -->
    <p v-if="task.errorMessage && !awaitingRetry" class="warning">{{ task.errorMessage }}</p>
    <p v-if="awaitingRetry" class="secondary" data-testid="book-results-awaiting">{{ t('bookResults.awaitingRetry') }}</p>
    <p v-else-if="!result.current?.startsWith('LIBRARY_')&&!result.reused&&!result.information&&!result.metadata&&!result.covers?.unreadable&&!result.covers?.rejectedQuality&&!result.content&&!result.publication&&!task.errorMessage&&!result.waiting&&!result.purposeReview" class="secondary">{{ t('bookResults.noResult') }}</p>
  </div>
</template>
<style scoped>
.warnings-acknowledged .warning{color:rgb(var(--v-theme-on-surface-variant))!important}.warnings-acknowledged .timeline-step.problem::before{background:rgb(var(--v-theme-status-neutral))}
.book-results{display:grid;grid-template-columns:repeat(auto-fit,minmax(min(100%,280px),1fr));gap:14px;min-width:0;align-items:stretch}
.book-results > p{grid-column:1 / -1;font-size:13px;line-height:1.7;margin:2px 0;overflow-wrap:anywhere}
.book-results .timeline-step{position:relative;margin:0;padding:16px 18px 16px 20px;border:1px solid rgb(var(--v-theme-border-color));border-radius:12px;background:rgba(var(--v-theme-on-surface),.02);display:flex;flex-direction:column;gap:6px;min-width:0}
.timeline-step::before{content:'';position:absolute;left:0;top:14px;bottom:14px;width:3px;border-radius:0 3px 3px 0;background:rgb(var(--v-theme-success))}
.timeline-step.active::before{background:rgb(var(--v-theme-primary))}
.timeline-step.problem::before{background:rgb(var(--v-theme-warning))}
.timeline-step header{display:flex;align-items:baseline;justify-content:space-between;gap:10px;flex-wrap:wrap;margin-bottom:4px;padding-bottom:8px;border-bottom:1px solid rgba(var(--v-border-color),var(--v-border-opacity))}
.timeline-step header h3{margin:0;font-size:14px;font-weight:600}
.timeline-step time{font-size:11.5px;color:rgb(var(--v-theme-on-surface-variant));font-variant-numeric:tabular-nums;white-space:nowrap}
.timeline-step time span{margin-left:6px;font-weight:600;color:rgb(var(--v-theme-on-surface))}
.book-results p{font-size:13px;line-height:1.65;margin:0;overflow-wrap:anywhere}
.secondary{color:rgb(var(--v-theme-on-surface-variant))}
.source-row{padding:6px 0;border-bottom:1px dashed rgba(var(--v-border-color),.5)}
.source-row:last-of-type{border-bottom:0;padding-bottom:0}
.source-heading{display:flex;justify-content:space-between;gap:10px;font-size:13px;flex-wrap:wrap}
.source-heading strong{font-weight:600}
.source-heading span{font-size:12px;color:rgb(var(--v-theme-on-surface-variant))}
.saved-file{display:flex;flex-direction:column;gap:2px;margin-top:4px;padding:7px 10px;border-radius:8px;background:rgb(var(--v-theme-surface));border:1px solid rgb(var(--v-theme-border-color));font-size:12px}
.saved-file strong{font-weight:600;font-size:11.5px;color:rgb(var(--v-theme-on-surface-variant))}
.saved-file span{overflow-wrap:anywhere;font-family:var(--font-mono,monospace);font-size:11.5px;color:rgb(var(--v-theme-on-surface))}
.warning{color:rgb(var(--v-theme-warning))!important}
.activity{color:rgb(var(--v-theme-primary))}
.correction-result p{margin:4px 0 0}
</style>
