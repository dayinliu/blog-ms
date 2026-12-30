/**
 * 私信功能核心工具、接口契约、代理与安全回归测试（node:test，无 DOM 依赖）
 *
 * 运行：node --test frontend/portal/tests/dm.test.mjs
 */
import { describe, it } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { fileURLToPath, pathToFileURL } from 'node:url'
import { registerHooks } from 'node:module'
import path from 'node:path'

import {
  asIdString,
  compareDecimalId,
  countCodePoints,
  buildSendPayload,
  generateClientMsgId,
  validateDmImageFile,
  isValidImageBlobResponse,
  parseBlobError,
  buildDmWsUrl,
  buildDmWsProtocols,
  computeReconnectDelay,
  createEventDeduper,
  normalizeReportTargetId,
  formatUnreadBadge,
  isWithinRecallWindow,
  mergeMessagesAscending,
  filterMessagesAfterClearMark,
  reconcileRevalidatedMessages,
  DM_MAX_IMAGE_BYTES,
  DM_MAX_BLOB_ERROR_BYTES,
  DM_PING_INTERVAL_MS,
  DM_HEARTBEAT_TIMEOUT_MS
} from '../src/utils/dm.js'

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..')
const read = (rel) => readFileSync(path.join(ROOT, rel), 'utf8').replace(/\r/g, '')

// 通过 Node 24 同步 resolve hook 直接导入并测试真实 src/composables/useDmSocket.js
const STUB_DM_API_URL = 'data:text/javascript,export const requestWsTicket = async () => { throw new Error("stub") }'
const REAL_UTILS_DM_URL = pathToFileURL(path.join(ROOT, 'src/utils/dm.js')).href
registerHooks({
  resolve(specifier, context, nextResolve) {
    if (specifier === '@/api/dm') {
      return { url: STUB_DM_API_URL, shortCircuit: true }
    }
    if (specifier === '@/utils/dm') {
      return { url: REAL_UTILS_DM_URL, shortCircuit: true }
    }
    return nextResolve(specifier, context)
  }
})
const { useDmSocket } = await import('../src/composables/useDmSocket.js')

const flushMicrotasks = async (turns = 6) => {
  for (let i = 0; i < turns; i += 1) {
    await Promise.resolve()
  }
}

function createSocketHarness(ticketFetcher) {
  const sockets = []
  const timers = new Map()
  const intervals = new Map()
  let nextTimerId = 1
  const statusHistory = []
  const events = []
  let reconnectCount = 0

  class FakeWebSocket {
    constructor(url, protocols) {
      this.url = url
      this.protocols = protocols
      this.readyState = 0
      this.sent = []
      this.closedWith = null
      this.onopen = null
      this.onmessage = null
      this.onerror = null
      this.onclose = null
      sockets.push(this)
    }
    send(payload) {
      this.sent.push(payload)
    }
    close(code, reason) {
      this.closedWith = { code, reason }
      this.readyState = 3
    }
    emitOpen() {
      this.readyState = 1
      this.onopen?.()
    }
    emitMessage(data) {
      this.onmessage?.({ data: typeof data === 'string' ? data : JSON.stringify(data) })
    }
    emitClose(code) {
      this.readyState = 3
      this.onclose?.({ code })
    }
  }

  const client = useDmSocket({
    autoCleanup: false,
    ticketFetcher,
    WebSocketImpl: FakeWebSocket,
    getLocation: () => ({ protocol: 'https:', host: 'blog.example.com' }),
    setTimer: (fn, ms) => {
      const id = nextTimerId++
      timers.set(id, { fn, ms })
      return id
    },
    clearTimer: (id) => {
      timers.delete(id)
    },
    setIntervalFn: (fn, ms) => {
      const id = nextTimerId++
      intervals.set(id, { fn, ms })
      return id
    },
    clearIntervalFn: (id) => {
      intervals.delete(id)
    },
    onEvent: (e) => events.push(e),
    onReconnect: () => {
      reconnectCount += 1
    },
    onStatusChange: (s) => statusHistory.push(s)
  })

  return {
    client,
    sockets,
    timers,
    intervals,
    statusHistory,
    events,
    getReconnectCount: () => reconnectCount,
    runNextTimer() {
      const entry = timers.entries().next().value
      if (!entry) return null
      const [id, { fn, ms }] = entry
      timers.delete(id)
      fn()
      return ms
    },
    tickIntervals() {
      for (const { fn } of [...intervals.values()]) {
        fn()
      }
    }
  }
}

describe('ID 精度与消息构造（src/utils/dm.js）', () => {
  it('asIdString 保留超过 MAX_SAFE_INTEGER 的十进制字符串并拒绝非法值', () => {
    const huge = '9007199254740993123456'
    assert.equal(asIdString(huge), huge)
    assert.equal(asIdString(''), '')
    assert.equal(asIdString(null), '')
    assert.throws(() => asIdString('123abc'), /非法 ID/)
    assert.throws(() => asIdString('-1'), /非法 ID/)
  })

  it('compareDecimalId 使用 BigInt 精确比较超大 ID', () => {
    assert.equal(compareDecimalId('90071992547409931234', '90071992547409931235'), -1)
    assert.equal(compareDecimalId('90071992547409931235', '90071992547409931235'), 0)
    assert.equal(compareDecimalId('100', '99'), 1)
  })

  it('buildSendPayload 严格剔除多余字段并区分 TEXT/IMAGE', () => {
    const uuid = '9F7C0B08-9FBD-49DB-9B22-52C545324A4B'
    const textBody = buildSendPayload({
      peerId: '9007199254740993123',
      clientMsgId: uuid,
      type: 'TEXT',
      text: '第一行\r\n第二行',
      mediaId: '999',
      senderId: '1',
      unlocked: true
    })
    assert.deepEqual(textBody, {
      peerId: '9007199254740993123',
      clientMsgId: uuid.toLowerCase(),
      type: 'TEXT',
      text: '第一行\n第二行'
    })

    const imageBody = buildSendPayload({
      peerId: '102',
      clientMsgId: uuid,
      type: 'IMAGE',
      mediaId: '9007199254740993999',
      text: 'ignored',
      url: 'https://evil.example/x.png'
    })
    assert.deepEqual(imageBody, {
      peerId: '102',
      clientMsgId: uuid.toLowerCase(),
      type: 'IMAGE',
      mediaId: '9007199254740993999'
    })
  })

  it('generateClientMsgId 生成小写标准 UUID v4', () => {
    const id = generateClientMsgId()
    assert.match(id, /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/)
  })

  it('countCodePoints 正确统计 emoji 码点', () => {
    assert.equal(countCodePoints('😀a中'), 3)
  })
})

describe('图片校验与 Blob 防误渲染', () => {
  it('validateDmImageFile 校验格式、MIME 与 5MB 上限', () => {
    assert.equal(validateDmImageFile({ name: 'a.jpg', type: 'image/jpeg', size: 1024 }).ok, true)
    assert.equal(validateDmImageFile({ name: 'b.PNG', type: 'image/png', size: DM_MAX_IMAGE_BYTES }).ok, true)
    assert.equal(validateDmImageFile({ name: 'c.webp', type: 'image/webp', size: 100 }).ok, true)
    assert.equal(validateDmImageFile({ name: 'd.gif', type: 'image/gif', size: 100 }).ok, true)
    assert.equal(validateDmImageFile({ name: 'e.svg', type: 'image/svg+xml', size: 100 }).ok, false)
    assert.equal(validateDmImageFile({ name: 'f.jpg', type: 'text/plain', size: 100 }).ok, false)
    assert.equal(validateDmImageFile({ name: 'g.png', type: 'image/png', size: DM_MAX_IMAGE_BYTES + 1 }).ok, false)
    assert.equal(validateDmImageFile({ name: 'h.png', type: 'image/png', size: 0 }).ok, false)
  })

  it('isValidImageBlobResponse 仅允许白名单位图 MIME，拒绝 SVG、404/403/401/200 JSON 与空 Blob', () => {
    assert.equal(isValidImageBlobResponse({ status: 200, data: { type: 'image/png', size: 120 } }), true)
    assert.equal(isValidImageBlobResponse({ status: 200, data: { type: 'IMAGE/JPEG', size: 50 } }), true)
    assert.equal(isValidImageBlobResponse({ status: 200, data: { type: 'image/webp', size: 50 } }), true)
    assert.equal(isValidImageBlobResponse({ status: 200, data: { type: 'image/gif', size: 50 } }), true)
    assert.equal(isValidImageBlobResponse({ status: 200, data: { type: 'image/svg+xml', size: 120 } }), false)
    assert.equal(isValidImageBlobResponse({ status: 404, data: { type: 'application/json', size: 42 } }), false)
    assert.equal(isValidImageBlobResponse({ status: 403, data: { type: 'application/json', size: 42 } }), false)
    assert.equal(isValidImageBlobResponse({ status: 401, data: { type: 'image/png', size: 42 } }), false)
    assert.equal(isValidImageBlobResponse({ status: 200, data: { type: 'application/json', size: 42 } }), false)
    assert.equal(isValidImageBlobResponse({ status: 200, data: { type: 'image/png', size: 0 } }), false)
  })

  it('parseBlobError 正常解析 JSON 并在超过 65536 字节时返回安全降级错误对象', async () => {
    const okErr = await parseBlobError({
      type: 'application/json',
      size: 40,
      text: async () => JSON.stringify({ code: 40401, message: '图片已撤回' })
    })
    assert.deepEqual(okErr, { code: 40401, message: '图片已撤回' })

    let textCalled = false
    const tooLarge = await parseBlobError({
      type: 'application/json',
      size: DM_MAX_BLOB_ERROR_BYTES + 1,
      text: async () => {
        textCalled = true
        return '{"code":500,"message":"boom"}'
      }
    })
    assert.equal(textCalled, false)
    assert.deepEqual(tooLarge, { code: null, message: '图片暂不可用' })

    const nonJson = await parseBlobError({
      type: 'image/png',
      size: 16,
      text: async () => 'binary'
    })
    assert.equal(nonJson, null)
  })
})

describe('WebSocket 地址、重连与去重', () => {
  it('buildDmWsUrl 仅返回同源无查询串路径', () => {
    assert.equal(
      buildDmWsUrl({ protocol: 'http:', host: 'localhost:5173' }),
      'ws://localhost:5173/api/v1/interaction/dm/ws'
    )
    assert.equal(
      buildDmWsUrl({ protocol: 'https:', host: 'blog.example.com' }),
      'wss://blog.example.com/api/v1/interaction/dm/ws'
    )
  })

  it('buildDmWsProtocols 仅包含 dm.v1 与一次性票据子协议', () => {
    assert.deepEqual(buildDmWsProtocols('abc_123-xyz'), ['dm.v1', 'ticket.abc_123-xyz'])
    assert.throws(() => buildDmWsProtocols(''), /无效/)
  })

  it('computeReconnectDelay 遵守 1/2/4/8/16/30s 指数退避加抖动', () => {
    const mid = () => 0.5 // 0 抖动
    assert.deepEqual(
      [0, 1, 2, 3, 4, 5, 10].map((a) => computeReconnectDelay(a, mid)),
      [1000, 2000, 4000, 8000, 16000, 30000, 30000]
    )
  })

  it('createEventDeduper 去重并在超过上限后淘汰旧事件', () => {
    const d = createEventDeduper(2)
    assert.equal(d.markAndCheck('e1'), false)
    assert.equal(d.markAndCheck('e1'), true)
    assert.equal(d.markAndCheck('e2'), false)
    assert.equal(d.markAndCheck('e3'), false)
    assert.equal(d.size(), 2)
    assert.equal(d.markAndCheck('e1'), false)
  })
})

describe('举报 ID、未读角标、撤回窗口与消息合并', () => {
  it('normalizeReportTargetId 保持大整数字符串原样', () => {
    const huge = '900719925474099312345'
    assert.strictEqual(normalizeReportTargetId(huge), huge)
    assert.strictEqual(normalizeReportTargetId(42), 42)
  })

  it('formatUnreadBadge 零隐藏、99+ 封顶', () => {
    assert.equal(formatUnreadBadge(0), '')
    assert.equal(formatUnreadBadge(9), '9')
    assert.equal(formatUnreadBadge(99), '99')
    assert.equal(formatUnreadBadge(100), '99+')
  })

  it('isWithinRecallWindow 以服务端 recallDeadline 为准', () => {
    const deadline = '2026-12-30T13:02:00.000+08:00'
    assert.equal(isWithinRecallWindow({ recallDeadline: deadline }, Date.parse('2026-12-30T13:01:59.000+08:00')), true)
    assert.equal(isWithinRecallWindow({ recallDeadline: deadline }, Date.parse('2026-12-30T13:02:01.000+08:00')), false)
    assert.equal(isWithinRecallWindow({ recallDeadline: deadline, recalledAt: '2026-12-30T13:01:00.000+08:00' }, Date.parse('2026-12-30T13:01:10.000+08:00')), false)
  })

  it('mergeMessagesAscending 正序合并且撤回状态不回退', () => {
    const existing = [
      { id: '9007199254740993002', type: 'TEXT', text: null, recalledAt: '2026-12-30T13:01:00.000+08:00' },
      { id: '9007199254740993001', type: 'TEXT', text: 'hi', recalledAt: null }
    ]
    const incoming = [
      { id: '9007199254740993002', type: 'TEXT', text: '迟到原文', recalledAt: null },
      { id: '9007199254740993003', type: 'TEXT', text: 'new', recalledAt: null }
    ]
    const merged = mergeMessagesAscending(existing, incoming)
    assert.deepEqual(
      merged.map((m) => m.id),
      ['9007199254740993001', '9007199254740993002', '9007199254740993003']
    )
    assert.equal(merged[1].text, null)
    assert.ok(merged[1].recalledAt)
  })

  it('reconcileRevalidatedMessages 处理跨端单侧清除空页、权威重置、水位断层与正常历史合并', () => {
    // 1. 另一端已单侧清除/隐藏（服务端返回空页）
    const cleared = reconcileRevalidatedMessages(
      [{ id: '10', type: 'TEXT', text: '旧消息' }],
      { list: [], hasMore: false }
    )
    assert.deepEqual(cleared, { cleared: true, reset: true, messages: [] })

    // 2. hasMore === false：剔除本地残留旧历史，且保留同 ID 的单调撤回态
    const resetFull = reconcileRevalidatedMessages(
      [
        { id: '1', type: 'TEXT', text: '已清除旧消息' },
        { id: '11', type: 'TEXT', text: null, recalledAt: '2026-12-30T14:00:00+08:00' }
      ],
      {
        list: [
          { id: '11', type: 'TEXT', text: '迟到原文', recalledAt: null },
          { id: '12', type: 'TEXT', text: '新消息', recalledAt: null }
        ],
        hasMore: false
      }
    )
    assert.equal(resetFull.cleared, false)
    assert.equal(resetFull.reset, true)
    assert.deepEqual(resetFull.messages.map((m) => m.id), ['11', '12'])
    assert.equal(resetFull.messages[0].text, null)

    // 3. hasMore === true 且本地最新消息早于服务端最旧可见消息（断层）→ 重置
    const gapReset = reconcileRevalidatedMessages(
      [{ id: '1', type: 'TEXT', text: '太旧' }],
      {
        list: [
          { id: '50', type: 'TEXT', text: 'a' },
          { id: '51', type: 'TEXT', text: 'b' }
        ],
        hasMore: true
      }
    )
    assert.equal(gapReset.reset, true)
    assert.deepEqual(gapReset.messages.map((m) => m.id), ['50', '51'])

    // 4. hasMore === true 且窗口连续重叠（正常上拉翻过历史）→ 保留更早历史
    const mergedNormal = reconcileRevalidatedMessages(
      [
        { id: '1', type: 'TEXT', text: 'earlier' },
        { id: '2', type: 'TEXT', text: 'overlap' }
      ],
      {
        list: [
          { id: '2', type: 'TEXT', text: 'overlap' },
          { id: '3', type: 'TEXT', text: 'newest' }
        ],
        hasMore: true
      }
    )
    assert.equal(mergedNormal.cleared, false)
    assert.equal(mergedNormal.reset, false)
    assert.deepEqual(mergedNormal.messages.map((m) => m.id), ['1', '2', '3'])
  })

  it('filterMessagesAfterClearMark 按 clearedUpToId 精确剔除 <= 水位的旧消息（支持超大 ID）', () => {
    const msgs = [
      { id: '9007199254740993001', text: 'old-1' },
      { id: '9007199254740993005', text: 'at-mark' },
      { id: '9007199254740993006', text: 'after-mark' },
      { id: '9007199254740993010', text: 'newest' }
    ]
    const filtered = filterMessagesAfterClearMark(msgs, '9007199254740993005')
    assert.deepEqual(
      filtered.map((m) => m.id),
      ['9007199254740993006', '9007199254740993010']
    )
    // 水位为空/0 时保持原数组
    assert.deepEqual(filterMessagesAfterClearMark(msgs, '0'), msgs)
    assert.deepEqual(filterMessagesAfterClearMark(msgs, null), msgs)
    assert.deepEqual(filterMessagesAfterClearMark(msgs, ''), msgs)
    assert.deepEqual(filterMessagesAfterClearMark([], '10'), [])
  })
})

describe('useDmSocket 运行期状态机（src/composables/useDmSocket.js）', () => {
  it('正常签票建连（子协议携票、无 query）与 PING/PONG 心跳', async () => {
    let ticketCalls = 0
    const h = createSocketHarness(async () => {
      ticketCalls += 1
      return { ticket: 'tkt_abc_123' }
    })

    h.client.connect()
    await flushMicrotasks()

    assert.equal(ticketCalls, 1)
    assert.equal(h.sockets.length, 1)
    assert.equal(h.sockets[0].url, 'wss://blog.example.com/api/v1/interaction/dm/ws')
    assert.deepEqual(h.sockets[0].protocols, ['dm.v1', 'ticket.tkt_abc_123'])

    h.sockets[0].emitOpen()
    assert.equal(h.client.status.value, 'connected')
    assert.equal(h.client.connected.value, true)
    assert.equal(h.intervals.size, 1)
    const [{ ms }] = h.intervals.values()
    assert.equal(ms, DM_PING_INTERVAL_MS)

    // 触发心跳发送 PING 并模拟 PONG 应答
    h.tickIntervals()
    assert.deepEqual(h.sockets[0].sent, [JSON.stringify({ type: 'PING' })])
    h.sockets[0].emitMessage({ type: 'PONG' })
    assert.equal(h.events.length, 0)

    // stop() 清理定时器与状态
    h.client.stop()
    assert.equal(h.client.status.value, 'idle')
    assert.equal(h.client.connected.value, false)
    assert.equal(h.intervals.size, 0)
    assert.equal(h.timers.size, 0)
  })

  it('心跳超时触发断线并进入指数退避重连', async () => {
    const origNow = Date.now
    let now = 1_000_000
    Date.now = () => now
    try {
      const h = createSocketHarness(async () => ({ ticket: 'tkt_hb' }))
      h.client.connect()
      await flushMicrotasks()
      h.sockets[0].emitOpen()

      now += DM_HEARTBEAT_TIMEOUT_MS + 1000
      h.tickIntervals()
      assert.equal(h.client.status.value, 'reconnecting')
      assert.equal(h.timers.size, 1)
      h.client.stop()
    } finally {
      Date.now = origNow
    }
  })

  it('收到 1008 / 4401 / 4403 关闭码立即停止盲重连', async () => {
    for (const [code, expectedStatus] of [
      [1008, 'forbidden'],
      [4401, 'revoked'],
      [4403, 'forbidden']
    ]) {
      const h = createSocketHarness(async () => ({ ticket: `tkt_${code}` }))
      h.client.connect()
      await flushMicrotasks()
      h.sockets[0].emitOpen()
      h.sockets[0].emitClose(code)

      assert.equal(h.client.status.value, expectedStatus, `关闭码 ${code} 状态应为 ${expectedStatus}`)
      assert.equal(h.client.connected.value, false)
      assert.equal(h.timers.size, 0, `关闭码 ${code} 禁止安排重连定时器`)
      assert.equal(h.intervals.size, 0)
    }
  })

  it('非致命断连（1006）触发指数退避重连并在重开后回调 onReconnect', async () => {
    const origRandom = Math.random
    Math.random = () => 0.5
    try {
      let seq = 0
      const h = createSocketHarness(async () => ({ ticket: `tkt_${++seq}` }))
      h.client.connect()
      await flushMicrotasks()
      h.sockets[0].emitOpen()
      assert.equal(h.getReconnectCount(), 0)

      // 第 1 次 1006 → 1000ms
      h.sockets[0].emitClose(1006)
      assert.equal(h.client.status.value, 'reconnecting')
      assert.equal(h.runNextTimer(), 1000)
      await flushMicrotasks()
      assert.equal(h.sockets.length, 2)

      // 第 2 次建连前直接 1006 → 2000ms
      h.sockets[1].emitClose(1006)
      assert.equal(h.runNextTimer(), 2000)
      await flushMicrotasks()
      assert.equal(h.sockets.length, 3)

      // 重开后触发 onReconnect 补偿回调
      h.sockets[2].emitOpen()
      assert.equal(h.client.status.value, 'connected')
      assert.equal(h.getReconnectCount(), 1)
      h.client.stop()
    } finally {
      Math.random = origRandom
    }
  })

  it('收到 SESSION_REVOKED 帧停止重连并转发事件', async () => {
    const h = createSocketHarness(async () => ({ ticket: 'tkt_rev' }))
    h.client.connect()
    await flushMicrotasks()
    h.sockets[0].emitOpen()
    h.sockets[0].emitMessage({ type: 'SESSION_REVOKED', eventId: 'ev-1' })

    assert.equal(h.client.status.value, 'revoked')
    assert.equal(h.timers.size, 0)
    assert.equal(h.intervals.size, 0)
    assert.equal(h.events.length, 1)
    assert.equal(h.events[0].type, 'SESSION_REVOKED')
  })
})

describe('代理配置与安全静态契约', () => {
  it('.env.development 使用空 VITE_API_BASE 走同源相对路径', () => {
    const env = read('.env.development')
    assert.match(env, /^VITE_API_BASE=\s*$/m)
  })

  it('vite.config.js 配置精确 WS 代理与 /api REST 代理（均为 changeOrigin: false）', () => {
    const vite = read('vite.config.js')
    assert.match(vite, /\^\/api\/v1\/interaction\/dm\/ws\$/)
    assert.match(vite, /target:\s*'ws:\/\/localhost:8080'/)
    assert.match(vite, /ws:\s*true/)
    assert.match(vite, /changeOrigin:\s*false/)
    assert.match(vite, /'\/api':\s*\{[\s\S]*?target:\s*'http:\/\/localhost:8080'[\s\S]*?changeOrigin:\s*false/)
  })

  it('router/index.js 私信路由 name 统一为小写 kebab-case', () => {
    const router = read('src/router/index.js')
    assert.match(router, /path:\s*'\/messages',[\s\S]*?name:\s*'messages'/)
    assert.match(router, /path:\s*'\/messages\/:conversationId',[\s\S]*?name:\s*'message-detail'/)
  })

  it('Messages.vue 具备切会话防串态、重置 sending/uploading、新建首条防闪烁与多页补偿/跨端清除水位同步', () => {
    const messagesVue = read('src/views/Messages.vue')
    assert.match(messagesVue, /const isStillActive = \(\) => seq === threadSeq/)
    assert.match(messagesVue, /skipNextRouteOpenConvId/)
    assert.match(messagesVue, /DM_MAX_COMPENSATE_PAGES/)
    assert.match(messagesVue, /reconcileRevalidatedMessages/)
    assert.match(messagesVue, /filterMessagesAfterClearMark/)
    assert.match(messagesVue, /const lookupSeq = \+\+threadSeq/)
    assert.match(messagesVue, /:is-mobile="isMobile"/)

    const openConvMatch = messagesVue.match(/async function openConversationById\([\s\S]*?\n\}/)
    assert.ok(openConvMatch, '应存在 openConversationById 函数')
    assert.match(openConvMatch[0], /sending\.value\s*=\s*false/)
    assert.match(openConvMatch[0], /uploading\.value\s*=\s*false/)
  })

  it('DmImage.vue 与 api/dm.js 透传 AbortController.signal 中断在途下载', () => {
    const dmApi = read('src/api/dm.js')
    const dmImg = read('src/components/dm/DmImage.vue')
    assert.match(dmApi, /loadDmImage\(messageId,\s*\{\s*signal\s*\}\s*=\s*\{\}\)/)
    assert.match(dmApi, /parseBlobError/)
    assert.match(dmImg, /new AbortController\(\)/)
    assert.match(dmImg, /abortInFlight\(\)/)
  })

  it('R1-11 顶栏徽标防压盖、无障碍属性、移动端 placeholder 与 44px 热区', () => {
    const appVue = read('src/App.vue')
    const mainCss = read('src/styles/main.css')
    const composer = read('src/components/dm/MessageComposer.vue')
    const thread = read('src/components/dm/MessageThread.vue')
    assert.match(appVue, /class="dm-header-badge"/)
    assert.match(appVue, /class="bell-header-badge"/)
    assert.match(appVue, /type="button" class="write-btn"/)
    assert.match(appVue, /aria-label="通知"/)
    assert.match(mainCss, /\.dm-header-badge/)
    assert.match(composer, /isMobile:\s*\{\s*type:\s*Boolean/)
    assert.match(composer, /输入私信内容…/)
    assert.match(composer, /当前不可发送消息/)
    assert.match(thread, /min-height:\s*44px/)
  })

  it('request.js 友好解析 HTTP 429 + 40901 + Retry-After', () => {
    const req = read('src/api/request.js')
    assert.match(req, /status === 429/)
    assert.match(req, /40901/)
    assert.match(req, /retry-after/)
  })

  it('src/api/dm.js 严禁 Number() 强转 ID 并校验 Blob 响应', () => {
    const dmApi = read('src/api/dm.js')
    assert.doesNotMatch(dmApi, /\bNumber\(/)
    assert.match(dmApi, /validateStatus:\s*\(\)\s*=>\s*true/)
    assert.match(dmApi, /responseType:\s*'blob'/)
    assert.match(dmApi, /isValidImageBlobResponse/)
    assert.match(dmApi, /URL\.createObjectURL/)
    assert.match(dmApi, /URL\.revokeObjectURL/)
  })

  it('useDmSocket.js 走 ws-ticket + 子协议且停止 401/403 盲重试', () => {
    const ws = read('src/composables/useDmSocket.js')
    assert.match(ws, /ticketFetcher/)
    assert.match(ws, /buildDmWsProtocols/)
    assert.match(ws, /PING/)
    assert.match(ws, /SESSION_REVOKED/)
    assert.match(ws, /stoppedByAuth\s*=\s*true/)
    assert.doesNotMatch(ws, /\?token=|\?ticket=/)
  })

  it('ReportDialog.vue 支持 MESSAGE 并透传字符串 targetId', () => {
    const dialog = read('src/components/ReportDialog.vue')
    assert.match(dialog, /targetType === 'MESSAGE'/)
    assert.match(dialog, /normalizeReportTargetId\(props\.targetId\)/)
    assert.doesNotMatch(dialog, /Number\(props\.targetId\)/)
  })

  it('MessageThread.vue 纯文本防 XSS 且无 console 泄密', () => {
    const files = [
      'src/api/dm.js',
      'src/composables/useDmSocket.js',
      'src/stores/dm.js',
      'src/views/Messages.vue',
      'src/components/dm/ConversationList.vue',
      'src/components/dm/MessageThread.vue',
      'src/components/dm/MessageComposer.vue',
      'src/components/dm/DmImage.vue',
      'src/components/dm/PrivacyPanel.vue'
    ]
    for (const file of files) {
      const src = read(file)
      assert.doesNotMatch(src, /\bv-html\b/, `${file} 禁止使用 v-html`)
      assert.doesNotMatch(src, /\bconsole\.(log|info|debug|warn|error)\b/, `${file} 禁止输出调试日志`)
    }
    const thread = read('src/components/dm/MessageThread.vue')
    assert.match(thread, /overflow-wrap:\s*anywhere/)
    const img = read('src/components/dm/DmImage.vue')
    assert.match(img, /revokeDmImageUrl/)
    assert.match(img, /Escape/)
  })
})
