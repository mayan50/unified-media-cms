<script setup lang="ts">
import {ref,watch,computed,onBeforeUnmount} from 'vue'
import {useI18n} from 'vue-i18n'
import {getRecordDeletionPreview,deleteRecordSelection,cancelRun,terminateUnstartedTask,terminateRunUnstarted,type RecordDeletionPreview} from '@/api/endpoints'
import {extractApiError} from '@/utils/apiError'
const {t}=useI18n()
const props=defineProps<{kind:'task'|'run',recordId:string}>()
const opened=defineModel<boolean>({default:false})
const emit=defineEmits<{completed:[historyDeleted:boolean]}>()
const preview=ref<RecordDeletionPreview|null>(null),history=ref(true),content=ref('NONE'),originals=ref(false)
const loading=ref(false),busy=ref(false),error=ref(''),failures=ref<string[]>([]),originalsDeleted=ref(0)
const actionBusy=ref(false),actionFeedback=ref(''),actionError=ref('')
const selected=computed(()=>history.value||content.value!=='NONE'||originals.value)
const bodyChoice=computed(()=>props.kind==='task'&&preview.value?.currentVersionAvailable&&(preview.value?.versionCount??0)>1)
/**
 * 弹窗代际 + 原始记录身份双重绑定（2026-11-06 返工，审查 P2 迟到回调）：
 * 关闭/重开或切换记录都会换代；每个异步写回同时校验 generation 与 kind:recordId，
 * 旧弹窗 A 的迟到响应/finally 绝不能写回新弹窗 B 的预览、反馈或忙碌态。
 * 不依赖“关闭后写 ref 无副作用”这一假设——组件实例在 v-dialog 下会被复用。
 */
let generation=0
const currentIdentity=()=>`${props.kind}:${props.recordId}`
function isStale(gen:number,identity:string){return gen!==generation||identity!==currentIdentity()}
type Blocker=
 |{kind:'active',status:string|null}
 |{kind:'arbitration',status:string|null}
 |{kind:'unstarted',count:number}
 |null
/**
 * 受阻分类 —— 与后端 RecordDeletionService 的守卫同源（2026-11-06 返工补 runStatus 维度）：
 * active=运行/任务仍在执行，只能走取消；arbitration=运行待裁决——含选中任务自身 PENDING
 * 但父 Run PENDING_ARBITRATION 的情形（仅看选中任务计数会误判为 unstarted 并撞上后端 409），
 * 复用运行级取消并明示作用范围；unstarted=终态运行内从未开始的任务，走显式结束
 * （不重处理、不调用 AI）。
 */
function blockerOf(p:RecordDeletionPreview):Blocker{
 if(p.runActive||p.runningTaskCount>0)return {kind:'active',status:p.runStatus}
 if(p.runStatus==='PENDING_ARBITRATION'||p.arbitrationTaskCount>0)return {kind:'arbitration',status:p.runStatus}
 if(p.unstartedTaskCount>0)return {kind:'unstarted',count:p.unstartedTaskCount}
 return null
}
const blocker=computed(()=>preview.value?blockerOf(preview.value):null)
const blocked=computed(()=>blocker.value!==null)
function statusLabel(status:string|null){return status?t(`run.status.${status}`):''}
/** 同代际内轻量刷新：不换代、不动 loading，供操作完成后的权威复核与 409 后刷新复用；请求失败抛出由调用方处理。 */
async function refreshPreview(gen:number,identity:string):Promise<RecordDeletionPreview|null>{
 const {data}=await getRecordDeletionPreview(props.kind,props.recordId)
 if(isStale(gen,identity))return null
 preview.value=data
 return data
}
async function load(){
 const gen=++generation,identity=currentIdentity()
 loading.value=true;error.value='';actionError.value='';actionFeedback.value='';preview.value=null
 try{return await refreshPreview(gen,identity)}
 catch(e){if(!isStale(gen,identity))error.value=extractApiError(e,t('common.failed')).message;return null}
 finally{if(!isStale(gen,identity))loading.value=false}
}
watch(opened,value=>{
 if(value){
  generation++
  history.value=true;content.value='NONE';originals.value=false;failures.value=[];originalsDeleted.value=0
  actionFeedback.value='';actionError.value='';error.value='';preview.value=null
  // 旧弹窗的迟到回调已因换代失效：重开时显式复位忙碌态，避免 A 残留的 busy/actionBusy 卡死 B
  busy.value=false;actionBusy.value=false;loading.value=false
  void load()
 }else generation++
})
onBeforeUnmount(()=>{generation++})
/** 取消收敛轮询：显式返回 settled/timed-out，调用方据此决定成功反馈或继续等待，杜绝超时假成功。 */
type SettleOutcome={settled:boolean,preview:RecordDeletionPreview|null}
async function settleCancellation(gen:number,identity:string):Promise<SettleOutcome>{
 const deadline=Date.now()+30000
 while(Date.now()<deadline){
  await new Promise(resolve=>setTimeout(resolve,2000))
  if(isStale(gen,identity))return {settled:false,preview:null}
  let data:RecordDeletionPreview
  try{({data}=await getRecordDeletionPreview(props.kind,props.recordId))}
  catch(e){
   if(isStale(gen,identity))return {settled:false,preview:null}
   actionError.value=extractApiError(e,t('common.failed')).message
   continue
  }
  if(isStale(gen,identity))return {settled:false,preview:null}
  actionError.value=''
  preview.value=data
  if(!data.runActive&&data.runningTaskCount===0)return {settled:true,preview:data}
 }
 return {settled:false,preview:preview.value}
}
async function resolveBlock(){
 const p=preview.value,b=blocker.value
 if(!p||!b||actionBusy.value)return
 const gen=generation,identity=currentIdentity()
 const actionKind=b.kind
 actionBusy.value=true;actionError.value='';actionFeedback.value=''
 try{
  if(actionKind==='unstarted'){
   actionFeedback.value=t('recordDeletion.terminating')
   if(props.kind==='task')await terminateUnstartedTask(props.recordId)
   else await terminateRunUnstarted(p.runId)
  }else{
   actionFeedback.value=t('recordDeletion.cancelling')
   const {data}=await cancelRun(p.runId,{reason:t('recordDeletion.cancelFromDeletion')})
   // 响应返回后先做身份/代际检查：A 关闭、B 打开后迟到的取消响应必须直接退出，
   // 此前不得写停止反馈、进入轮询或触碰忙碌态（2026-11-06 复审 P2 收口）
   if(isStale(gen,identity))return
   if(data.status==='CANCELLING'){
    actionFeedback.value=t('recordDeletion.stopping')
    const outcome=await settleCancellation(gen,identity)
    if(isStale(gen,identity))return
    if(!outcome.settled){
     // 超时不假成功：保留等待/手动刷新反馈；预览仍带阻塞，删除按钮保持禁用
     actionFeedback.value=t('recordDeletion.settlePending')
     return
    }
   }
  }
  if(isStale(gen,identity))return
  // 只有新一轮权威预览确认运行结束、阻塞任务全部收敛，才显示成功；否则继续等待反馈
  const fresh=await refreshPreview(gen,identity)
  if(isStale(gen,identity)||!fresh)return
  if(blockerOf(fresh)!==null){
   actionFeedback.value=t('recordDeletion.settlePending')
   return
  }
  actionFeedback.value=actionKind==='unstarted'?t('recordDeletion.actionDoneTerminate'):t('recordDeletion.actionDoneCancel')
 }catch(e){
  if(!isStale(gen,identity))actionError.value=extractApiError(e,t('common.failed')).message
 }finally{
  // 旧弹窗 A 的迟到 finally 不得解除新弹窗 B 的忙碌态
  if(!isStale(gen,identity))actionBusy.value=false
 }
}
async function confirm(skipOriginals=false){
 if(!preview.value||busy.value||!selected.value||blocked.value)return
 const gen=generation,identity=currentIdentity()
 busy.value=true;error.value=''
 try{
  const {data}=await deleteRecordSelection(props.kind,props.recordId,{token:preview.value.token,history:history.value,content:content.value,originals:skipOriginals?false:originals.value})
  if(isStale(gen,identity))return
  originalsDeleted.value+=data.originalsDeleted
  if(!data.completed){failures.value=data.originalFailures;return}
  opened.value=false;emit('completed',history.value)
 }catch(e){
  if(isStale(gen,identity))return
  const message=extractApiError(e,t('common.failed')).message
  // 冲突说明现场已变化：同代际轻量刷新预览，让受阻原因与可达操作直接呈现；刷新失败也保留主错误
  try{await refreshPreview(gen,identity)}catch{/* 保留删除拒绝原因 */}
  if(!isStale(gen,identity))error.value=message
 }
 finally{if(!isStale(gen,identity))busy.value=false}
}
</script>
<template>
 <v-dialog v-model="opened" :persistent="busy" max-width="540" scrollable><v-card>
  <v-card-title>{{t('dialog.confirmDelete')}}</v-card-title>
  <v-card-text>
   <v-progress-linear v-if="loading" indeterminate/>
   <v-alert v-if="error" type="error" variant="tonal" class="mb-3">{{error}}<v-btn v-if="!busy" variant="text" @click="load">{{t('common.refresh')}}</v-btn></v-alert>
   <v-alert v-if="preview&&blocker&&!failures.length" type="warning" variant="tonal" class="mb-3">
    <p v-if="blocker?.kind==='active'" class="mb-2">{{t('recordDeletion.blockedActive',{status:statusLabel(blocker.status)})}}</p>
    <p v-else-if="blocker?.kind==='arbitration'" class="mb-2">{{t('recordDeletion.blockedArbitration',{status:statusLabel(blocker.status)})}}</p>
    <p v-else class="mb-2">{{t('recordDeletion.blockedUnstarted',{count:blocker?.count})}}</p>
    <p v-if="blocker&&blocker.kind!=='unstarted'&&kind==='task'" class="text-caption mb-2">{{t('recordDeletion.cancelRunScopeTask')}}</p>
    <v-btn v-if="blocker.kind==='unstarted'" color="warning" variant="flat" size="small" :loading="actionBusy" @click="resolveBlock">
     {{t('recordDeletion.terminateUnstarted',{count:blocker.count})}}
    </v-btn>
    <v-btn v-else color="warning" variant="flat" size="small" :loading="actionBusy" @click="resolveBlock">
     {{t('recordDeletion.cancelRun')}}
    </v-btn>
   </v-alert>
   <!-- 反馈独立于受阻告警：阻塞解除后告警卸载，完成/错误反馈仍需可见 -->
   <p v-if="actionFeedback" class="text-caption mt-2 mb-0">{{actionFeedback}}</p>
   <p v-if="actionError" class="text-caption text-error mt-2 mb-0">{{actionError}}</p>
   <template v-if="preview&&!failures.length">
    <p class="text-body-2 mb-3">{{t('recordDeletion.hint',{count:preview.taskCount})}}</p>
    <v-checkbox v-model="history" :disabled="busy" :label="t(kind==='run'?'recordDeletion.runHistory':'recordDeletion.taskHistory')" hide-details density="compact"/>
    <v-radio-group v-if="preview.workCount" v-model="content" :disabled="busy" hide-details density="compact">
     <v-radio value="NONE" :label="t('recordDeletion.keepContent')"/>
     <v-radio v-if="bodyChoice" value="VERSION" :label="t('recordDeletion.currentBody',{name:preview.currentVersionName})"/>
     <v-radio value="WORK" :label="t('recordDeletion.work',{count:preview.workCount})"/>
    </v-radio-group>
    <p v-if="content==='WORK'" class="text-caption text-error">{{preview.workNames.join('、')}} · {{t('recordDeletion.allBodies')}}</p>
    <v-checkbox v-if="preview.taskCount" v-model="originals" :disabled="busy" :label="t('recordDeletion.originals')" hide-details density="compact"/>
    <p v-if="originals" class="text-caption text-error">{{t('recordDeletion.originalHint')}} {{preview.originalNames.join('、')}}</p>
   </template>
   <v-alert v-if="failures.length" type="warning" variant="tonal">
    <p>{{t('recordDeletion.originalFailed',{count:originalsDeleted})}}</p>
    <ul class="failure-list"><li v-for="(failure,index) in failures" :key="index">{{failure}}</li></ul>
    <p>{{t('recordDeletion.continueHint')}}</p>
   </v-alert>
  </v-card-text>
  <v-card-actions><v-spacer/><v-btn :disabled="busy" @click="opened=false">{{t('common.cancel')}}</v-btn>
   <v-btn v-if="failures.length" color="error" :loading="busy" :disabled="!history&&content==='NONE'" @click="confirm(true)">{{t('recordDeletion.continueWithoutOriginals')}}</v-btn>
   <v-btn v-else color="error" :loading="busy" :disabled="loading||!preview||!selected||blocked" @click="confirm()">{{t('dialog.confirmDelete')}}</v-btn>
  </v-card-actions>
 </v-card></v-dialog>
</template>
<style scoped>.failure-list{padding-left:20px;max-height:160px;overflow:auto;margin:12px 0;overflow-wrap:anywhere}</style>
