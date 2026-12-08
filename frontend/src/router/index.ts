import { createRouter, createWebHistory, type LocationQuery } from 'vue-router'
import { installPageReturnTracking } from '../composables/usePageReturn'
import { registerUnauthorizedHandler } from '../api'
import { useAuthStore } from '../stores/auth'

/** EU-4：旧资源库门户链接的查询上下文适配。只保留新旧共同支持的 type/sort/dir/page；
 * sort 仅映射仍存在的排序键（title/author），门户专有键与已撤下参数（size/view/browse）丢弃。 */
function legacyBrowseQuery(query: LocationQuery): Record<string, string> {
  const out: Record<string, string> = {}
  const first = (key: string) => {
    const v = query[key]
    return (Array.isArray(v) ? v[0] : v) ?? undefined
  }
  const type = first('type')
  if (typeof type === 'string' && type) out.type = type
  const mappedSort = ({ title: 'title', author: 'author' } as Record<string, string>)[String(first('sort') ?? '')]
  if (mappedSort) {
    out.sort = mappedSort
    const dir = first('dir')
    if (dir === 'asc' || dir === 'desc') out.dir = dir
  }
  const pageRaw = Number(first('page'))
  if (Number.isInteger(pageRaw) && pageRaw > 1) out.page = String(pageRaw)
  return out
}

const router = createRouter({
  history: createWebHistory(),
  routes: [
    {
      path: '/setup',
      name: 'AuthSetup',
      meta: { chromeHidden: true, publicAuth: true },
      component: () => import('../views/auth/SetupView.vue'),
    },
    {
      path: '/login',
      name: 'AuthLogin',
      meta: { chromeHidden: true, publicAuth: true },
      component: () => import('../views/auth/LoginView.vue'),
    },
    {
      path: '/',
      name: 'Library',
      component: () => import('../views/library/LibraryView.vue'),
    },
    {
      path: '/asset/:id',
      name: 'AssetDetail',
      component: () => import('../views/library/AssetDetailView.vue'),
    },
    {
      // W2 online reader; fileId is optional and defaults to the BOOK_DOCUMENT file
      path: '/asset/:id/reader',
      name: 'AssetReader',
      meta: { chromeHidden: true },
      component: () => import('../views/reader/ReaderView.vue'),
    },
    {
      path: '/search',
      name: 'Search',
      component: () => import('../views/library/SearchView.vue'),
    },
    {path:'/authors/:name',name:'AuthorDetail',component:()=>import('../views/library/AuthorDetailView.vue')},
    {
      path: '/cache',
      redirect: to => ({ path: '/settings/cache', query: to.query, hash: to.hash }),
    },
    {
      // LIBRARY-01 入口纠偏：独立“多存储资源库”门户与聚合浏览收口——统一浏览回归原首页。
      // 已分享链接兼容：门户首页→统一首页；指定库→统一首页并选中该库范围。
      // EU-4：旧链接查询上下文按新旧共同支持的参数适配保留（type/sort/dir/page），
      // 页码由统一首页按真实结果数量合法收敛；已撤下的门户参数（size/view/browse 与
      // 门户专有排序键 mediaType/organizationMode/entryCount/fileCount/libraryName）明确丢弃，
      // 不携带失效参数冒充恢复。返回导航语义不变（query-only 重定向，不入历史循环）。
      path: '/resource-libraries',
      redirect: to => ({ path: '/', query: legacyBrowseQuery(to.query) }),
    },
    {
      path: '/resource-libraries/:id',
      redirect: to => ({ path: '/', query: { lib: String(to.params.id), ...legacyBrowseQuery(to.query) } }),
    },
    {
      // 版本组详情保留原 URL（已分享链接兼容）；返回语义回落统一浏览首页
      path: '/resource-libraries/collections/:groupId',
      name: 'CollectionGroupDetail',
      meta: { adminArea: true },
      component: () => import('../views/resource-libraries/CollectionGroupDetailView.vue'),
    },
    {
      path: '/settings',
      meta: { adminArea: true },
      component: () => import('../views/settings/SettingsLayout.vue'),
      redirect: '/settings/storage',
      children: [
        {
          path: 'cache-management',
          redirect: to => ({ path: '/settings/cache', query: to.query, hash: to.hash }),
        },
        {
          path: 'cache',
          name: 'SettingsCache',
          component: () => import('../views/cache/CacheManagementView.vue'),
        },
        {
          path: 'storage',
          name: 'SettingsStorage',
          component: () => import('../views/settings/SettingsStorageView.vue'),
        },
        {
          // LIBRARY-01 第六轮：资源库新建/配置/资料保存策略统一收口到设置
          path: 'resource-libraries',
          name: 'SettingsResourceLibraries',
          component: () => import('../views/settings/SettingsResourceLibrariesView.vue'),
        },
        {path:'organizer',name:'SettingsOrganizer',component:()=>import('../views/settings/SettingsOrganizerView.vue')},
        {path:'internet-metadata',name:'SettingsInternetMetadata',redirect:to=>({path:'/settings/organizer',query:to.query,hash:'#internet'})},
        {
          path: 'llm',
          name: 'SettingsLlm',
          component: () => import('../views/settings/SettingsLlmView.vue'),
        },
        {
          path: 'categories-tags',
          name: 'SettingsCategoriesTags',
          component: () => import('../views/settings/SettingsCategoriesTagsView.vue'),
        },
        {
          path: 'ops',
          name: 'SettingsOps',
          component: () => import('../views/settings/SettingsOpsView.vue'),
        },
        {
          path: 'plugins',
          name: 'SettingsPlugins',
          component: () => import('../views/settings/SettingsPluginView.vue'),
        },
        {
          path: 'routing',
          name: 'SettingsRouting',
          component: () => import('../views/settings/SettingsRoutingView.vue'),
        },
        {
          path: 'security',
          name: 'SettingsSecurity',
          component: () => import('../views/settings/SettingsSecurityView.vue'),
        },
      ],
    },
    {
      path: '/workshop',
      name: 'Workshop',
      meta: { adminArea: true },
      component: () => import('../views/workshop/WorkshopLayout.vue'),
      redirect: '/workshop/files',
      children: [
        // 旧工具链接转到插件页的全屏工具弹框，不再挂载工作台工具页面。
        // 独立资源库作业入口（/workshop/libraries）退役——整理入口在设置页库管理卡片，
        // 进度/取消/重试走原处理记录与任务记录。
        {path:'tools/:toolId?',name:'PluginTools',redirect:to=>({path:'/settings/plugins',query:{...to.query,tool:typeof to.params.toolId==='string'?to.params.toolId:''}})},
        {path:'files',name:'FileManager',component:()=>import('../views/workshop/FileManagerView.vue')},
        {path:'resources',name:'ResourceHealth',component:()=>import('../views/workshop/ResourceHealthView.vue')},
        {
          path: 'organize',
          name: 'NovelOrganizer',
          redirect: to => ({path:'/workshop/files',query:to.query}),
        },
        {
          path: 'templates',
          name: 'WorkshopTemplates',
          redirect: '/workshop/files',
        },
        {path:'automatic',name:'AutomaticOrganizer',component:()=>import('../views/workshop/AutomaticOrganizerView.vue')},
        {
          path: 'pipeline/jobs',
          name: 'PipelineJobs',
          component: () => import('../views/workshop/ProcessingRecordsView.vue'),
        },
        {path:'pipeline/jobs/advanced',name:'AdvancedPipelineJobs',redirect:'/workshop/pipeline/jobs'},
        {
          path: 'pipeline/jobs/:id',
          name: 'PipelineJobDetail',
          component: () => import('../views/workshop/JobDetailView.vue'),
        },
        {
          path: 'pipeline/tasks',
          name: 'PipelineTasks',
          component: () => import('../views/workshop/TaskListView.vue'),
        },
        {
          path: 'pipeline/tasks/:id',
          name: 'PipelineTaskDetail',
          component: () => import('../views/workshop/TaskDetailView.vue'),
        },
      ],
    },
    {
      path: '/:pathMatch(.*)*',
      name: 'NotFound',
      component: () => import('../views/NotFoundView.vue'),
    },
  ],
})

router.beforeEach(async (to) => {
  const auth = useAuthStore()
  await auth.ensureLoaded()
  if (!auth.authEnabled) {
    if (to.path === '/login' || to.path === '/setup') return '/'
    return true
  }
  if (!auth.initialized) {
    return to.path === '/setup' ? true : '/setup'
  }
  if (!auth.authenticated) {
    if (to.path === '/login') return true
    return { path: '/login', query: to.fullPath && to.fullPath !== '/' ? { redirect: to.fullPath } : undefined }
  }
  if (to.path === '/login' || to.path === '/setup') {
    return '/'
  }
  return true
})

registerUnauthorizedHandler(() => {
  const auth = useAuthStore()
  auth.markUnauthenticated()
  const current = router.currentRoute.value
  if (current.path !== '/login' && current.path !== '/setup') {
    void router.replace({ path: '/login', query: current.fullPath && current.fullPath !== '/' ? { redirect: current.fullPath } : undefined })
  }
})

installPageReturnTracking(router)
export default router
