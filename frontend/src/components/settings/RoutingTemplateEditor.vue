<script setup lang="ts">
import {computed,nextTick,ref,watch} from 'vue'
import {useI18n} from 'vue-i18n'
/**
 * 路径模板编辑器：文本编辑 + 旁侧变量标签 + 补全。
 * 不做第二套模板渲染器：效果与语法错误仍由父组件的 /storage-routings/preview 服务端引擎给出。
 * 插入走 textarea 原生 insertText，保留浏览器撤销栈；条件/过滤器/表达式始终是可直接编辑的文本。
 */
type Variable={name:string;scope:string;type:string}
const props=defineProps<{
  modelValue:string
  variables:Variable[]
  presets:string[]
  disabled?:boolean
}>()
const emit=defineEmits<{'update:modelValue':[value:string]}>()
const {t}=useI18n()

const field=ref<{$el:HTMLElement}|null>(null)
const variableSearch=ref('')
const touched=ref(false)
/** 点击／拖拽旁侧变量前的光标快照：失焦后 DOM 选区可能被重渲染清成 0。 */
const lastRange=ref<{start:number;end:number}|null>(null)
const completion=ref<{start:number;end:number;query:string;index:number}|null>(null)
const initial=props.modelValue
const presetKey=(template:string)=>props.presets.findIndex(p=>p===template)
const activePreset=ref(presetKey(initial)>=0?`e${presetKey(initial)}`:'custom')
const customDraft=ref(initial)
let lastWritten=initial
/** 插入前快照：Ctrl/⌘+Z 精确撤销本次变量插入，不依赖浏览器快捷键行为。 */
const undoStack=ref<Array<{value:string;start:number;end:number}>>([])
let ownInsertPending=false
let applyingInsert=false

const presetItems=computed(()=>[
  {title:t('routingRules.custom'),value:'custom'},
  ...props.presets.map((_,index)=>({title:t(`routingRules.examples.e${index}`),value:`e${index}`}))
])
const visibleVariables=computed(()=>{
  const q=(variableSearch.value??'').trim().toLocaleLowerCase()
  return props.variables.filter(v=>{
    if(!q)return true
    const group=t(`routingRules.groups.${v.scope}`).toLocaleLowerCase()
    const listTag=v.type==='list'?'列表 list':''
    return v.name.toLocaleLowerCase().includes(q)
      ||variableLabel(v.name).toLocaleLowerCase().includes(q)
      ||group.includes(q)
      ||listTag.includes(q)
  })
})
const groupedVariables=computed(()=>{
  const order:string[]=[]
  const map=new Map<string,Variable[]>()
  for(const v of visibleVariables.value){
    const key=v.scope||'common'
    if(!map.has(key)){order.push(key);map.set(key,[])}
    map.get(key)!.push(v)
  }
  return order.map(scope=>({scope,label:t(`routingRules.groups.${scope}`),items:map.get(scope)!}))
})
/** 保存开始时收起已展开的候选：disabled 后 textarea 不再触发 keyup，候选否则会残留在屏幕上。 */
watch(()=>props.disabled,off=>{if(off)completion.value=null})
const completionItems=computed(()=>{
  if(!completion.value)return []
  const q=completion.value.query.toLocaleLowerCase()
  return props.variables.filter(v=>!q||v.name.toLocaleLowerCase().includes(q)||variableLabel(v.name).toLocaleLowerCase().includes(q)).slice(0,8)
})
function variableLabel(name:string){return t(`routingRules.vars.${name.split('.').pop()}`)}
function textarea():HTMLTextAreaElement|null{return field.value?.$el?.querySelector('textarea')??null}
function currentValue():string{return textarea()?.value??props.modelValue}
function rememberCaret(){
  const el=textarea()
  if(!el)return
  touched.value=true
  lastRange.value={start:Math.min(el.selectionStart,el.value.length),end:Math.min(el.selectionEnd,el.value.length)}
}
function caret():{start:number;end:number}{
  const el=textarea(),value=currentValue()
  // 仍聚焦在编辑区时直接读真实选区；点击旁侧标签失焦后用按下时的快照。
  if(el&&document.activeElement===el)
    return {start:Math.min(el.selectionStart,value.length),end:Math.min(el.selectionEnd,value.length)}
  const saved=lastRange.value
  if(saved)return {start:Math.min(saved.start,value.length),end:Math.min(saved.end,value.length)}
  if(el&&touched.value&&(el.selectionStart!==0||el.selectionEnd!==0))
    return {start:Math.min(el.selectionStart,value.length),end:Math.min(el.selectionEnd,value.length)}
  return {start:value.length,end:value.length}
}

const draft=computed({
  get:()=>props.modelValue,
  set:(value:string)=>{
    touched.value=true
    lastWritten=value
    // 用户继续手打后，后续撤销交回浏览器原生栈，不再用插入快照覆盖。
    if(!applyingInsert){ownInsertPending=false;undoStack.value=[]}
    emit('update:modelValue',value)
    // 外部（含原生输入）改动草稿即视为自定义，保留可恢复的草稿。
    customDraft.value=value
    activePreset.value=presetKey(value)>=0?`e${presetKey(value)}`:'custom'
    updateCompletion()
  }
})
function write(value:string){lastWritten=value;emit('update:modelValue',value)}
// 父组件（AI 草稿采用等）直接改 v-model 时，同步预设/自定义状态，不覆盖草稿。
watch(()=>props.modelValue,value=>{
  if(value===lastWritten)return
  lastWritten=value
  customDraft.value=value
  activePreset.value=presetKey(value)>=0?`e${presetKey(value)}`:'custom'
  void nextTick(updateCompletion)
})
function choosePreset(key:string){
  if(key==='custom'){
    activePreset.value='custom'
    write(customDraft.value)
  }else{
    const index=Number(key.slice(1))
    const template=props.presets[index]
    if(template===undefined)return
    // 切到预设前先保存当前自定义草稿，切回“自定义”可恢复。
    if(activePreset.value==='custom')customDraft.value=currentValue()
    activePreset.value=key
    write(template)
  }
  completion.value=null
  void nextTick(()=>{const el=textarea();if(el){const end=el.value.length;el.setSelectionRange(end,end);lastRange.value={start:end,end:end}}})
}

/** 未闭合表达式：不粗暴给任意字符串加斜杠，也不破坏正在编辑的条件。 */
function unfinished(before:string):{kind:'variable'|'tag';open:number}|null{
  const openVar=before.lastIndexOf('{{'),openTag=before.lastIndexOf('{%')
  if(openVar>=0&&before.indexOf('}}',openVar)<0)return {kind:'variable',open:openVar}
  if(openTag>=0&&before.indexOf('%}',openTag)<0)return {kind:'tag',open:openTag}
  return null
}
function needsBefore(before:string):boolean{
  if(!before||before.endsWith('/')||unfinished(before))return false
  // 只在普通目录片段（闭合变量或普通字面）后补分隔符；%} 条件块不补。
  return /(?:\}\}|[^\s/{}%])\s*$/.test(before)
}
function needsAfter(after:string):boolean{
  if(!after||after.startsWith('/')||/^\s*\}/.test(after)||/^\s*\{%/.test(after))return false
  return /^\s*(?:\{\{|[^\s/{}%])/.test(after)
}
function buildInsert(value:string,start:number,end:number,name:string):{start:number;end:number;text:string;caret:number}{
  let from=start
  const before=value.slice(0,start),after=value.slice(end)
  const open=unfinished(before)
  if(open?.kind==='variable')from=open.open           // 正在写 {{ 时整段替换为完整变量
  else if(open?.kind==='tag')return {start,end,text:name,caret:start+name.length} // 条件内只补名称
  const head=value.slice(0,from),tail=value.slice(end)
  const token=`{{${name}}}`
  const pre=needsBefore(head)?'/':'',post=needsAfter(tail)?'/':''
  const text=pre+token+post
  return {start:from,end,text,caret:from+pre.length+token.length}
}
/** 原生 insertText 保留 Ctrl/⌘+Z 撤销；不可用时退回字符串写入。 */
function applyInsert(start:number,end:number,text:string,caretPos:number){
  const el=textarea(),value=currentValue()
  touched.value=true
  undoStack.value.push({value,start,end})
  ownInsertPending=true
  let inserted=false
  if(el){
    el.focus();el.setSelectionRange(start,end)
    applyingInsert=true
    try{inserted=typeof document.execCommand==='function'&&document.execCommand('insertText',false,text)}catch{inserted=false}
    finally{applyingInsert=false}
  }
  if(inserted){
    el?.setSelectionRange(caretPos,caretPos)
    lastWritten=el?.value??value.slice(0,start)+text+value.slice(end)
  }else{
    write(value.slice(0,start)+text+value.slice(end))
    void nextTick(()=>{const node=textarea();if(node){node.setSelectionRange(caretPos,caretPos);node.focus()}})
  }
  lastRange.value={start:caretPos,end:caretPos}
  completion.value=null
}
function insertVariable(name:string){
  // 保存中（父组件置 disabled）不允许插入，避免提交期间改写草稿。
  if(props.disabled)return
  const value=currentValue(),{start,end}=caret()
  const plan=buildInsert(value,start,end,name)
  applyInsert(plan.start,plan.end,plan.text,plan.caret)
}

// === 补全：输入 {{ 或变量前缀时出现，方向键/Enter/Escape 均可操作 ===
function updateCompletion(){
  // 保存中（父组件置 disabled）不再计算候选，已展开的候选也要收起：
  // 否则提交期间点击候选仍会改写正在提交的草稿。
  if(props.disabled){completion.value=null;return}
  const el=textarea()
  if(!el||!touched.value){completion.value=null;return}
  const value=el.value,pos=Math.min(el.selectionStart,value.length),before=value.slice(0,pos)
  if(el.selectionStart!==el.selectionEnd){completion.value=null;return}
  if(unfinished(before)?.kind==='tag'){completion.value=null;return}
  const braced=before.match(/\{\{([^{}]*)$/)
  const bare=before.match(/(?:^|[\s/({])([A-Za-z][\w.]*)$/)
  let start:number,query:string
  if(braced){start=pos-braced[1].length-2;query=braced[1]}
  else if(bare&&bare[1].length>=2){start=pos-bare[1].length;query=bare[1]}
  else{completion.value=null;return}
  const q=query.toLocaleLowerCase()
  const matches=props.variables.filter(v=>!q||v.name.toLocaleLowerCase().includes(q)||variableLabel(v.name).toLocaleLowerCase().includes(q)).slice(0,8)
  if(!matches.length){completion.value=null;return}
  const previous=completion.value
  const same=previous&&previous.start===start&&previous.query===query
  completion.value={start,end:pos,query,index:same?Math.min(previous!.index,matches.length-1):0}
}
function onEdit(raw?:Event){
  touched.value=true
  // Escape 只关闭候选；随后的 keyup 不能把它重新打开。
  if((raw as KeyboardEvent|undefined)?.key==='Escape'){completion.value=null;return}
  updateCompletion()
}
function onKeydown(raw:Event){
  const event=raw as KeyboardEvent
  if((event.ctrlKey||event.metaKey)&&event.key.toLowerCase()==='z'&&!event.shiftKey
     &&ownInsertPending&&undoStack.value.length){
    const snapshot=undoStack.value.pop()!
    event.preventDefault();event.stopPropagation()
    ownInsertPending=false
    write(snapshot.value)
    lastRange.value={start:snapshot.start,end:snapshot.end}
    completion.value=null
    void nextTick(()=>{const el=textarea();if(el){el.focus();el.setSelectionRange(snapshot.start,snapshot.end)}})
    return
  }
  if(!completion.value||!completionItems.value.length)return
  // 补全键不能被 v-dialog 接管：Escape 只关候选，不能把整个编辑器关掉。
  if(['ArrowDown','ArrowUp','Enter','Escape'].includes(event.key))event.stopPropagation()
  const total=completionItems.value.length
  if(event.key==='ArrowDown'){event.preventDefault();completion.value={...completion.value,index:(completion.value.index+1)%total}}
  else if(event.key==='ArrowUp'){event.preventDefault();completion.value={...completion.value,index:(completion.value.index-1+total)%total}}
  else if(event.key==='Enter'){event.preventDefault();const item=completionItems.value[completion.value.index];if(item)chooseCompletion(item.name)}
  else if(event.key==='Escape'){event.preventDefault();completion.value=null}
}
function chooseCompletion(name:string){
  // 保存中不允许写入：候选展开时恰好开始保存的场景也要拦住。
  if(props.disabled)return
  const state=completion.value
  if(!state)return
  const value=currentValue()
  const head=value.slice(0,state.start),tail=value.slice(state.end)
  const token=`{{${name}}}`
  const pre=needsBefore(head)?'/':'',post=needsAfter(tail)?'/':''
  applyInsert(state.start,state.end,pre+token+post,state.start+pre.length+token.length)
}

// === 拖入编辑区指定位置：镜像节点复用浏览器真实文本布局（软换行、中文宽度均按实际渲染），二分定位光标 ===
/**
 * 旧实现按“屏幕行 × 等宽字符”估算列号，软换行后第二视觉行会映射回第一逻辑行、
 * 中文宽度也估不准。这里把 textarea 的样式复制到镜像节点，让浏览器自己排版，
 * 光标点随下标单调不减（先 top 后 left），对落点二分查找。
 */
function caretFromPoint(raw:Event):number|null{
  const event=raw as DragEvent
  const el=textarea();if(!el)return null
  const value=el.value
  if(!value.length)return 0
  const rect=el.getBoundingClientRect()
  const style=getComputedStyle(el)
  const mirror=document.createElement('div')
  const drop={top:event.clientY,left:event.clientX}
  try{
    mirror.style.position='fixed'
    mirror.style.visibility='hidden'
    mirror.style.pointerEvents='none'
    mirror.style.left=`${rect.left}px`
    mirror.style.top=`${rect.top}px`
    // clientWidth 含内边距、不含边框与滚动条，与文本实际可用宽度一致。
    mirror.style.width=`${el.clientWidth}px`
    mirror.style.boxSizing=style.boxSizing
    mirror.style.paddingTop=style.paddingTop
    mirror.style.paddingRight=style.paddingRight
    mirror.style.paddingBottom=style.paddingBottom
    mirror.style.paddingLeft=style.paddingLeft
    mirror.style.borderTopWidth=style.borderTopWidth
    mirror.style.borderRightWidth=style.borderRightWidth
    mirror.style.borderBottomWidth=style.borderBottomWidth
    mirror.style.borderLeftWidth=style.borderLeftWidth
    mirror.style.font=`${style.fontStyle} ${style.fontVariant} ${style.fontWeight} ${style.fontSize} ${style.fontFamily}`
    mirror.style.lineHeight=style.lineHeight
    mirror.style.letterSpacing=style.letterSpacing
    mirror.style.whiteSpace=style.whiteSpace||'pre-wrap'
    mirror.style.overflowWrap=style.overflowWrap||'break-word'
    mirror.style.wordBreak=style.wordBreak
    mirror.style.tabSize=style.tabSize
    mirror.style.textAlign=style.textAlign
    // 镜像锚定在 textarea 边框盒原点，再按其内部滚动平移，使文本坐标系与所见一致。
    mirror.style.transform=`translate(${-el.scrollLeft}px,${-el.scrollTop}px)`
    document.body.appendChild(mirror)
    // 镜像必须渲染“前缀 + 标记 + 后缀”的完整文本：浏览器按整词断行，
    // 只渲染前缀会让后续单词的宽度不参与换行判断，含空格的行落点会偏到下一行。
    const marker=document.createElement('span')
    const pointAt=(index:number):{top:number;left:number;height:number}=>{
      mirror.replaceChildren(
        document.createTextNode(value.slice(0,index)),
        marker,
        document.createTextNode(value.slice(index)))
      const box=marker.getBoundingClientRect()
      if(box.top||box.left)return {top:box.top,left:box.left,height:box.height}
      const origin=mirror.getBoundingClientRect()
      return {top:origin.top+marker.offsetTop,left:origin.left+marker.offsetLeft,
        height:box.height||parseFloat(style.fontSize)||15}
    }
    // 行号判定：marker 盒中点≈行带中点。不能拿 marker 顶部直接比落点 Y——
    // 同一视觉行内 marker 顶部恒低于行中段落点，会让整行索引都误判为“在落点之前”。
    const contentTop=rect.top+(parseFloat(style.paddingTop)||0)
    const rowHeight=parseFloat(style.lineHeight)||(parseFloat(style.fontSize)*1.25)||20
    const dropRow=Math.max(0,Math.floor((drop.top-contentTop)/rowHeight))
    let lo=0,hi=value.length
    while(lo<hi){
      const mid=Math.ceil((lo+hi)/2)
      const point=pointAt(mid)
      const row=Math.round((point.top+point.height/2-contentTop-rowHeight/2)/rowHeight)
      if(row<dropRow||(row===dropRow&&point.left<=drop.left+0.5))lo=mid
      else hi=mid-1
    }
    return lo
  }finally{mirror.remove()}
}
function onDragStart(raw:Event,name:string){
  const event=raw as DragEvent
  if(props.disabled){event.preventDefault();return}
  if(!event.dataTransfer)return
  event.dataTransfer.setData('text/x-cms-variable',name)
  event.dataTransfer.setData('text/plain',`{{${name}}}`)
  event.dataTransfer.effectAllowed='copy'
}
function onDragOver(raw:Event){
  const event=raw as DragEvent
  if(props.disabled)return
  const el=textarea();if(!el)return
  event.preventDefault()
  if(event.dataTransfer)event.dataTransfer.dropEffect='copy'
  const pos=caretFromPoint(raw)
  if(pos!==null){touched.value=true;el.focus();el.setSelectionRange(pos,pos);lastRange.value={start:pos,end:pos}}
}
function onDrop(raw:Event){
  const event=raw as DragEvent
  if(props.disabled)return
  // Vuetify 可能把同一监听器同时挂到根节点与内部 textarea；同一事件只处理一次。
  if(event.defaultPrevented)return
  event.preventDefault()
  const name=event.dataTransfer?.getData('text/x-cms-variable')
  if(name)insertVariable(name)
  completion.value=null
}
defineExpose({insertVariable})
</script>
<template>
 <div class="routing-editor" data-testid="routing-template-editor">
  <v-select :model-value="activePreset" :items="presetItems" :label="t('routingRules.preset')" density="compact" hide-details
   :disabled="disabled" data-testid="routing-preset" @update:model-value="choosePreset($event)" />
  <div class="routing-editor-stack">
   <div class="routing-editor-main">
    <v-textarea ref="field" v-model="draft" :disabled="disabled" :label="t('routingRules.template')" rows="2" auto-grow
     data-testid="routing-template" hide-details
     @focusin="onEdit($event)" @click="onEdit($event)" @keyup="onEdit($event)" @keydown="onKeydown"
     @dragover="onDragOver" @drop="onDrop" />
    <div v-if="completion&&completionItems.length&&!disabled" class="routing-completion" role="listbox" data-testid="routing-completion">
     <button v-for="(item,index) in completionItems" :key="item.name" type="button" role="option"
      :aria-selected="index===completion.index" :class="{active:index===completion.index}"
      :data-testid="`routing-completion-${item.name}`" @mousedown.prevent="chooseCompletion(item.name)">
      <span>{{variableLabel(item.name)}}</span><code>{{item.name}}</code>
     </button>
     <p>{{t('routingRules.completionHint')}}</p>
    </div>
   </div>
   <slot name="after-template" />
   <aside class="routing-variable-panel" :aria-label="t('routingRules.variablePanel')">
    <div class="routing-variable-head">
     <span class="routing-variable-title">可用变量 · <span class="routing-variable-sub">点击或拖入光标处，输入 <code>{{'{{'}}</code> 可补全</span></span>
     <v-text-field v-model="variableSearch" placeholder="查找变量或分类" prepend-inner-icon="mdi-magnify"
      density="compact" variant="outlined" hide-details clearable class="routing-variable-search" data-testid="routing-variable-search" :disabled="disabled" @click:clear="variableSearch=''" />
    </div>
    <div v-if="groupedVariables.length" class="routing-variable-groups">
     <div v-for="group in groupedVariables" :key="group.scope" class="routing-var-group">
      <span class="routing-var-group-label">{{group.label}}</span>
      <div class="routing-variable-chips">
       <button v-for="v in group.items" :key="v.name" type="button" class="routing-var-chip" draggable="true"
        :disabled="disabled"
        :data-testid="`routing-var-${v.name}`"
        :title="v.type==='list'?`${v.name} · ${group.label} · ${t('routingRules.listValue')}（建议配合 | first 或 | join 使用）`:`${v.name} · ${group.label}`"
        :aria-label="t('routingRules.insertVariable',{name:variableLabel(v.name),code:v.name})"
        @mousedown="rememberCaret" @click="insertVariable(v.name)" @dragstart="onDragStart($event,v.name)">
        <span class="routing-var-label"><v-icon icon="mdi-plus" size="11" aria-hidden="true"/>{{variableLabel(v.name)}}</span>
        <code>{{v.name}}</code>
        <span v-if="v.type==='list'" class="routing-var-list-tag">列表</span>
       </button>
      </div>
     </div>
    </div>
    <span v-else class="routing-variable-empty">{{t('routingRules.noVariables')}}</span>
   </aside>
  </div>
 </div>
</template>
<style scoped>
.routing-editor{display:flex;flex-direction:column;gap:12px;min-width:0}
.routing-editor-stack{display:flex;flex-direction:column;gap:10px;min-width:0}
.routing-editor-main{position:relative;min-width:0}
.routing-editor-main :deep(textarea){font-family:ui-monospace,SFMono-Regular,Menlo,Consolas,"Liberation Mono",monospace;font-size:13px;line-height:22px}
.routing-completion{position:absolute;z-index:8;left:0;right:0;top:100%;margin-top:2px;max-height:220px;overflow:auto;padding:6px;border-radius:6px;border:1px solid rgba(var(--v-theme-on-surface),.18);background:rgb(var(--v-theme-surface));box-shadow:0 6px 18px rgba(0,0,0,.18)}
.routing-completion button{display:flex;width:100%;align-items:center;justify-content:space-between;gap:10px;padding:6px 8px;border:0;border-radius:4px;background:transparent;color:rgb(var(--v-theme-on-surface));font-size:12px;text-align:left;cursor:pointer}
.routing-completion button.active,.routing-completion button:hover{background:rgba(var(--v-theme-primary),.14)}
.routing-completion code{font-size:11px;white-space:nowrap}
.routing-completion p{margin:4px 8px 2px;font-size:11px;color:rgb(var(--v-theme-on-surface-variant))}
.routing-variable-panel{min-width:0;padding:12px 14px;border-radius:8px;border:1px solid rgb(var(--v-theme-border-color));background:rgba(var(--v-theme-on-surface),.025)}
.routing-variable-head{display:flex;align-items:center;justify-content:space-between;gap:10px;flex-wrap:wrap;margin-bottom:10px}
.routing-variable-title{font-size:12.5px;font-weight:600;color:rgb(var(--v-theme-on-surface))}
.routing-variable-sub{font-weight:400;font-size:11.5px;color:rgb(var(--v-theme-on-surface-variant))}
.routing-variable-sub code{font-family:var(--font-mono,monospace);font-size:11px;padding:0 3px}
.routing-variable-search{flex:0 0 210px;max-width:230px}
.routing-variable-groups{display:flex;flex-direction:column;gap:8px}
.routing-var-group{display:grid;grid-template-columns:64px minmax(0,1fr);gap:10px;align-items:start}
.routing-var-group-label{font-size:11px;font-weight:500;color:rgb(var(--v-theme-on-surface-variant));opacity:.78;padding-top:5px;white-space:nowrap}
.routing-variable-chips{display:flex;flex-wrap:wrap;gap:6px}
.routing-var-chip{display:inline-flex;align-items:center;gap:5px;max-width:100%;padding:4px 8px;border:1px solid rgba(var(--v-theme-on-surface),.14);border-radius:6px;background:rgb(var(--v-theme-surface));color:rgb(var(--v-theme-on-surface));font-size:11.5px;line-height:1.25;text-align:left;cursor:grab;transition:border-color .14s,background .14s}
.routing-var-chip:hover{border-color:rgb(var(--v-theme-primary));background:rgba(var(--v-theme-primary),.08)}
.routing-var-chip:active{cursor:grabbing}
.routing-var-chip:disabled{opacity:.45;cursor:not-allowed;border-color:rgba(var(--v-theme-on-surface),.1);background:rgb(var(--v-theme-surface))}
.routing-var-label{display:inline-flex;align-items:center;gap:3px;font-weight:500;white-space:nowrap}
.routing-var-chip code{font-size:10.5px;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;color:rgb(var(--v-theme-on-surface-variant));opacity:.75}
.routing-var-list-tag{font-size:10px;line-height:1;padding:2px 4px;border-radius:4px;background:rgba(var(--v-theme-primary),.14);color:rgb(var(--v-theme-primary));font-weight:600;white-space:nowrap}
.routing-variable-empty{font-size:11px;color:rgb(var(--v-theme-on-surface-variant))}
@media(max-width:600px){.routing-variable-search{flex:1 1 100%;max-width:none}.routing-var-group{grid-template-columns:1fr;gap:4px}.routing-var-group-label{padding-top:0}.routing-completion{position:static;margin-top:6px}}
</style>
