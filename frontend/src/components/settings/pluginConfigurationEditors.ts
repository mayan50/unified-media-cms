import type { Component } from 'vue'
import CoverStyleSettings from './CoverStyleSettings.vue'

export interface PluginConfigurationTarget {
  pluginId: string
  name?: string | null
  nodeType?: string
  configurationEditor?:string|null
  capabilities?: { configurationId: string|null; label: string; configurable: boolean;configurationEditor?:string|null }[]
}

// Trusted built-in editors only. Ordinary plugins declare their configuration schema;
// they do not inject executable UI or require changes in the pages opening this dialog.
const editors: Record<string, Component> = {
  'cover-style': CoverStyleSettings,
}
export function pluginConfigurationEditor(target:PluginConfigurationTarget): Component | undefined {
  const key=target.configurationEditor??target.capabilities?.find(capability=>capability.configurationEditor)?.configurationEditor??''
  return Object.hasOwn(editors, key) ? editors[key] : undefined
}
export function hasPluginConfiguration(target: PluginConfigurationTarget): boolean {
  return !!pluginConfigurationEditor(target) || !!target.nodeType || !!target.capabilities?.some(capability => capability.configurable && capability.configurationId)
}
