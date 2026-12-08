import { ref } from 'vue'

interface SnackbarAction {
  label: string
  to: string
}

interface SnackbarItem {
  id: number
  text: string
  color?: string
  timeout?: number
  action?: SnackbarAction
}

const snackbars = ref<SnackbarItem[]>([])
const confirmResolve = ref<((v: boolean) => void) | null>(null)
const confirmVisible = ref(false)
const confirmTitle = ref('')
const confirmText = ref('')

let nextId = 0

function showSnackbar(text: string, color = 'success', timeout = 3000, action?: SnackbarAction) {
  const id = nextId++
  snackbars.value = snackbars.value.filter(item=>item.text!==text || item.color!==color)
  snackbars.value.push({ id, text, color, timeout, action })
}

function removeSnackbar(id: number) {
  snackbars.value = snackbars.value.filter(s => s.id !== id)
}

function confirm(title: string, text: string): Promise<boolean> {
  confirmTitle.value = title
  confirmText.value = text
  confirmVisible.value = true
  return new Promise(resolve => {
    confirmResolve.value = resolve
  })
}

function closeConfirm(result: boolean) {
  confirmVisible.value = false
  if (confirmResolve.value) {
    confirmResolve.value(result)
    confirmResolve.value = null
  }
}

// Convenience helpers matching old ElMessage API
const toast = {
  success: (text: string) => showSnackbar(text, 'success'),
  error: (text: string) => showSnackbar(text, 'error', 5000),
  warning: (text: string) => showSnackbar(text, 'warning', 5000),
  info: (text: string) => showSnackbar(text, 'info'),
  // 带路由入口的成功提示：不自动跳转，入口由用户点（如扫描提交后的“任务中心”）。
  successLink: (text: string, action: SnackbarAction) => showSnackbar(text, 'success', 5000, action),
  /** 任意颜色的带入口提示（如任务完成通知直达该次处理）。 */
  withAction: (text: string, color: 'success' | 'error' | 'warning' | 'info', action: SnackbarAction) =>
    showSnackbar(text, color, color === 'info' ? 4000 : 6000, action),
  confirm,
}

export function useToast() {
  return {
    snackbars,
    removeSnackbar,
    confirmVisible,
    confirmTitle,
    confirmText,
    closeConfirm,
    toast,
  }
}
