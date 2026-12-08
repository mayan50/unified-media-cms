import { createApp } from 'vue'
import { createPinia } from 'pinia'
import { createVuetify } from 'vuetify'
import 'vuetify/styles'
import './assets/global-page-layout.css'
import './assets/theme-materials.css'
import { aliases, mdi } from './icons'
import i18n from './locales'
import App from './App.vue'
import router from './router'
import { appThemes } from './theme/palettes'

const vuetify = createVuetify({
  theme: {
    defaultTheme: 'dark',
    themes: appThemes,
  },
  defaults: {
    VBtn: { variant: 'flat' },
    VTextField: { variant: 'outlined', density: 'compact', color: 'primary', hideDetails: 'auto' },
    VSelect: { variant: 'outlined', density: 'compact', color: 'primary', hideDetails: 'auto' },
    VTextarea: { variant: 'outlined', density: 'compact', color: 'primary', hideDetails: 'auto' },
    VCombobox: { variant: 'outlined', density: 'compact', color: 'primary', hideDetails: 'auto' },
    VFileInput: { variant: 'outlined', density: 'compact', color: 'primary', hideDetails: 'auto' },
    VDialog: { maxWidth: 480 },
    VChip: { size: 'small' },
    VList: { density: 'compact' },
    VTable: { density: 'compact' },
    VDataTable: { density: 'compact' },
    VCard: { color: 'surface' },
    VAppBar: { color: 'surface' },
    VNavigationDrawer: { color: 'surface' },
  },
  icons: {
    defaultSet: 'mdi',
    aliases,
    sets: { mdi },
  },
})

const app = createApp(App)

app.use(createPinia())
app.use(i18n)
app.use(router)
app.use(vuetify)
app.mount('#app')
