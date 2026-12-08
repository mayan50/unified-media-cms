import {readFileSync} from 'node:fs'
import {createRequire} from 'node:module'
import {test} from 'node:test'
import assert from 'node:assert/strict'
const require=createRequire(import.meta.url),ts=require('typescript')
const source=readFileSync(new URL('../src/utils/resourceHealthPresentation.ts',import.meta.url),'utf8')
const compiled=ts.transpileModule(source,{compilerOptions:{module:ts.ModuleKind.CommonJS,target:ts.ScriptTarget.ES2022}}).outputText
const module={exports:{}};new Function('require','module','exports',compiled)(require,module,module.exports)
const {resourceSummary,checkResourceBatches}=module.exports
const item=(id,state='AVAILABLE',kind='BODY',format='TXT',versionId='v1')=>({assetId:'work',resourceId:id,versionId,kind,format,state,title:'作品',name:'file',checkedAt:null})
test('one work retains normal text and unchecked cover without inventing a failure',()=>{
  assert.deepEqual(resourceSummary([item('body'),item('cover','UNKNOWN','IMAGE','COVER')]),[
    {role:'COVER',state:'UNKNOWN',count:1},{role:'BODY',state:'AVAILABLE',count:1}])
})
test('issues precede unknown and healthy resources; equal role/state is compacted',()=>{
  assert.deepEqual(resourceSummary([item('a'),item('b'),item('c','MISSING','IMAGE','COVER'),item('d','UNKNOWN')]),[
    {role:'COVER',state:'MISSING',count:1},{role:'BODY',state:'UNKNOWN',count:1},{role:'BODY',state:'AVAILABLE',count:2}])
})
test('covers and illustrations remain distinct',()=>{
  assert.equal(resourceSummary([item('a','AVAILABLE','IMAGE','COVER'),item('b','AVAILABLE','IMAGE','ILLUSTRATION')]).length,2)
})
test('work selection sends every resource in bounded batches, retaining version identity',async()=>{
  const items=Array.from({length:205},(_,i)=>item(String(i)))
  items.push(items[0],item('0','AVAILABLE','BODY','TXT','v2'))
  const sent=[],results=[]
  await checkResourceBatches(items,async refs=>{sent.push(refs);return refs.map(resource=>({resource,state:'AVAILABLE'}))},batch=>results.push(...batch))
  assert.deepEqual(sent.map(batch=>batch.length),[100,100,6]);assert.equal(results.length,206)
  assert.equal(sent[2][5].versionId,'v2');assert.equal('title' in sent[0][0],false)
})
test('failed batch preserves completed results and does not silently retry or continue',async()=>{
  let calls=0;const results=[]
  await assert.rejects(checkResourceBatches(Array.from({length:201},(_,i)=>item(String(i))),async refs=>{
    if(++calls===2)throw Error('network');return refs.map(resource=>({resource,state:'AVAILABLE'}))
  },batch=>results.push(...batch)),/network/)
  assert.equal(calls,2);assert.equal(results.length,100)
})
test('empty selection performs no writes',async()=>{
  await checkResourceBatches([],async()=>{assert.fail('unexpected write')},()=>assert.fail('unexpected result'))
})
