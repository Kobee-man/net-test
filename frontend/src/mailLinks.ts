export interface TextPart { text: string; href?: string }

export function safeUrl(value: string): string | undefined {
  if (!value || value.length > 2048 || /[\s\u0000-\u001f\u007f<>"'\\]/.test(value)) return
  if (/^mailto:/i.test(value)) {
    if (/^[A-Za-z0-9.!#$&*+/=_`{|}~^-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,63}$/.test(value.slice(7))) return value
    return
  }
  if (!/^https?:\/\//i.test(value)) return
  try {
    const url = new URL(value)
    if (!url.hostname || url.username || url.password) return
    return value
  } catch { return }
}

// Match bounded named links first; leave all other text as Vue-escaped text nodes.
export function linkParts(body: string): TextPart[] {
  const pattern = /\[([^\[\]\r\n]{1,200})\]\(([^\s<>\[\]]{1,2048})\)|(?<![\p{L}\p{N}_:/@])(?:https?:\/\/|mailto:)[^\s<>"'\[\]（）。，；！？、]+/giu
  const parts: TextPart[] = []
  let cursor = 0
  for (const match of body.matchAll(pattern)) {
    const index = match.index!
    if (index > cursor) parts.push({ text: body.slice(cursor, index) })
    const named = match[1] !== undefined
    const url = named ? match[2]! : match[0].replace(/[.,;:!?)\}]+$/, '')
    const href = safeUrl(url)
    if (href) {
      parts.push({ text: named ? match[1]! : url, href })
      if (!named && url.length < match[0].length) parts.push({ text: match[0].slice(url.length) })
    } else parts.push({ text: match[0] })
    cursor = index + match[0].length
  }
  if (cursor < body.length) parts.push({ text: body.slice(cursor) })
  return parts
}
