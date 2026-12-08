/** API connection templates only. Never contain keys, model IDs, quotas, or automatic requests.
 * Endpoint sources and region/account boundaries: docs/requirements/AI-MODELS.md.
 */
export type AiServicePreset = {
  id: string
  name: string
  labelKey?: string
  protocol: 'openai'
  baseUrl: string
  docsUrl?: string
  hintKey?: string
}

export const aiServicePresets: readonly AiServicePreset[] = [
  { id: 'ollama', name: 'Ollama', protocol: 'openai', baseUrl: 'http://localhost:11434/v1', docsUrl: 'https://docs.ollama.com/api/openai-compatibility', hintKey: 'localPresetHint' },
  { id: 'lmstudio', name: 'LM Studio', protocol: 'openai', baseUrl: 'http://localhost:1234/v1', docsUrl: 'https://lmstudio.ai/docs/developer/openai-compat', hintKey: 'localPresetHint' },
  { id: 'deepseek', name: 'DeepSeek', protocol: 'openai', baseUrl: 'https://api.deepseek.com', docsUrl: 'https://api-docs.deepseek.com/' },
  { id: 'minimax-cn', name: 'MiniMax', labelKey: 'presetNames.minimaxCn', protocol: 'openai', baseUrl: 'https://api.minimax.cn/v1', docsUrl: 'https://platform.minimax.cn/docs/api-reference/text-openai-api' },
  { id: 'minimax-global', name: 'MiniMax', labelKey: 'presetNames.minimaxGlobal', protocol: 'openai', baseUrl: 'https://api.minimax.io/v1', docsUrl: 'https://platform.minimax.io/docs/api-reference/text-openai-api' },
  { id: 'bigmodel', name: 'GLM', labelKey: 'presetNames.bigmodel', protocol: 'openai', baseUrl: 'https://open.bigmodel.cn/api/paas/v4', docsUrl: 'https://docs.bigmodel.cn/cn/guide/develop/openai/introduction' },
  { id: 'zai', name: 'Z.AI', protocol: 'openai', baseUrl: 'https://api.z.ai/api/paas/v4', docsUrl: 'https://docs.z.ai/guides/overview/quick-start' },
  { id: 'kimi', name: 'Kimi', protocol: 'openai', baseUrl: 'https://api.moonshot.cn/v1', docsUrl: 'https://platform.kimi.com/docs/get-api-key' },
  { id: 'bailian-beijing', name: 'Qwen', labelKey: 'presetNames.bailianBeijing', protocol: 'openai', baseUrl: 'https://dashscope.aliyuncs.com/compatible-mode/v1', docsUrl: 'https://help.aliyun.com/zh/model-studio/compatibility-of-openai-with-dashscope', hintKey: 'bailianPresetHint' },
  { id: 'bailian-singapore', name: 'Qwen', labelKey: 'presetNames.bailianSingapore', protocol: 'openai', baseUrl: 'https://dashscope-intl.aliyuncs.com/compatible-mode/v1', docsUrl: 'https://help.aliyun.com/zh/model-studio/compatibility-of-openai-with-dashscope', hintKey: 'bailianPresetHint' },
  { id: 'doubao', name: 'Doubao', labelKey: 'presetNames.doubao', protocol: 'openai', baseUrl: 'https://ark.cn-beijing.volces.com/api/v3', docsUrl: 'https://docs.volcengine.com/docs/ark/compatible-with-openai-sdk?lang=zh' },
  { id: 'siliconflow', name: 'SiliconFlow', labelKey: 'presetNames.siliconflow', protocol: 'openai', baseUrl: 'https://api.siliconflow.cn/v1', docsUrl: 'https://docs.siliconflow.cn/docs/userguide/quickstart' },
  { id: 'tokenhub', name: 'Tencent TokenHub', labelKey: 'presetNames.tokenhub', protocol: 'openai', baseUrl: 'https://tokenhub.tencentmaas.com/v1', docsUrl: 'https://cloud.tencent.com/document/product/1823/131382' },
  { id: 'qianfan', name: 'Baidu Qianfan', labelKey: 'presetNames.qianfan', protocol: 'openai', baseUrl: 'https://qianfan.baidubce.com/v2', docsUrl: 'https://cloud.baidu.com/doc/qianfan-docs/s/Fm9l6ocai' },
  { id: 'openai', name: 'OpenAI', protocol: 'openai', baseUrl: 'https://api.openai.com/v1', docsUrl: 'https://developers.openai.com/api/reference/overview' },
  { id: 'gemini', name: 'Gemini', protocol: 'openai', baseUrl: 'https://generativelanguage.googleapis.com/v1beta/openai', docsUrl: 'https://ai.google.dev/gemini-api/docs/openai' },
  { id: 'grok', name: 'xAI / Grok', protocol: 'openai', baseUrl: 'https://api.x.ai/v1', docsUrl: 'https://docs.x.ai/overview' },
  { id: 'openrouter', name: 'OpenRouter', protocol: 'openai', baseUrl: 'https://openrouter.ai/api/v1', docsUrl: 'https://openrouter.ai/docs/quickstart' },
  // OpenCode Go：官方 Console 文档的订阅套餐入口；网关要求稳定会话头，后端按 OpenCode 地址自动附带。
  { id: 'opencode-go', name: 'OpenCode Go', labelKey: 'presetNames.opencodeGo', protocol: 'openai', baseUrl: 'https://opencode.ai/inference/go/openai/v1', docsUrl: 'https://opencode.ai/docs/console/harnesses', hintKey: 'opencodeGoPresetHint' },
  { id: 'custom', name: '', labelKey: 'custom', protocol: 'openai', baseUrl: '' },
]
