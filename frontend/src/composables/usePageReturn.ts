import { useRoute, useRouter } from 'vue-router'
import type { Router } from 'vue-router'

const RETURN_KEY = 'pageReturnTo'

/** 处理记录可回到它的实际发起页，不暴露任意外部返回地址。 */
export function processingReturnPath(router: Router, value: unknown): string | undefined {
  const path=validReturnPath(router,value)
  if (!path) return undefined
  const base=path.split('?')[0] ?? ''
  return ['/workshop/pipeline/jobs','/workshop/pipeline/jobs/advanced','/workshop/pipeline/tasks','/workshop/organize','/workshop/automatic','/workshop/files','/workshop/resources'].includes(base) || /^\/asset\/[^/]+$/.test(base) ? path : undefined
}

/** Only known internal routes may be used as return destinations. */
export function validReturnPath(router: Router, value: unknown): string | undefined {
  if (typeof value !== 'string' || !value.startsWith('/') || value.startsWith('//')
    || /[\\\u0000-\u001f\u007f]/.test(value)) return undefined
  try {
    return router.resolve(value).matched.length ? value : undefined
  } catch { return undefined }
}

/** Store the entry page on each history entry, not a global last-page variable.
 * Query edits and navigation between objects of the same kind keep that source.
 * Browser Back/Forward and reload restore the destination's existing source.
 */
export function installPageReturnTracking(router: Router) {
  let source: unknown
  let restoringHistory = false
  router.options.history.listen(() => { restoringHistory = true })
  router.beforeEach(() => { source = window.history.state?.[RETURN_KEY] })
  router.afterEach((to, from, failure) => {
    const restore = restoringHistory
    restoringHistory = false
    if (failure || !from.matched.length || restore) return
    const state = window.history.state
    if (state?.pageReturnHandled) {
      window.history.replaceState({ ...state, [RETURN_KEY]: null, pageReturnHandled: false }, '')
      return
    }
    const destination = to.name === from.name ? validReturnPath(router, source) : from.fullPath
    window.history.replaceState({ ...state, [RETURN_KEY]: destination !== to.fullPath ? destination ?? null : null }, '')
  })
}

/** Return without pushing another copy of the parent onto the history stack. */
export function navigatePageReturn(router: Router, destination: string) {
  if (window.history.state?.back === destination) {
    router.back()
    return
  }
  const target = router.resolve(destination)
  return router.replace({ path: target.path, query: target.query, hash: target.hash,
    state: { pageReturnTo: null, pageReturnHandled: true } })
}

/** An arrow means return to the entry context; a home icon/breadcrumb is fixed.
 * Direct entry without a safe source returns to the page's owning destination.
 */
export function usePageReturn(fallback: string, allowedSource?: (path: string) => boolean) {
  const router = useRouter(), route = useRoute()
  function returnToSource() {
    const source = validReturnPath(router, window.history.state?.[RETURN_KEY])
    const destination = source && source !== route.fullPath && (!allowedSource || allowedSource(source))
      ? source : fallback
    // Direct entry or internal object navigation: no external history exit and
    // no new leaf-to-parent history entry that would create a return loop.
    return navigatePageReturn(router, destination)
  }
  return { returnToSource }
}
