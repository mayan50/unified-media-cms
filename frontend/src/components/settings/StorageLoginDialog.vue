<script setup lang="ts">
import {ref,watch,onBeforeUnmount} from 'vue'
import {useI18n} from 'vue-i18n'
import api from '../../api'
import {extractApiError} from '../../utils/apiError'

const props=defineProps<{modelValue:boolean;providerType:string;nodeId:string|null;method:'qr'|'cookie';scanHint?:string|null}>()
const emit=defineEmits<{ 'update:modelValue':[boolean]; authorized:[{id:string;account:string;expiresAt:string}] }>()
interface LoginView {id:string;state:'WAITING'|'SCANNED'|'AUTHORIZED'|'EXPIRED'|'CANCELLED';account:string|null;qrAvailable:boolean;expiresAt:string}
const {t}=useI18n()
const input=ref(''),view=ref<LoginView|null>(null),error=ref(''),busy=ref(false)
let timer:ReturnType<typeof setTimeout>|undefined,sequence=0,accepted=false
function cancel(id:string){void api.delete(`/storage-login/${id}`).catch(()=>undefined)}
function stop(){++sequence;clearTimeout(timer);if(view.value&&!accepted)cancel(view.value.id);view.value=null;input.value='';busy.value=false;accepted=false}
function accept(value:LoginView){
  if(value.state==='AUTHORIZED'&&value.account){accepted=true;emit('authorized',{id:value.id,account:value.account,expiresAt:value.expiresAt});emit('update:modelValue',false);return true}
  return false
}
async function poll(current:number){
  if(current!==sequence||!view.value||!props.modelValue)return
  try{
    const {data}=await api.post<LoginView>(`/storage-login/${view.value.id}/poll`,undefined,{timeout:40000})
    if(current!==sequence)return
    view.value=data;if(accept(data))return
    if(data.state==='EXPIRED'||data.state==='CANCELLED')return
    timer=setTimeout(()=>void poll(current),2500)
  }catch(e:unknown){if(current===sequence)error.value=extractApiError(e,t('storageLogin.failed')).message}
}
async function start(value:string){
  if(busy.value)return
  stop();const current=sequence;busy.value=true;error.value=''
  // stop clears the previous input; preserve only the new user-provided value for this request.
  try{
    const {data}=await api.post<LoginView>('/storage-login',{providerType:props.providerType,method:props.method,input:value,nodeId:props.nodeId})
    if(current!==sequence||!props.modelValue){cancel(data.id);return}
    view.value=data;if(accept(data))return
    timer=setTimeout(()=>void poll(current),2500)
  }catch(e:unknown){if(current===sequence)error.value=extractApiError(e,t('storageLogin.failed')).message}
  finally{if(current===sequence)busy.value=false}
}
function submit(){void start(input.value)}
watch(()=>props.modelValue,open=>{if(open){error.value='';input.value='';if(props.method==='qr')submit()}else stop()})
onBeforeUnmount(stop)
</script>

<template>
  <v-dialog :model-value="modelValue" max-width="410" @update:model-value="emit('update:modelValue',$event)">
    <v-card>
      <v-card-title>{{method==='qr'?t('storageLogin.scan'):t('storageLogin.cookie')}}</v-card-title>
      <v-card-text class="storage-login-body">
        <template v-if="method==='cookie'">
          <v-text-field v-model="input" label="Cookie" type="password" autocomplete="new-password" hide-details :disabled="busy" @keydown.enter="submit"/>
          <v-btn color="primary" :loading="busy" :disabled="!input.trim()||busy" @click="submit">{{t('storageLogin.connect')}}</v-btn>
        </template>
        <template v-else>
          <v-progress-circular v-if="busy" indeterminate color="primary" class="align-self-center"/>
          <img v-if="view?.qrAvailable&&!error" :src="`/api/storage-login/${view.id}/qr`" :alt="t('storageLogin.qrAlt')" width="240" height="240" class="storage-login-qr"/>
          <div v-if="view&&!error" class="text-center">{{t(`storageLogin.${view.state.toLowerCase()}`)}}</div>
          <p v-if="scanHint" class="text-caption text-medium-emphasis">{{scanHint}}</p>
          <v-btn v-if="!busy&&(error||view?.state==='EXPIRED'||view?.state==='CANCELLED')" variant="tonal" @click="submit">{{t('storageLogin.retry')}}</v-btn>
        </template>
        <v-alert v-if="error" type="error" variant="tonal" density="compact">{{error}}</v-alert>
      </v-card-text>
      <v-card-actions><v-spacer/><v-btn @click="emit('update:modelValue',false)">{{t('common.close')}}</v-btn></v-card-actions>
    </v-card>
  </v-dialog>
</template>
<style scoped>
.storage-login-body{display:flex;flex-direction:column;gap:16px;padding-top:8px!important}
.storage-login-qr{align-self:center;background:#fff;border-radius:8px;max-width:100%;object-fit:contain}
</style>
