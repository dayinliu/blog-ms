import { describe, it } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { DM_EMOJIS, DM_STICKER_PACKS, DM_STICKERS, insertDmEmoji, loadDmSticker } from '../src/utils/dmEmoji.js'
import { DM_MAX_TEXT_LENGTH, countCodePoints, validateDmImageFile } from '../src/utils/dm.js'

describe('私信表情面板', () => {
  it('[TC-EMOJI-01] 按输入框选区替换并支持连续插入 48 个常用小表情', () => {
    const first = insertDmEmoji('😀你好！', 2, 4, '😂')
    assert.deepEqual(first, { text: '😀😂！', caret: 4 })
    assert.deepEqual(insertDmEmoji(first.text, first.caret, first.caret, '❤️'),
      { text: '😀😂❤️！', caret: 6 })

    assert.equal(DM_EMOJIS.length, 48)
    assert.equal(new Set(DM_EMOJIS.map(([emoji]) => emoji)).size, 48)
    let draft = ''
    let caret = 0
    let expected = ''
    for (const [emoji] of DM_EMOJIS) {
      const next = insertDmEmoji(draft, caret, caret, emoji)
      assert.ok(next)
      draft = next.text
      caret = next.caret
      expected += emoji
      assert.equal(draft, expected)
      assert.equal(caret, expected.length)
      assert.ok(countCodePoints(draft) <= DM_MAX_TEXT_LENGTH)
    }
  })

  it('[TC-EMOJI-02] 按 Unicode 码点校验长度上限 1000 且不截断表情', () => {
    assert.equal(DM_MAX_TEXT_LENGTH, 1000)
    const draft = '好'.repeat(DM_MAX_TEXT_LENGTH - 1)
    assert.equal(insertDmEmoji(draft, 0, 0, '❤️'), null)
    assert.equal(insertDmEmoji(draft, 0, 0, '😂').text, '😂' + draft)
    assert.equal(insertDmEmoji(draft, 0, 1, '❤️').text, '❤️' + draft.slice(1))
    assert.equal(countCodePoints(insertDmEmoji(draft, 0, 0, '😂').text), DM_MAX_TEXT_LENGTH)
  })

  it('[TC-EMOJI-03] 内置 5 套共 45 张贴图元数据完整、唯一且向后兼容糯米猫 9 个 ID', () => {
    assert.deepEqual(DM_STICKER_PACKS.map(p => p.id), ['mochi', 'shiba', 'panda', 'bunny', 'duck'])
    assert.deepEqual(DM_STICKER_PACKS.map(p => p.name), ['糯米猫', '柴犬阿福', '打工熊猫', '奶油兔', '搞怪鸭'])
    const expectedIds = [
      ['hello', 'ok', 'haha', 'love', 'like', 'cheer', 'thanks', 'sad', 'night'],
      ['shiba-morning', 'shiba-there', 'shiba-ok', 'shiba-like', 'shiba-go', 'shiba-peek', 'shiba-cheers', 'shiba-please', 'shiba-night'],
      ['panda-checkin', 'panda-slack', 'panda-boss', 'panda-work', 'panda-dizzy', 'panda-offwork', 'panda-coffee', 'panda-read', 'panda-overtime'],
      ['bunny-nuzzle', 'bunny-hug', 'bunny-awesome', 'bunny-thanks-hard', 'bunny-sad', 'bunny-love', 'bunny-cheer', 'bunny-thanks', 'bunny-good'],
      ['duck-huh', 'duck-wild', 'duck-lol', 'duck-broken', 'duck-meh', 'duck-sour', 'duck-yummy', 'duck-run', 'duck-respect']
    ]
    for (const [index, pack] of DM_STICKER_PACKS.entries()) {
      assert.equal(pack.stickers.length, 9)
      assert.deepEqual(pack.stickers.map(s => s.id), expectedIds[index])
      assert.equal(pack.coverUrl, pack.stickers[0].url)
      for (const s of pack.stickers) {
        assert.equal(typeof s.label, 'string')
        assert.ok(s.label.length > 0)
        assert.equal(s.packId, pack.id)
        assert.equal(typeof s.url, 'string')
        assert.ok(s.url.endsWith(`/${s.id}.png`), `${s.id} url=${s.url}`)
      }
    }
    assert.equal(DM_STICKERS.length, 45)
    assert.equal(new Set(DM_STICKERS.map(s => s.id)).size, 45)
    assert.deepEqual(DM_STICKERS, DM_STICKER_PACKS.flatMap(p => p.stickers))
    assert.deepEqual(DM_STICKERS.slice(0, 9).map(s => s.id), expectedIds[0])
  })

  it('[TC-EMOJI-04] 全部 45 张贴图均以合法 PNG 加载且符合私信图片校验规则', async t => {
    const fetch = t.mock.method(globalThis, 'fetch', async url =>
      new Response(readFileSync(new URL(url)), { headers: { 'Content-Type': 'image/png' } }))
    for (const { id } of DM_STICKERS) {
      const file = await loadDmSticker(id)
      assert.equal(file.name, id + '.png')
      assert.equal(file.type, 'image/png')
      assert.ok(validateDmImageFile(file).ok)
      assert.ok(file.size > 0 && file.size <= 25 * 1024, `${id} size=${file.size}`)
      assert.deepEqual([...new Uint8Array(await file.slice(0, 8).arrayBuffer())],
        [137, 80, 78, 71, 13, 10, 26, 10])
    }
    assert.equal(fetch.mock.callCount(), DM_STICKERS.length)
  })

  it('[TC-EMOJI-05] 拒绝目录外非法 ID、404、非 PNG、SPA HTML 回退与 12s 超时', async t => {
    const fetch = t.mock.method(globalThis, 'fetch', async () =>
      new Response('<html>', { headers: { 'Content-Type': 'text/html' } }))
    for (const badId of ['../other', '../dm/hello', 'shiba/../../etc/passwd', 'shiba/ok', 'unknown', '', null, undefined]) {
      await assert.rejects(loadDmSticker(badId), /未知表情包/)
    }
    assert.equal(fetch.mock.callCount(), 0)

    await assert.rejects(loadDmSticker('hello'), /文件不可用/)
    fetch.mock.mockImplementation(async () =>
      new Response(new Uint8Array([1, 2, 3]), { headers: { 'Content-Type': 'image/webp' } }))
    await assert.rejects(loadDmSticker('shiba-ok'), /文件不可用/)

    fetch.mock.mockImplementation(async () => new Response('', { status: 404 }))
    await assert.rejects(loadDmSticker('hello'), /加载失败/)
    fetch.mock.mockImplementation(async () => new Response('', { status: 500 }))
    await assert.rejects(loadDmSticker('duck-huh'), /加载失败/)

    t.mock.timers.enable({ apis: ['setTimeout'] })
    fetch.mock.mockImplementation(async (url, init) => new Promise((resolve, reject) => {
      init.signal.addEventListener('abort', () => reject(new DOMException('The operation was aborted.', 'AbortError')))
    }))
    const pending = loadDmSticker('shiba-morning')
    const assertion = assert.rejects(pending, err => err?.name === 'AbortError')
    t.mock.timers.tick(12000)
    await assertion
    t.mock.timers.reset()
  })
})
