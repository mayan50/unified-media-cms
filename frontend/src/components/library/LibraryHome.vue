<script setup lang="ts">
import {computed,ref,watch,onBeforeUnmount} from 'vue'
import {useI18n} from 'vue-i18n'
import {useDictStore} from '@/stores/dict'
import {formatWordCount} from '@/utils/format'
import {completionStatusLabel} from '@/utils/completionStatus'
import {getAssetOverview} from '@/api/endpoints'
import {useRoute} from 'vue-router'
import {libraryLink,rememberLibraryScroll} from '@/utils/libraryNavigation'
import {useRecentBrowsingStore} from '@/stores/recentBrowsing'
import {getRecentReading, type RecentReading} from '@/reader/progress/ServerProgressStore'
import {percentText} from '@/reader/model/locator'
import BookCoverArt from '@/components/library/BookCoverArt.vue'
type HomeItem={id:string;title:string;mediaType:string|null;authors:string|null;coverUrl:string|null;coverProxyUrl?:string|null;createdAt?:string|null;categoryNames?:string[]|null;tagNames?:string[]|null;wordCount?:number|null;completionStatus?:string|null;readableFile?:{fileId:string;format:string}|null}
const props=defineProps<{items:HomeItem[];browsingItems?:HomeItem[];mediaTypes?:string[]}>()
const {t,locale}=useI18n(),dict=useDictStore()
const route=useRoute()
const reading=ref<RecentReading[]>([])
watch(()=>typeof route.query.lib==='string'?route.query.lib:undefined,async (library,_previous,onCleanup)=>{
  const request=new AbortController()
  onCleanup(()=>request.abort())
  reading.value=[]
  try {
    const recent=await getRecentReading({library},request.signal)
    if(!request.signal.aborted)reading.value=recent.slice(0,6)
  } catch { /* The bookshelf and its filters remain usable independently. */ }
},{immediate:true})

const itemLookup=computed(()=>new Map([...props.items,...(props.browsingItems||[])].map(item=>[item.id,item])))
function readingProgressPercent(item: RecentReading): number {
  const frac = item.location?.fraction
  if (typeof frac === 'number' && Number.isFinite(frac) && frac >= 0) return Math.min(100, Math.max(2, Math.round(frac * 100)))
  return 0
}
function readingCover(item: RecentReading): string | null {
  const match = itemLookup.value.get(item.assetId)
  if (!match) return null
  const src = image(match)
  return src && !failed.value.has(src) ? src : null
}
function readingAuthor(item: RecentReading): string | null {
  return itemLookup.value.get(item.assetId)?.authors ?? null
}
function readingPosition(item: RecentReading): string | null {
  const { position, chapterTitle, fraction }=item.location
  if(position.kind==='pdf-page')return t('homeUi.readingPage',{page:position.page})
  if(position.kind==='cbz-section')return t('homeUi.readingImage',{page:position.section})
  return chapterTitle || percentText(fraction)
}
const slide=ref(0),failed=ref(new Set<string>())
const recentBrowsing=useRecentBrowsingStore()
const browsed=computed(()=>{
  const current=new Map([...props.items,...(props.browsingItems||[])].map(item=>[item.id,item]))
  return recentBrowsing.visits.flatMap(visit=>{const item=current.get(visit.id);return item?[{...item,openedAt:visit.openedAt}]:[]}).slice(0,12)
})
const image=(item:HomeItem)=>item.coverProxyUrl||item.coverUrl||''
const recent=computed(()=>props.items.filter(item=>item.createdAt&&Number.isFinite(Date.parse(item.createdAt))).slice().sort((a,b)=>Date.parse(b.createdAt!)-Date.parse(a.createdAt!)||a.id.localeCompare(b.id)).slice(0,12))
const featured=computed(()=>(recent.value.length?recent.value:props.items).slice(0,5))
const active=computed(()=>featured.value[slide.value])
const choices=computed(()=>featured.value.map((item,index)=>({item,index})))
const overviews=ref(new Map<string,{summary?:string|null;tagline?:string|null}>())
const pending=new Map<string,AbortController>()
let alive=true
// Optional saved bibliography only: one read per featured work in this mounted page, never a search.
watch(()=>active.value?.id,async id=>{
  if(!id||overviews.value.has(id)||pending.has(id))return
  const controller=new AbortController();pending.set(id,controller)
  try{const {data}=await getAssetOverview(id,controller.signal);if(alive&&data.id===id)overviews.value.set(id,data)}
  catch{if(alive&&!controller.signal.aborted)overviews.value.set(id,{})}
  finally{pending.delete(id)}
},{immediate:true})
onBeforeUnmount(()=>{alive=false;pending.forEach(controller=>controller.abort());pending.clear()})
function excerpt(value?:string|null){
  // Render as escaped text, never source HTML; bound both the preview and long unbroken input.
  const text=(value||'').replace(/<(script|style)\b[^>]*>[\s\S]*?<\/\1>/gi,'').replace(/<[^>]*>/g,' ').replace(/&nbsp;|&#160;/gi,' ').replace(/&amp;/gi,'&').replace(/&lt;/gi,'<').replace(/&gt;/gi,'>').replace(/&quot;/gi,'"').replace(/\s+/g,' ').trim()
  const characters=Array.from(text);return characters.length>360?characters.slice(0,360).join('')+'…':text
}
const description=computed(()=>{const data=active.value?overviews.value.get(active.value.id):null;return excerpt(data?.summary)||excerpt(data?.tagline)})
const featureTags=computed(()=>[...new Set([...(active.value?.categoryNames||[]),...(active.value?.tagNames||[])].filter(value=>typeof value==='string'&&value.trim()).map(value=>value.trim()))].slice(0,4))
const completion=computed(()=>completionStatusLabel(active.value?.completionStatus,t))
const hasWords=computed(()=>typeof active.value?.wordCount==='number'&&Number.isFinite(active.value.wordCount)&&active.value.wordCount>0)
const types=computed(()=>props.mediaTypes||[...new Set(props.items.map(item=>item.mediaType).filter((value):value is string=>!!value))])

function typeName(type:string){return type==='BOOK'?t('nav.books'):dict.getLabel('MediaCategory',type)}
function move(delta:number){slide.value=(slide.value+delta+featured.value.length)%featured.value.length}
watch(()=>featured.value.map(item=>item.id).join('|'),()=>{slide.value=0})
</script>
<template>
  <div class="home-discovery">
    <section v-if="active" class="home-feature" role="region" aria-roledescription="carousel" :aria-label="t('homeUi.featured')">
      <img v-if="image(active)&&!failed.has(image(active))" class="feature-backdrop" :src="image(active)" alt="" aria-hidden="true" referrerpolicy="no-referrer"/>
      <div class="feature-veil" aria-hidden="true"/>
      <div class="feature-inner" :class="{'has-alternatives':choices.length>1}">
       <div class="feature-main">
        <router-link class="feature-cover" :to="'/asset/'+active.id" :aria-label="active.title" @click="rememberLibraryScroll(route.fullPath)">
          <BookCoverArt
            :src="image(active) && !failed.has(image(active)) ? image(active) : null"
            :title="active.title"
            :author="active.authors"
            fit="cover"
            @error="failed.add(image(active))"
          />
        </router-link>
        <div class="feature-details">
         <div class="feature-copy">
          <h2><router-link :to="'/asset/'+active.id" @click="rememberLibraryScroll(route.fullPath)">{{active.title}}</router-link></h2>
          <p v-if="active.authors" class="feature-author">{{active.authors}}</p>
          <div v-if="completion||hasWords" class="feature-facts"><span v-if="completion">{{completion}}</span><span v-if="hasWords">{{formatWordCount(active.wordCount!,locale)}}</span></div>
         </div>
         <p v-if="description" class="feature-summary">{{description}}</p>
         <div v-if="featureTags.length" class="feature-tags"><span v-for="tag in featureTags" :key="tag" :title="tag">{{tag}}</span></div>
         <div class="feature-footer">
          <div class="feature-actions">
            <router-link
              v-if="active.readableFile?.fileId"
              class="feature-open"
              :to="{name:'AssetReader',params:{id:active.id},query:{fileId:active.readableFile.fileId,lib:route.query.lib,returnTo:route.fullPath}}"
              @click="rememberLibraryScroll(route.fullPath)"
            >
              <v-icon size="18">mdi-book-open-page-variant-outline</v-icon>
              <span>{{t('assetDetail.readOnline')}}</span>
            </router-link>
            <router-link
              :class="active.readableFile?.fileId ? 'feature-secondary' : 'feature-open'"
              :to="'/asset/'+active.id"
              @click="rememberLibraryScroll(route.fullPath)"
            >
              <span>{{t('homeUi.view')}}</span>
              <v-icon size="17">mdi-arrow-right</v-icon>
            </router-link>
          </div>
          <div v-if="featured.length>1" class="feature-controls" role="group" :aria-label="t('homeUi.slides')">
           <v-btn icon="mdi-chevron-left" size="small" variant="text" :aria-label="t('homeUi.previous')" @click="move(-1)"/>
           <span class="slide-position" aria-live="polite">{{slide+1}} / {{featured.length}}</span>
           <v-btn icon="mdi-chevron-right" size="small" variant="text" :aria-label="t('homeUi.next')" @click="move(1)"/>
          </div>
         </div>
        </div>
       </div>
       <div v-if="choices.length>1" class="feature-choices" role="group" :aria-label="t('homeUi.slides')">
        <button v-for="choice in choices" :key="choice.item.id" type="button" class="feature-choice" :class="{'is-active':slide===choice.index}" :aria-pressed="slide===choice.index" :aria-label="t('homeUi.showWork',{title:choice.item.title})" @click="slide=choice.index">
         <span class="choice-cover">
           <BookCoverArt
             :src="image(choice.item) && !failed.has(image(choice.item)) ? image(choice.item) : null"
             :title="choice.item.title"
             :author="choice.item.authors"
             compact
             fit="cover"
             @error="failed.add(image(choice.item))"
           />
         </span>
         <span class="choice-copy"><strong>{{choice.item.title}}</strong><span v-if="choice.item.authors">{{choice.item.authors}}</span></span>
         <v-icon icon="mdi-chevron-right" size="16" class="choice-arrow"/>
        </button>
       </div>
      </div>
    </section>
    <section v-if="reading.length" class="home-reading" :aria-label="t('homeUi.continueReading')">
      <div class="collection-heading">
        <h2>{{ t('homeUi.continueReading') }}</h2>
      </div>
      <div class="reading-rail">
        <router-link v-for="item in reading" :key="item.fileId" class="reading-card"
          :to="{name:'AssetReader',params:{id:item.assetId},query:{fileId:item.fileId,versionId:item.versionId??undefined,lib:route.query.lib,returnTo:route.fullPath}}"
          @click="rememberLibraryScroll(route.fullPath)">
          <div class="reading-poster">
            <BookCoverArt
              :src="readingCover(item)"
              :title="item.title"
              :author="readingAuthor(item)"
              compact
              fit="cover"
            />
            <span class="reading-play-badge" aria-hidden="true">
              <v-icon icon="mdi-play" size="14" />
            </span>
            <div v-if="readingProgressPercent(item) > 0" class="reading-progress-track">
              <div class="reading-progress-fill" :style="{ width: readingProgressPercent(item) + '%' }" />
            </div>
          </div>
          <div class="reading-copy">
            <strong :title="item.title">{{ item.title }}</strong>
            <span class="reading-pos" :title="readingPosition(item) || ''">
              {{ readingPosition(item) || '继续上次阅读' }}
            </span>
            <span class="reading-meta-pill">{{ item.format }}<template v-if="readingProgressPercent(item) > 0"> · {{ readingProgressPercent(item) }}%</template></span>
          </div>
          <v-icon icon="mdi-chevron-right" size="18" class="reading-chevron" aria-hidden="true"/>
        </router-link>
      </div>
    </section>
    <section v-if="types.length" class="home-types" :aria-label="t('homeUi.types')">
      <router-link v-for="type in types" :key="type" :to="libraryLink(route,type)"><v-icon size="22">{{type==='BOOK'?'mdi-book-open-variant':'mdi-view-grid-outline'}}</v-icon><span>{{typeName(type)}}</span><v-icon size="18">mdi-chevron-right</v-icon></router-link>
    </section>
    <section v-if="browsed.length" class="home-browsing-shortcuts" :aria-label="t('homeUi.browsed')">
      <div class="collection-heading"><h2>{{t('homeUi.browsed')}}</h2><v-btn size="small" variant="text" @click="recentBrowsing.clear()">{{t('homeUi.clearBrowsing')}}</v-btn></div>
      <div class="browsing-shortcuts"><router-link v-for="item in browsed" :key="item.id" :to="'/asset/'+item.id" :title="item.authors||item.title" @click="rememberLibraryScroll(route.fullPath)">{{item.title}}</router-link></div>
    </section>
    <h2 class="all-content-heading">{{t('homeUi.all')}}</h2>
  </div>
</template>
<style scoped>
.home-discovery{margin:0 0 20px;min-width:0}.home-discovery a{color:inherit;text-decoration:none}.home-discovery a:focus-visible,.recent-rail:focus-visible{outline:2px solid rgb(var(--v-theme-primary));outline-offset:3px}
.home-category{margin:28px 0;min-width:0}.collection-heading{display:flex;align-items:center;justify-content:space-between;gap:12px;margin-bottom:16px}.collection-heading h2{font-size:18px;font-weight:600;margin:0}.collection-heading>a{display:inline-flex;align-items:center;font-size:13px;color:rgb(var(--v-theme-primary));flex-shrink:0}.collection-rail{display:flex;gap:18px;overflow-x:auto;overscroll-behavior-x:contain;padding:4px 4px 12px;scrollbar-width:thin;scroll-snap-type:x proximity}.collection-rail:focus-visible{outline:2px solid rgb(var(--v-theme-primary));outline-offset:3px}.collection-item{flex:0 0 132px;min-width:0;scroll-snap-align:start}@media(max-width:600px){.collection-item{flex-basis:112px}.home-category{margin:22px 0}}
.home-feature{container-type:inline-size;position:relative;isolation:isolate;overflow:hidden;padding:34px 36px 38px;border-radius:16px;border:0;background:transparent;color:rgb(var(--v-theme-on-surface));box-shadow:none}
.feature-backdrop{position:absolute;inset:-48px;width:calc(100% + 96px);height:calc(100% + 96px);object-fit:cover;filter:blur(56px) saturate(1.22);opacity:.38;pointer-events:none;z-index:-2}.feature-veil{position:absolute;inset:0;pointer-events:none;z-index:-1;background:radial-gradient(95% 110% at 18% 45%,rgba(var(--v-theme-background),.34),rgba(var(--v-theme-background),.84) 64%,rgb(var(--v-theme-background)) 100%)}
.feature-inner{position:relative;display:grid;gap:36px;align-items:center;width:100%;min-width:0}.feature-main{display:grid;grid-template-columns:clamp(168px,19cqi,244px) minmax(0,1fr);align-items:center;gap:clamp(26px,3.8cqi,58px);min-width:0}.feature-details{display:flex;flex-direction:column;gap:16px;min-width:0;max-width:860px}.feature-copy{min-width:0}.feature-copy h2{font-family:var(--font-serif,serif);font-size:clamp(30px,3.2cqi,46px);font-weight:600;letter-spacing:-.02em;line-height:1.22;overflow-wrap:anywhere;display:-webkit-box;-webkit-line-clamp:3;-webkit-box-orient:vertical;overflow:hidden;margin:0}
.feature-author{font-size:15px;margin:10px 0 0;overflow-wrap:anywhere;display:-webkit-box;-webkit-line-clamp:2;-webkit-box-orient:vertical;overflow:hidden;color:rgb(var(--v-theme-on-surface-variant))}.feature-facts{display:flex;flex-wrap:wrap;gap:8px 16px;margin-top:10px;font-size:12px;color:rgb(var(--v-theme-on-surface-variant))}.feature-summary{margin:0;line-height:1.85;font-size:14px;overflow-wrap:anywhere;display:-webkit-box;-webkit-line-clamp:3;-webkit-box-orient:vertical;overflow:hidden;color:rgb(var(--v-theme-on-surface))}.feature-tags{display:flex;flex-wrap:wrap;gap:6px;min-width:0}.feature-tags>span{font-size:12px;line-height:1.5;border:1px solid rgba(var(--v-theme-on-surface),.14);background:rgba(var(--v-theme-surface),.55);border-radius:999px;padding:3px 11px;max-width:100%;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
.feature-footer{display:flex;align-items:center;justify-content:space-between;gap:12px;flex-wrap:wrap;margin-top:4px}.feature-actions{display:flex;align-items:center;gap:10px;flex-wrap:wrap}.home-discovery .feature-open{display:inline-flex;align-items:center;justify-content:center;gap:8px;min-height:42px;padding:9px 20px;font-size:14px;font-weight:600;color:rgb(var(--v-theme-on-primary));background:rgb(var(--v-theme-primary));border-radius:10px;transition:filter .16s ease,transform .16s ease}.feature-open:hover{filter:brightness(1.06);transform:translateY(-1px)}.home-discovery .feature-secondary{display:inline-flex;align-items:center;justify-content:center;gap:6px;min-height:42px;padding:9px 16px;font-size:14px;font-weight:500;color:rgb(var(--v-theme-on-surface));background:rgba(var(--v-theme-on-surface),.06);border:1px solid rgba(var(--v-theme-on-surface),.14);border-radius:10px;transition:background-color .16s ease,border-color .16s ease}.feature-secondary:hover{background:rgba(var(--v-theme-on-surface),.11);border-color:rgba(var(--v-theme-primary),.45)}.feature-cover{aspect-ratio:5/7;min-width:0;display:flex;justify-content:center;align-items:center;border-radius:10px;overflow:hidden;box-shadow:0 18px 40px rgba(0,0,0,.32);transition:transform .24s ease}.feature-cover:hover{transform:translateY(-2px)}
.feature-controls{display:flex;align-items:center;gap:4px;flex-shrink:0}.slide-position{min-width:36px;text-align:center;font-size:12px;font-variant-numeric:tabular-nums;color:rgb(var(--v-theme-on-surface-variant))}.feature-controls :deep(.v-btn){width:36px;height:36px}.feature-choices{display:none;min-width:0;border-left:1px solid rgba(var(--v-theme-on-surface),.1);padding-left:20px}.feature-choice{display:flex;gap:12px;align-items:center;padding:8px 10px;text-align:left;min-width:0;width:100%;border:1px solid transparent;border-radius:10px;background:transparent;color:inherit;cursor:pointer;transition:background-color .16s ease,border-color .16s ease}.feature-choice:hover{background:rgba(var(--v-theme-on-surface),.05);border-color:rgba(var(--v-theme-on-surface),.1)}.feature-choice:focus-visible{outline:2px solid rgb(var(--v-theme-primary));outline-offset:3px}.choice-cover{display:flex;align-items:center;justify-content:center;width:44px;height:62px;flex-shrink:0;border-radius:5px;overflow:hidden;box-shadow:0 4px 12px rgba(0,0,0,.24)}.choice-copy{flex:1;min-width:0}.choice-copy strong{font-family:var(--font-serif,serif);font-size:13.5px;line-height:1.45;font-weight:600;overflow-wrap:anywhere;display:-webkit-box;-webkit-line-clamp:2;-webkit-box-orient:vertical;overflow:hidden}.choice-copy>span{display:block;margin-top:4px;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;font-size:12px;color:rgb(var(--v-theme-on-surface-variant))}.choice-arrow{opacity:.45;flex-shrink:0}
@container(min-width:1100px){.feature-inner.has-alternatives{grid-template-columns:minmax(0,1fr) 288px;gap:clamp(32px,4cqi,64px)}.feature-choices{display:grid;gap:6px}}
.feature-choice.is-active{border-color:rgba(var(--v-theme-primary),.45);background:rgba(var(--v-theme-primary),.1)}
@container(max-width:500px){.feature-main{grid-template-columns:100px minmax(0,1fr);gap:16px}.feature-cover{grid-column:1;grid-row:1}.feature-details{display:contents}.feature-copy{grid-column:2;grid-row:1}.feature-copy h2{font-size:22px}.feature-author{font-size:13px;margin-top:8px}.feature-summary,.feature-tags,.feature-footer{grid-column:1/-1}.feature-summary{-webkit-line-clamp:3;font-size:13px}.feature-facts{gap:4px 10px;font-size:11px;margin-top:8px}.feature-footer{gap:8px}.home-discovery .feature-open,.home-discovery .feature-secondary{padding:8px 13px;font-size:13px;min-height:38px}}
.home-types{display:flex;flex-wrap:wrap;gap:12px;margin:20px 0}
@media(min-width:960px){.home-types{display:none}}
.home-types a{display:flex;align-items:center;gap:12px;padding:12px 16px;background:rgb(var(--v-theme-surface));border:1px solid rgba(var(--v-border-color),var(--v-border-opacity));border-radius:12px;min-width:160px;max-width:100%;font-size:14px}.home-types a:hover{border-color:rgb(var(--v-theme-primary))}.home-types a span{flex:1;min-width:0;overflow-wrap:anywhere}
.home-recent{margin:28px 0}.home-recent h2,.all-content-heading{font-family:var(--font-serif,serif);font-size:20px;font-weight:600;letter-spacing:-.01em;margin:28px 0 14px}.recent-rail{display:flex;gap:18px;overflow-x:auto;overscroll-behavior-x:contain;padding:4px 4px 12px;scroll-snap-type:x proximity;scrollbar-width:thin}.recent-item{flex:0 0 132px;min-width:0;scroll-snap-align:start}.recent-cover{height:182px;display:flex;align-items:center;justify-content:center;margin-bottom:10px}.recent-cover img{max-width:100%;max-height:100%;object-fit:contain;border-radius:4px}.recent-title,.recent-author,.recent-date{display:block;font-size:12px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;line-height:1.8}.recent-title{font-size:14px;font-weight:550}.recent-author,.recent-date{color:rgb(var(--v-theme-on-surface-variant))}
@media(max-width:600px){.home-feature{padding:18px 16px;border-radius:14px}.home-types{gap:8px;margin:16px 0}.home-types a{min-width:0;flex:1;padding:12px}.recent-item{flex-basis:112px}.recent-cover{height:156px}.home-recent{margin:22px 0}}
@media(prefers-reduced-motion:reduce){*{scroll-behavior:auto}}
</style>

<style scoped>
.home-reading{margin:28px 0 6px}
.home-reading h2{font-family:var(--font-serif,serif);font-size:19px;margin:0;font-weight:600;letter-spacing:-.01em}
.reading-rail{display:flex;gap:14px;overflow-x:auto;padding:2px 2px 10px;scrollbar-width:thin}
.reading-card{display:flex;align-items:center;gap:14px;flex:0 0 288px;padding:10px 14px 10px 10px;border:1px solid rgba(var(--v-border-color),var(--v-border-opacity));border-radius:14px;background:rgb(var(--v-theme-surface));color:inherit;text-decoration:none;transition:transform .18s ease,border-color .18s ease,box-shadow .18s ease}
.reading-card:hover{border-color:rgba(var(--v-theme-primary),.6);transform:translateY(-2px);box-shadow:0 10px 24px rgba(0,0,0,.18)}
.reading-poster{position:relative;width:54px;height:76px;border-radius:7px;overflow:hidden;flex-shrink:0;box-shadow:0 4px 12px rgba(0,0,0,.28)}
.reading-play-badge{position:absolute;inset:0;display:grid;place-items:center;background:rgba(0,0,0,.38);color:#fff;opacity:0;transition:opacity .16s ease}
.reading-card:hover .reading-play-badge{opacity:1}
.reading-progress-track{position:absolute;left:0;right:0;bottom:0;height:3px;background:rgba(0,0,0,.55)}
.reading-progress-fill{height:100%;background:rgb(var(--v-theme-primary));border-radius:0 2px 2px 0}
.reading-copy{display:flex;flex-direction:column;gap:4px;flex:1;min-width:0}
.reading-copy strong,.reading-pos{overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.reading-copy strong{font-family:var(--font-serif,serif);font-size:14.5px;font-weight:600;line-height:1.3}
.reading-pos{font-size:12px;color:rgb(var(--v-theme-on-surface-variant))}
.reading-meta-pill{display:inline-flex;align-self:flex-start;font-size:10.5px;font-weight:600;letter-spacing:.03em;padding:1px 7px;border-radius:999px;background:rgba(var(--v-theme-primary),.12);color:rgb(var(--v-theme-primary))}
.reading-chevron{opacity:.45;flex-shrink:0;transition:transform .16s ease,opacity .16s ease}
.reading-card:hover .reading-chevron{opacity:1;transform:translateX(2px);color:rgb(var(--v-theme-primary))}
.home-browsing-shortcuts{margin:24px 0}.browsing-shortcuts{display:flex;flex-wrap:wrap;gap:8px}.browsing-shortcuts>a{font-size:13px;padding:6px 14px;border:1px solid rgba(var(--v-theme-on-surface),.14);background:rgb(var(--v-theme-surface));border-radius:999px;max-width:240px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;transition:border-color .15s,color .15s}.browsing-shortcuts>a:hover{border-color:rgb(var(--v-theme-primary));color:rgb(var(--v-theme-primary))}
</style>
