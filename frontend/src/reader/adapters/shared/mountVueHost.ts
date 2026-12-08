// 真实适配器共用的 Vue 命令式挂载助手。
// 适配器是纯 TS 类（契约框架无关），真实引擎却封装在既有 .vue 组件里：
// 用 vue render() 把 Host SFC 挂进 Shell 给的容器，并显式继承主应用 AppContext，
// 这样 Host 内的 Vuetify 子组件（loading/error 槽）与主应用同一插件上下文，
// 不创建第二个 Vue 应用、不重复注册插件。
import { h, render, type AppContext, type Component, type VNode } from 'vue'

export interface VueHostHandle {
  vnode: VNode | null
  unmountHost(): void
}

export function mountVueHost(
  el: HTMLElement,
  component: Component,
  props: Record<string, unknown>,
  appContext: AppContext,
): VueHostHandle {
  const vnode = h(component, props)
  vnode.appContext = appContext
  render(vnode, el)
  return {
    vnode,
    // Vue 3 没有独立 unmount 导出：对同一容器渲染 null 即触发完整卸载与 effectScope 清理。
    // 卸载必须尽力而为：第三方引擎在其 unmounted 钩子里可能同步抛错（实测 epub.js
    // DefaultViewManager.removeEventListeners 在 manager 未完成初始化即销毁时，
    // this.container 为 undefined）。Vue 3 开发态对未被 errorCaptured/errorHandler
    // 处理的钩子错误会在 warn 后重新抛出（logError 的 throwInDev），异常一旦穿出
    // render(null) 就会中断当前 flushPostFlushCbs，使排队中的新会话 mounted 钩子整批
    // 跳过，外壳沦为“标题已切换、舞台永久空白”的僵尸态——整轮 PDF 打开偶发失败即此根因。
    // 适配器层在此兜底：吞掉卸载异常并复位容器 vnode，避免陈旧树污染后续挂载；
    // 生产态 Vue 本就只 console.error 不重抛，兜底后两态行为对齐。挂载错误不吞，
    // 仍按既有契约上抛至 ReaderShell 的错误态与重试入口。
    unmountHost() {
      try {
        render(null, el)
      } catch (error) {
        console.warn('[reader] 引擎卸载异常已兜底，不影响后续会话', error)
        ;(el as HTMLElement & { _vnode: VNode | null })._vnode = null
      }
    },
  }
}
