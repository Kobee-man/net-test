export interface Binding { id: number; active: boolean; email: string; provider: string; syncResult?: string; lastSyncAt?: string; autoSyncEnabled?: boolean; autoSyncAvailable?: boolean; syncIntervalSeconds?: number; syncFailures?: number; nextSyncAt?: string; lastSyncAttemptAt?: string; syncing?: boolean }
export interface User { id: number; email: string; displayName: string; role: string; active: boolean; banned: boolean }
export interface FileItem { id: string; filename: string; size: number; mediaType: string }
export interface Mail { id: number; messageId: string; rfcMessageId?: string; sender: string; recipients: string; subject: string; preview: string; receivedAt: string; read: boolean; starred: boolean; folder: string; body?: string; attachments?: FileItem[]; riskLevel?: RiskLevel }
export interface Draft { id: string; recipients: string; subject: string; body: string; updatedAt: string; attachments: FileItem[] }
export interface Contact { id: number; name: string; email: string }
export interface AiKeyword { term: string; count: number; weight: number }
export type RiskLevel = 'SAFE' | 'SUSPICIOUS' | 'PHISHING'
export interface AiAnalysis {
  messageId: string; riskLevel: RiskLevel; riskScore: number; category?: string; summary?: string
  reasons: string[]; keywords: AiKeyword[]; engine: 'RULES' | 'AI' | 'DEEPSEEK'
  provider?: string | null; providerLabel?: string | null; model?: string | null
  note?: string; createdAt?: string; updatedAt?: string
}
export interface AiView {
  analysis: AiAnalysis | null; aiConfigured: boolean
  provider?: string | null; providerLabel?: string | null; model?: string | null; maskedKey?: string | null
  agentRemaining?: number; trace?: string[]
}
export interface AiProvider {
  id: string; label: string; baseUrl: string; defaultModel: string; keyUrl: string; keySteps: string
}
export interface AiSettingsView {
  configured: boolean; provider?: string | null; providerLabel?: string | null; model?: string | null
  maskedKey?: string | null; updatedAt?: string | null; verifiedAt?: string | null
  verifyOnSave: boolean; providers: AiProvider[]
}
export interface Compose { draftId?: string; recipients: string; subject: string; body: string; attachments: FileItem[]; inReplyTo?: string }
export interface Page { items: Mail[]; total: number; pages: number; page: number }

export async function api<T = any>(path: string, method = 'GET', body?: unknown): Promise<T> {
  const headers: Record<string, string> = {}
  const token = sessionStorage.getItem('mail-token')
  if (token) headers.Authorization = `Bearer ${token}`
  if (body !== undefined && !(body instanceof FormData)) headers['Content-Type'] = 'application/json'
  const response = await fetch('/api' + path, { method, headers, body: body instanceof FormData ? body : body === undefined ? undefined : JSON.stringify(body) })
  const data = await response.json().catch(() => ({}))
  if (!response.ok) {
    if (response.status === 401 && !path.startsWith('/auth/')) window.dispatchEvent(new Event('mail-session-expired'))
    throw new Error(data.message || '请求未完成，请稍后重试')
  }
  return data
}
export async function attachmentBlob(file: FileItem): Promise<Blob> {
  const response = await fetch('/api/attachments/' + file.id, { headers: { Authorization: `Bearer ${sessionStorage.getItem('mail-token') || ''}` } })
  if (!response.ok) {
    if (response.status === 401) window.dispatchEvent(new Event('mail-session-expired'))
    throw new Error('附件不可用或无权访问')
  }
  return await response.blob()
}
export async function download(file: FileItem) {
  const url = URL.createObjectURL(await attachmentBlob(file))
  const anchor = document.createElement('a'); anchor.href = url; anchor.download = file.filename; anchor.click()
  setTimeout(() => URL.revokeObjectURL(url), 1000)
}
export function previewable(file: FileItem): boolean {
  return /\.(png|jpe?g|gif|webp)$/i.test(file.filename) || (file.size <= 1048576 && /\.(txt|md|csv|json|log|xml|ya?ml)$/i.test(file.filename))
}
export function size(bytes: number) { return bytes < 1024 ? bytes + ' B' : bytes < 1048576 ? (bytes / 1024).toFixed(1) + ' KB' : (bytes / 1048576).toFixed(1) + ' MB' }
