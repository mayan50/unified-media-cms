import {expect,type Locator} from '@playwright/test'

export async function expectIntegratedSaveDock(dock:Locator,borderTopWidth='1px'){
 await expect(dock).toBeVisible()
 await expect(dock).toHaveCSS('box-shadow','none')
 await expect(dock).toHaveCSS('border-top-width',borderTopWidth)
 const colors=await dock.evaluate(node=>{
  let parent=node.parentElement
  while(parent){
   const background=getComputedStyle(parent).backgroundColor
   if(background!=='transparent'&&background!=='rgba(0, 0, 0, 0)')return {dock:getComputedStyle(node).backgroundColor,parent:background}
   parent=parent.parentElement
  }
  return {dock:getComputedStyle(node).backgroundColor,parent:'missing painted ancestor'}
 })
 expect(colors.dock).toBe(colors.parent)
 expect(await dock.evaluate(node=>node.scrollWidth<=node.clientWidth)).toBe(true)
}
