// vue-book-reader 1.3.5 ships no TypeScript declarations (verified in spike 01).
// Minimal shim describing the contract actually used by CbzReader.vue.
declare module 'vue-book-reader' {
  import type { DefineComponent } from 'vue'
  interface VueReaderProps {
    url: string | object
    location?: string | number | object
    showToc?: boolean
    title?: string
    getRendition?: (rendition: unknown) => void
    tocChanged?: (toc: unknown[]) => void
    initOption?: Record<string, unknown>
  }
  export const VueReader: DefineComponent<VueReaderProps>
  const _default: DefineComponent<VueReaderProps>
  export default _default
}
