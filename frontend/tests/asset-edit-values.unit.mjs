import { readFileSync } from 'node:fs'
import { createRequire } from 'node:module'
import { test } from 'node:test'
import assert from 'node:assert/strict'

// Execute the actual form composable; the API boundary captures its submitted JSON.
const require=createRequire(import.meta.url),ts=require('typescript')
function editor() {
  const writes=[]
  const endpoints={scrapeSources:async()=>({data:[]}),updateAssetFull:async(id,payload)=>writes.push(JSON.parse(JSON.stringify(payload))),setAutomationLock:async()=>{}}
  const module={exports:{}}
  const code=ts.transpileModule(readFileSync(new URL('../src/composables/useAssetEdit.ts',import.meta.url),'utf8'),{compilerOptions:{module:ts.ModuleKind.CommonJS,target:ts.ScriptTarget.ES2022}}).outputText
  new Function('require','module','exports',code)(id=>{
    if(id==='@/api/endpoints')return endpoints
    if(id==='@/composables/useToast')return {useToast:()=>({toast:{success(){},warning(){},error(){}}})}
    if(id==='@/constants/creator-role')return {CreatorRole:{AUTHOR:'AUTHOR',TRANSLATOR:'TRANSLATOR'}}
    if(id==='@/constants/media')return {MediaType:{BOOK:'BOOK'}}
    if(id==='@/utils/bookSourcePresentation')return {sourceLabel:s=>s}
    if(id==='@/utils/apiError')return {extractApiError:()=>({message:'failed',status:500})}
    return require(id)
  },module,module.exports)
  const edit=module.exports.useAssetEdit()
  edit.openEditDialog({asset:{id:'book',title:'从众',mediaType:'BOOK'},contentVersionId:'body',contentVersionRevision:3,
    bookDetail:{completionStatus:'completed',extraData:{publishedDateText:'2016-04-11 13:15:00'}},creators:[],externalIds:[],currentTags:[],currentCategories:[]})
  return {edit,writes}
}
test('a full source date appears as a valid month and unrelated edits preserve its precision',async()=>{
  const {edit,writes}=editor()
  assert.equal(edit.editForm.value.publishedDate,'2016-04')
  edit.editForm.value.summary='人工修改简介'
  assert.equal(await edit.saveEdit('book',s=>s),true)
  assert.equal(Object.hasOwn(writes[0],'publishedDate'),false)
  assert.equal(writes[0].summary,'人工修改简介')
})
test('clearing the select submits an explicit empty status, rather than no change',async()=>{
  const {edit,writes}=editor()
  edit.editForm.value.completionStatus=null // Vuetify clearable emits null.
  assert.equal(await edit.saveEdit('book',s=>s),true)
  assert.equal(writes[0].completionStatus,'')
})
test('an intentionally edited or cleared month is still submitted',async()=>{
  const {edit,writes}=editor()
  edit.editForm.value.publishedDate='2010-05'
  assert.equal(await edit.saveEdit('book',s=>s),true)
  assert.equal(writes[0].publishedDate,'2010-05')
  const next=editor();next.edit.editForm.value.publishedDate=''
  assert.equal(await next.edit.saveEdit('book',s=>s),true)
  assert.equal(next.writes[0].publishedDate,'')
})
