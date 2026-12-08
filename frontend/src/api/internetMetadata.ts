import api from './index'
export type SearchMode = 'SEQUENTIAL' | 'ALL'
export interface SearchChoice { providerId: string; enabled: boolean }
export interface ModelSelection { serviceId: string; modelKey: string }
export interface InternetConfiguration { revision: number; modelId: string | null; modelSelection?: ModelSelection | null; mode: SearchMode; providers: SearchChoice[] }
export interface SearchProvider { id: string; name: string; available: boolean; keyConfigured: boolean; configured?: boolean }
export interface InternetSettings { configuration: InternetConfiguration; providers: SearchProvider[] }
export interface SearchOutcome {
  results: { title: string; url: string; description: string; snippets: string[]; providerIds: string[] }[]
  attempts: { providerId: string; status: string; results: number }[]
}
export const getInternetSettings = () => api.get<InternetSettings>('/internet-metadata/settings')
export const saveInternetSettings = (configuration: InternetConfiguration) => api.put<InternetSettings>('/internet-metadata/settings', configuration)
interface ExecutionPolicy { searchTimeoutMs:number; extractionTimeoutMs:number; responseGraceMs:number }
export async function executionTimeout(extraction:boolean){
  const {data}=await api.get<ExecutionPolicy>('/internet-metadata/execution-policy')
  const duration=extraction?data.extractionTimeoutMs:data.searchTimeoutMs
  if(!Number.isSafeInteger(duration)||duration<=0||!Number.isSafeInteger(data.responseGraceMs)||data.responseGraceMs<0)throw new Error('Invalid execution policy')
  const timeout=duration+data.responseGraceMs
  if(!Number.isSafeInteger(timeout))throw new Error('Invalid execution policy')
  return timeout
}
export const testInternetSearch = async (query: string, configuration: InternetConfiguration) => api.post<SearchOutcome>('/internet-metadata/search', {
  query, mode: configuration.mode, providers: configuration.providers, confirmUsage: true,
}, { timeout: await executionTimeout(false) })

export interface ExtractionFinding { value: string | string[]; evidence: { sourceId: string; url: string; quote: string }[] }
export interface ExtractionCandidate { fields: Record<string, ExtractionFinding> }
export interface ExtractionOutcome {
  extraction: { status: 'MATCHED' | 'NEEDS_REVIEW' | 'EMPTY' | 'UNVERIFIED'; candidates: ExtractionCandidate[]; selectedIndex: number | null; reason: string;
    conflictingFields: string[]; alternatives: ExtractionCandidate[]; includedSources: number; omittedSources: number; rejectedFields: number;
    usage: { inputTokens: number | null; outputTokens: number | null; totalTokens: number | null } | null }
  attempts: SearchOutcome['attempts']
  providerExtractions?: {providerIds: string[]; extraction: ExtractionOutcome['extraction']}[]
  totalUsage?: {inputTokens: number | null; outputTokens: number | null; totalTokens: number | null} | null
}
export const testInternetExtraction = async (title: string, author: string, configuration: InternetConfiguration) => api.post<ExtractionOutcome>('/internet-metadata/extract', {
  title, author: author || null, confirmUsage: true, plan: { model: configuration.modelSelection, mode: configuration.mode, providers: configuration.providers },
}, { timeout: await executionTimeout(true) })
