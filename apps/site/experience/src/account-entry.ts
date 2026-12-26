import { useEffect, useState } from 'react'
import { isWebsite } from './data'

// 只根据同源配置选择入口文案。Cookie 的存在不代表会话有效，身份和权限由账号中心核验。
// 不请求昵称、设备或会话详情，不把账号状态写入演示存档。
export function useAccountEntry() {
  const [hasSessionHint, setHint] = useState(false)
  useEffect(() => {
    if (!isWebsite || !['http:', 'https:'].includes(location.protocol)) return
    let channel: BroadcastChannel | undefined
    let pending: AbortController | undefined
    let scheduled: number | undefined
    let closed = false

    async function refresh() {
      if (closed || document.visibilityState === 'hidden') return
      const current = new AbortController()
      pending = current
      const timer = window.setTimeout(() => current.abort(), 4500)
      try {
        const response = await fetch('/api/v1/config', {
          credentials: 'same-origin',
          mode: 'same-origin',
          referrerPolicy: 'no-referrer',
          cache: 'no-store',
          redirect: 'error',
          signal: current.signal,
        })
        if (!response.ok || response.headers.get('content-type')?.split(';')[0].trim() !== 'application/json')
          return
        const config: unknown = await response.json()
        if (current !== pending || current.signal.aborted) return
        if (
          config &&
          typeof config === 'object' &&
          'signedIn' in config &&
          typeof config.signedIn === 'boolean'
        )
          setHint(config.signedIn)
      } catch {
        // 配置不可用时保留原入口，浏览官网及打开账号中心仍可继续。
      } finally {
        window.clearTimeout(timer)
        if (pending === current) pending = undefined
      }
    }
    function schedule() {
      pending?.abort()
      pending = undefined
      window.clearTimeout(scheduled)
      if (!closed && document.visibilityState !== 'hidden') scheduled = window.setTimeout(refresh, 60)
    }
    function resume(event: PageTransitionEvent) {
      if (event.persisted) schedule()
    }
    try {
      channel = new BroadcastChannel('qianlimu-account-session')
      channel.onmessage = (event) => {
        // 通知只用于促使重新读取，绝不采信消息里的身份信息。
        if (event.data === 'changed') schedule()
      }
    } catch {
      // 不支持跨标签页通知时，回到前台仍会同步。
    }
    document.addEventListener('visibilitychange', schedule)
    window.addEventListener('pageshow', resume)
    void refresh()
    return () => {
      closed = true
      window.clearTimeout(scheduled)
      pending?.abort()
      pending = undefined
      document.removeEventListener('visibilitychange', schedule)
      window.removeEventListener('pageshow', resume)
      channel?.close()
    }
  }, [])
  return hasSessionHint
}
