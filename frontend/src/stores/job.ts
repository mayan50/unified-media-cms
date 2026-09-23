import { defineStore } from 'pinia'
import { ref } from 'vue'
import { getJobs } from '../api/endpoints'
import type { PipelineJob } from '../api/types'

export const useJobStore = defineStore('job', () => {
  const jobs = ref<PipelineJob[]>([])
  const loading = ref(false)

  async function fetchJobs() {
    loading.value = true
    try {
      const { data } = await getJobs()
      jobs.value = data.items || data
    } finally {
      loading.value = false
    }
  }

  return { jobs, loading, fetchJobs }
})
