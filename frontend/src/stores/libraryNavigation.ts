import {defineStore} from 'pinia'
import {ref} from 'vue'
export const useLibraryNavigationStore=defineStore('libraryNavigation',()=>{
  const types=ref<string[]>([])
  function update(items:{mediaType?:string|null}[]){types.value=[...new Set(items.map(item=>item.mediaType).filter((value):value is string=>typeof value==='string'&&!!value))].sort()}
  function updateTypes(values:string[]){types.value=[...new Set(values)].sort()}
  return {types,update,updateTypes}
})
