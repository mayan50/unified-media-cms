<script setup lang="ts">
import {ref,computed,watch,nextTick,onMounted,onBeforeUnmount} from 'vue'
import {useRoute,useRouter,onBeforeRouteLeave} from 'vue-router'
import {useI18n} from 'vue-i18n'
import {getAuthorDetail,getOrganizerCapabilities,refreshAuthorDetail,type AuthorDetail} from '@/api/endpoints'
import type {AssetSummaryDTO} from '@/api/types'
import {usePageReturn} from '@/composables/usePageReturn'
import {readPageViewState,savePageViewState} from '@/utils/pageViewState'
import {extractApiError} from '@/utils/apiError'
import {getPlaceholderCoverUrl,formatWordCount} from '@/utils/format'
import {completionStatusLabel} from '@/utils/completionStatus'

const route=useRoute(),router=useRouter(),{t,te,locale}=useI18n(),{returnToSource}=usePageReturn('/')
const installedSourceNames=ref<Record<string,string>>({})
onMounted(()=>{void getOrganizerCapabilities().then(({data:caps})=>{const map:Record<string,string>={};for(const cap of caps??[]){if(cap.group&&cap.group!=='metadata')continue;const suffix=cap.id.split('.').pop();if(suffix&&cap.name)map[suffix]=cap.name};installedSourceNames.value=map}).catch(()=>{})})
const name=computed(()=>typeof route.params.name==='string'?route.params.name:'')
const detail=ref<AuthorDetail|null>(null),loading=ref(false),error=ref(''),panel=ref<HTMLElement|null>(null)
const refreshing=ref(false),refreshMessage=ref('')
const page=computed(()=>Math.max(1,Number.parseInt(String(route.query.page||'1'),10)||1))
const failedCovers=ref(new Set<string>())
const failedAvatars=ref(new Set<string>())
const avatar=computed(()=>detail.value?.profiles.map(p=>p.avatarUrl? safeUrl(p.avatarUrl):undefined).find(url=>url&&!failedAvatars.value.has(url)))
let generation=0
onBeforeUnmount(()=>{generation++})
function savePosition(){if(panel.value)savePageViewState('author:'+route.fullPath,{scroll:panel.value.scrollTop})}
onBeforeRouteLeave(savePosition)
async function load(){
  const current=++generation,path=route.fullPath
  loading.value=true;refreshing.value=false;refreshMessage.value='';error.value='';detail.value=null
  try {
    const {data}=await getAuthorDetail(name.value,page.value-1)
    if(!data||!Array.isArray(data.works)||!Array.isArray(data.profiles))throw new Error('INVALID_AUTHOR_RESPONSE')
    if(current!==generation)return
    const total=data.total??data.works.length
    if(total>0&&page.value>Math.ceil(total/30)){await router.replace({query:{...route.query,page:Math.ceil(total/30)>1?Math.ceil(total/30):undefined}});return}
    detail.value=data
    await nextTick()
    const scroll=readPageViewState('author:'+path).scroll
    if(current===generation&&panel.value)panel.value.scrollTop=typeof scroll==='number'&&Number.isFinite(scroll)?Math.max(0,scroll):0
  }catch(failure){if(current===generation)error.value=extractApiError(failure,t('authorPage.loadFailed')).message}
  finally{if(current===generation)loading.value=false}
}
watch(()=>route.fullPath,()=>void load(),{immediate:true})
async function refreshProfile(){
 if(refreshing.value||loading.value)return
 const current=++generation,target=name.value
 refreshing.value=true;refreshMessage.value=''
 try{const {data}=await refreshAuthorDetail(target,page.value-1);if(!data?.detail||!Array.isArray(data.detail.works)||!Array.isArray(data.detail.profiles))throw new Error('INVALID_AUTHOR_RESPONSE');if(current===generation){detail.value=data.detail;failedAvatars.value.clear();refreshMessage.value=t(data.failed?'authorPage.refreshPartial':'authorPage.refreshed')}}
 catch(failure){if(current===generation)refreshMessage.value=extractApiError(failure,t('authorPage.refreshFailed')).message}
 finally{if(current===generation)refreshing.value=false}
}
function cover(book:AssetSummaryDTO){const value=book.coverProxyUrl||book.coverUrl||'';return value&&!failedCovers.value.has(value)?value:getPlaceholderCoverUrl(book.title,180,252)}
function coverFailed(book:AssetSummaryDTO){failedCovers.value.add(book.coverProxyUrl||book.coverUrl||'')}
function avatarFailed(event:Event){if(event.target instanceof HTMLImageElement)failedAvatars.value.add(event.target.src)}
function sourceName(source:string){if(installedSourceNames.value[source])return installedSourceNames.value[source];const key='authorPage.'+source;return te(key)?t(key):source}
function safeUrl(value:string){try{if(value.startsWith('/api/authors/avatars/'))return new URL(value,window.location.origin).href;const url=new URL(value);return ['https:','http:'].includes(url.protocol)&&!url.username&&!url.password?url.href:undefined}catch{return undefined}}
</script>

<template>
  <div ref="panel" class="author-page" :aria-busy="loading" @scroll.passive="savePosition">
    <div class="page-breadcrumb">
      <button class="breadcrumb-back-btn" :aria-label="t('common.back')" data-testid="page-return" @click="returnToSource"><v-icon icon="mdi-chevron-left" size="20"/></button>
      <router-link class="breadcrumb-item" to="/">{{t('nav.home', '首页')}}</router-link>
      <v-icon icon="mdi-chevron-right" size="14" class="breadcrumb-sep"/>
      <span class="breadcrumb-current">{{t('authorPage.title')}}</span>
    </div>
    <header class="author-heading"><div class="author-monogram" aria-hidden="true"><img v-if="avatar" :src="avatar" alt="" referrerpolicy="no-referrer" @error="avatarFailed"/><template v-else>{{Array.from(name)[0]}}</template></div><h1>{{detail?.name||name}}</h1><v-spacer/><v-btn variant="tonal" prepend-icon="mdi-refresh" :loading="refreshing" :disabled="loading||!detail?.profiles.length" @click="refreshProfile">{{t('authorPage.refresh')}}</v-btn></header><p v-if="refreshMessage" class="text-caption" role="status">{{refreshMessage}}</p>
    <v-progress-linear v-if="loading" indeterminate color="primary" :aria-label="t('common.loading')"/>
    <v-alert v-if="error" type="error" variant="tonal" density="compact">
      {{error}}<template #append><v-btn variant="text" size="small" :disabled="loading" @click="load">{{t('common.retry')}}</v-btn></template>
    </v-alert>
    <template v-if="detail&&!error">
      <section v-if="detail.profiles.length" class="author-profiles" :aria-label="t('authorPage.profile')">
        <article v-for="profile in detail.profiles" :key="profile.source+profile.url" class="author-profile">
          <div class="profile-source"><span>{{sourceName(profile.source)}}</span><a v-if="safeUrl(profile.url)" :href="safeUrl(profile.url)" target="_blank" rel="noopener noreferrer">{{t('authorPage.source')}}<v-icon icon="mdi-open-in-new" size="13"/></a></div>
          <dl v-if="profile.columnName||profile.favoriteCount" class="author-facts"><div v-if="profile.columnName"><dt>{{t('authorPage.column')}}</dt><dd>{{profile.columnName}}</dd></div><div v-if="profile.favoriteCount"><dt>{{t('authorPage.favorites')}}</dt><dd>{{profile.favoriteCount}}</dd></div></dl>
          <p v-if="profile.biography" class="author-biography">{{profile.biography}}</p>
          <div v-if="profile.announcement" class="author-announcement"><h3>{{t('authorPage.announcement')}}</h3><p>{{profile.announcement}}</p></div>
        </article>
      </section>
      <section class="author-works" :aria-label="t('authorPage.works')">
        <h2>{{t('authorPage.works')}}<span>{{detail.works.length}}</span></h2>
        <p v-if="!detail.works.length" class="author-empty">{{t('authorPage.empty')}}</p>
        <div v-else class="author-book-grid">
          <router-link v-for="book in detail.works" :key="book.id" :to="'/asset/'+book.id" class="author-book" :aria-label="book.title">
            <div class="author-book-cover"><img :src="cover(book)" alt="" loading="lazy" @error="coverFailed(book)"/></div>
            <div class="author-book-info"><h3 :title="book.title">{{book.title}}</h3><p v-if="book.authors">{{book.authors}}</p><div class="author-book-meta"><span v-if="book.wordCount">{{formatWordCount(book.wordCount,locale)}}</span><span v-if="completionStatusLabel(book.completionStatus,t)">{{completionStatusLabel(book.completionStatus,t)}}</span></div></div>
          </router-link>
        </div>
      </section>
      <v-pagination v-if="(detail.total||0)>30" :model-value="page" :length="Math.ceil((detail.total||0)/30)" :total-visible="5" @update:model-value="value=>$router.replace({query:{...route.query,page:value>1?value:undefined}})"/>
    </template>
  </div>
</template>

<style scoped>
.author-page{height:100%;overflow-y:auto;padding:24px 32px 36px;}
.page-breadcrumb{display:flex;align-items:center;gap:12px;margin-bottom:24px;font-size:14px;}
.breadcrumb-back-btn{display:grid;place-items:center;width:36px;height:36px;border:1px solid rgba(var(--v-theme-on-surface),.12);border-radius:10px;color:rgb(var(--v-theme-on-surface));}
.breadcrumb-item{text-decoration:none;color:rgb(var(--v-theme-on-surface-variant));}.breadcrumb-sep{opacity:.4}.breadcrumb-current{font-weight:600}
.author-heading{display:flex;align-items:center;gap:16px;margin-bottom:24px;min-width:0}.author-heading h1{font-size:30px;line-height:1.35;overflow-wrap:anywhere;}
.author-monogram{flex:0 0 64px;height:64px;display:grid;place-items:center;border-radius:20px;font-size:28px;font-weight:600;background:rgba(var(--v-theme-primary),.12);color:rgb(var(--v-theme-primary));}
.author-monogram{overflow:hidden}.author-monogram img{width:100%;height:100%;object-fit:cover;display:block}.author-facts{display:flex;flex-wrap:wrap;gap:10px 24px;margin-top:12px;font-size:13px}.author-facts div{display:flex;gap:10px;min-width:0}.author-facts dt{color:rgb(var(--v-theme-on-surface-variant));flex-shrink:0}.author-facts dd{margin:0;overflow-wrap:anywhere}.author-announcement{margin-top:14px}.author-announcement h3{font-size:12px;font-weight:500;color:rgb(var(--v-theme-on-surface-variant));margin-bottom:5px}.author-announcement p{font-size:14px;line-height:1.8;white-space:pre-line;overflow-wrap:anywhere;}
.author-profiles{display:grid;gap:12px;margin-bottom:24px;max-width:960px;}.author-profile{padding:16px 20px;background:rgb(var(--v-theme-surface));border:1px solid rgba(var(--v-theme-on-surface),.1);border-radius:14px;min-width:0;}
.profile-source{display:flex;align-items:center;justify-content:space-between;gap:16px;font-size:13px;color:rgb(var(--v-theme-on-surface-variant));}.profile-source a{display:inline-flex;align-items:center;gap:5px;flex-shrink:0;text-decoration:none;color:rgb(var(--v-theme-primary));}
.author-biography{margin-top:12px;line-height:1.8;white-space:pre-line;overflow-wrap:anywhere;font-size:14px;}
.author-works h2{font-size:18px;margin-bottom:18px;display:flex;align-items:center;gap:10px;}.author-works h2 span{font-size:13px;font-weight:400;color:rgb(var(--v-theme-on-surface-variant));}
.author-empty{color:rgb(var(--v-theme-on-surface-variant));font-size:14px;}.author-book-grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(150px,1fr));gap:24px 20px;}.author-book{min-width:0;color:inherit;text-decoration:none;display:block;max-width:220px;}.author-book-cover{aspect-ratio:5/7;border-radius:12px;overflow:hidden;background:rgb(var(--v-theme-surface));}.author-book-cover img{display:block;width:100%;height:100%;object-fit:contain;}.author-book-info{padding:10px 2px 0;}.author-book h3{font-size:15px;line-height:1.5;display:-webkit-box;-webkit-line-clamp:2;-webkit-box-orient:vertical;overflow:hidden;overflow-wrap:anywhere;}.author-book p{font-size:12px;color:rgb(var(--v-theme-on-surface-variant));margin-top:3px;overflow-wrap:anywhere;}.author-book-meta{display:flex;flex-wrap:wrap;gap:8px;font-size:11px;margin-top:5px;color:rgb(var(--v-theme-on-surface-variant));}
a:hover{text-decoration:underline;}a:focus-visible,button:focus-visible{outline:2px solid rgb(var(--v-theme-primary));outline-offset:4px;}
@media(max-width:600px){.author-page{padding:16px;}.author-heading h1{font-size:24px;}.author-monogram{flex-basis:48px;height:48px;border-radius:15px;font-size:22px;}.author-book-grid{grid-template-columns:repeat(2,minmax(0,1fr));gap:20px 14px;}.author-profile{padding:14px;}}
</style>
