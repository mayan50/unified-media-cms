import { createRouter, createWebHistory } from 'vue-router'

const router = createRouter({
  history: createWebHistory(),
  routes: [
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
      path: '/search',
      name: 'Search',
      component: () => import('../views/library/SearchView.vue'),
    },
    {
      path: '/settings',
      component: () => import('../views/settings/SettingsLayout.vue'),
      redirect: '/settings/storage',
      children: [
        {
          path: 'storage',
          name: 'SettingsStorage',
          component: () => import('../views/settings/SettingsStorageView.vue'),
        },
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
          path: 'ops',
          name: 'SettingsOps',
          component: () => import('../views/settings/SettingsOpsView.vue'),
        },
      ],
    },
    {
      path: '/workshop',
      name: 'Workshop',
      component: () => import('../views/workshop/WorkshopLayout.vue'),
      redirect: '/workshop/templates',
      children: [
        {
          path: 'templates',
          name: 'WorkshopTemplates',
          component: () => import('../views/workshop/TemplateBuilder.vue'),
        },
        {
          path: 'pipeline/jobs',
          name: 'PipelineJobs',
          component: () => import('../views/workshop/JobCenter.vue'),
        },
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
  ],
})

export default router
