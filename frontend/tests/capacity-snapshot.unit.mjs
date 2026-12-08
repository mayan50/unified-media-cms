import {readFileSync} from 'node:fs'
import {createRequire} from 'node:module'
import {test} from 'node:test'
import assert from 'node:assert/strict'
const require=createRequire(import.meta.url),ts=require('typescript')
const source=readFileSync(new URL('../src/utils/capacitySnapshot.ts',import.meta.url),'utf8')
const compiled=ts.transpileModule(source,{compilerOptions:{module:ts.ModuleKind.CommonJS,target:ts.ScriptTarget.ES2022}}).outputText
const module={exports:{}};new Function('require','module','exports',compiled)(require,module,module.exports)
const {pickCapacitySnapshot,failed}=module.exports
const known=(capturedAt,stale=false,refreshFailed=false)=>({totalCapacity:100,usedCapacity:20,availableCapacity:80,state:'READY',capturedAt,stale,refreshFailed})

test('refreshing failure with the same capturedAt beats an earlier WS success',()=>{
  // 独立复核反例：强刷失败保留上次成功采集时间，旧 WS 成功快照不能把它盖回。
  const ws=known(1000),http=known(1000,true,true)
  const chosen=pickCapacitySnapshot(ws,http)
  assert.equal(chosen.stale,true)
  assert.equal(chosen.refreshFailed,true)
  assert.equal(chosen.capturedAt,1000,'保留真实成功采集时间，不伪造新成功时间')
  assert.equal(chosen.availableCapacity,80,'保留上次成功的容量值')
  assert.equal(failed(chosen),true)
})

test('a newer successful snapshot restores the normal state',()=>{
  const ws=known(1000),failedHttp=known(1000,true,true)
  const recovered=known(2000)
  assert.equal(pickCapacitySnapshot(ws,recovered).stale,false)
  assert.equal(pickCapacitySnapshot(failedHttp,recovered).capturedAt,2000)
  assert.equal(failed(pickCapacitySnapshot(ws,recovered)),false)
})

test('a WS snapshot that is newer than the failed HTTP one still wins',()=>{
  // 失败后 WS 缓存到期重新探测成功：更新的成功时间胜出，不被旧失败标记拖住。
  const failedHttp=known(1000,true,true),ws=known(3000)
  assert.equal(pickCapacitySnapshot(ws,failedHttp).capturedAt,3000)
  assert.equal(failed(pickCapacitySnapshot(ws,failedHttp)),false)
})

test('equal, non-failed snapshots fall back to the HTTP argument deterministically',()=>{
  const ws={...known(1000),state:'UNKNOWN'},http={...known(1000),state:'READY'}
  assert.equal(pickCapacitySnapshot(ws,http).state,'READY')
  // 参数位置决定结果，同一组输入重复调用不会抖动
  assert.equal(pickCapacitySnapshot(ws,http).state,'READY')
})

test('a single source is used as is; no snapshot stays unknown',()=>{
  assert.equal(pickCapacitySnapshot(undefined,known(1000)).capturedAt,1000)
  assert.equal(pickCapacitySnapshot(known(1000),undefined).capturedAt,1000)
  assert.equal(pickCapacitySnapshot(undefined,undefined),undefined)
})
