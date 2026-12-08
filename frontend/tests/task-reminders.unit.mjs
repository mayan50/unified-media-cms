import {readFileSync} from 'node:fs'
import {createRequire} from 'node:module'
import {test} from 'node:test'
import assert from 'node:assert/strict'
const require=createRequire(import.meta.url),ts=require('typescript'),module={exports:{}}
const compile=name=>ts.transpileModule(readFileSync(new URL(`../src/utils/${name}.ts`,import.meta.url),'utf8'),{compilerOptions:{module:ts.ModuleKind.CommonJS}}).outputText
const notices={}
new Function('exports',compile('taskOutcomeNotices'))(notices)
new Function('exports','require',compile('taskReminders'))(module.exports,()=>notices)
const {taskReminderKeys,completedFileCount,outcomeCounts,taskPresentationStatus}=module.exports
test('warning stays its own count for filtering, while completed total still includes it',()=>{
 const input={SUCCESS:1,WARN:2,PENDING_ARBITRATION:3,FAILED:1}
 // 计数单列警告，供「警告」筛选直接定位；已完成总数另行合计，不因分列而减少。
 assert.deepEqual(outcomeCounts(input),{SUCCESS:1,WARN:2,PENDING_ARBITRATION:3,FAILED:1})
 assert.equal(completedFileCount(input),3)
 assert.equal(input.WARN,2)
 assert.equal(taskPresentationStatus({status:'WARN',warning:{acknowledgedAt:null}}),'WARN')
 assert.equal(taskPresentationStatus({status:'WARN',warning:{acknowledgedAt:'2026-10-26'}}),'SUCCESS')
 assert.equal(taskPresentationStatus({status:'PENDING_ARBITRATION',warning:{acknowledgedAt:'2026-10-26'}}),'PENDING_ARBITRATION')
})
test('only SUCCESS and WARN count as completed, not waiting/failure/cancelled/unknown',()=>{
  assert.equal(completedFileCount({SUCCESS:1,WARN:1,PENDING_ARBITRATION:2,FAILED:1,CANCELLED:1,SKIPPED:1,RUNNING:1,UNKNOWN:20}),2)
  assert.equal(completedFileCount({SUCCESS:Infinity,WARN:-1}),0)
  assert.equal(completedFileCount({SUCCESS:NaN,WARN:1.2}),0)
})
test('identity conflict produces a specific reminder, no source-not-found warning is invented',()=>{
  const outcome={information:{assistance:'CONFLICT'},metadata:{sources:[{status:'NOT_FOUND'}],supplements:[]}}
  assert.deepEqual(taskReminderKeys({status:'WARN',organizationOutcome:outcome}),['bookResults.aiStates.CONFLICT'])
  assert.deepEqual(taskReminderKeys({status:'SUCCESS',organizationOutcome:outcome}),[])
})
test('recovered encoding damage has a specific reminder and still counts as completed',()=>{
  assert.deepEqual(taskReminderKeys({status:'WARN',organizationOutcome:{information:{readWarnings:['正文有1处编码损坏']}}}),['bookResults.readDamaged'])
  // 警告单独计数，同时仍计入已完成总数（验收：确认后归入成功、已完成总数不变）。
  assert.deepEqual(outcomeCounts({WARN:1}),{WARN:1})
  assert.equal(completedFileCount({WARN:1}),1)
  assert.deepEqual(outcomeCounts({WARN:1,SUCCESS:2}),{SUCCESS:2,WARN:1})
  assert.equal(completedFileCount({WARN:1,SUCCESS:2}),3)
})
test('optional source, cover and OCR statistics do not become task warnings',()=>{
  const outcome={metadata:{sources:[{partial:true}]},covers:{unreadable:1},information:{readWarnings:['OCR空白页：4页，原页已保留']}}
  assert.deepEqual(taskReminderKeys({status:'WARN',organizationOutcome:outcome}),['recordExperience.viewReminders'])
  assert.deepEqual(taskReminderKeys({status:'WARN'}),['recordExperience.viewReminders'])
})
