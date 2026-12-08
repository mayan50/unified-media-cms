import {expect,type Page,type APIRequestContext} from '@playwright/test'
import path from 'node:path'

/** Fixture API reads only; the tested submission is always through the current file manager UI. */
export async function openRealFileOrganizer(page:Page,request:APIRequestContext,input:string,storageName:string){
 const response=await request.get('/api/storage-nodes');expect(response.ok()).toBe(true)
 const nodes=await response.json(),node=nodes.find((item:{name:string})=>item.name===storageName)
 expect(node,`Fixture storage ${storageName}`).toBeTruthy()
 await page.goto('/workshop/files?'+new URLSearchParams({node:node.id,path:path.dirname(input)}))
 const row=page.locator('tbody tr').filter({has:page.getByRole('button',{name:'查看文件详情：'+path.basename(input),exact:true})})
 await row.getByRole('button',{name:'文件操作：'+path.basename(input),exact:true}).click()
 await page.getByText('整理',{exact:true}).click()
 await expect(page.getByRole('dialog')).toBeVisible()
}
