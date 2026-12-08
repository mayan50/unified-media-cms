import {test} from '@playwright/test'
import {appendFile,mkdir} from 'node:fs/promises'

// Only labels/control identities are recorded: never field values, request
// payloads, authorisation headers or source contents.
export function installButtonAuditCapture(){
 if(process.env.CMS_BUTTON_AUDIT!=='1')return
 test.beforeEach(async({page},info)=>{
  const events:unknown[]=[]
  await page.exposeBinding('__cmsAuditEvent',(_source,event:unknown)=>events.push(event))
  await page.addInitScript(()=>{
   const record=(event:Event)=>{
    const target=event.target instanceof Element?event.target:null
    const declared=target?.closest('[data-cms-audit]')
    const control=target?.closest('button,a,input,textarea,select,[role="button"],[role="option"],[role="checkbox"],[role="radio"]')
    if(!declared&&!control)return
    const element=control??declared!
    const name=element.getAttribute('aria-label')??element.getAttribute('title')??(element instanceof HTMLInputElement||element instanceof HTMLTextAreaElement?'':element.textContent?.trim().replace(/\s+/g,' '))??''
    void (window as unknown as {__cmsAuditEvent:(data:unknown)=>Promise<void>}).__cmsAuditEvent({
     route:location.pathname,event:event.type,id:declared?.getAttribute('data-cms-audit')??null,
     tag:element.tagName,name:name.slice(0,160),disabled:element.matches(':disabled,[aria-disabled="true"]'),
    })
   }
   document.addEventListener('click',record,true)
   document.addEventListener('change',record,true)
   document.addEventListener('input',record,true)
   document.addEventListener('keydown',event=>{if(event.key==='Enter'||event.key===' ')record(event)},true)
   const seen=new Set<string>();let scheduled=false
   const observe=()=>{
    scheduled=false
    for(const element of document.querySelectorAll('[data-cms-audit]')){
     if(!element.getClientRects().length)continue
     const input=element.matches('input,select,textarea')?element:element.querySelector('input,select,textarea')
     const isField=input instanceof HTMLInputElement||input instanceof HTMLTextAreaElement||input instanceof HTMLSelectElement
     const name=element.getAttribute('aria-label')??element.querySelector('label')?.textContent?.trim()??(isField?'':element.textContent?.trim().replace(/\s+/g,' '))??''
     const disabled=element.matches(':disabled,[aria-disabled="true"]')||!!input?.matches(':disabled')
     const id=element.getAttribute('data-cms-audit'),key=location.pathname+'|'+id+'|'+name+'|'+disabled
     if(seen.has(key))continue;seen.add(key)
     void (window as unknown as {__cmsAuditEvent:(data:unknown)=>Promise<void>}).__cmsAuditEvent({route:location.pathname,event:'observed',id,tag:element.tagName,name:name.slice(0,160),disabled})
    }
   }
   new MutationObserver(()=>{if(!scheduled){scheduled=true;requestAnimationFrame(observe)}}).observe(document,{childList:true,subtree:true,attributes:true,attributeFilter:['disabled','aria-disabled','class','style']})
  })
  ;(page as unknown as {auditEvents:unknown[]}).auditEvents=events
 })
 test.afterEach(async({page},info)=>{
  const root=process.env.CMS_FULL_BROWSER_ROOT
  if(!root?.startsWith('/tmp/cms-full-browser.'))throw Error('Control audit requires disposable runtime')
  await mkdir(root+'/evidence',{recursive:true})
  await appendFile(root+'/evidence/control-events.jsonl',JSON.stringify({test:info.title,status:info.status,events:(page as unknown as {auditEvents:unknown[]}).auditEvents??[]})+'\n')
 })
}
