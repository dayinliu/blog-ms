import { describe, it } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { DM_EMOJIS, DM_STICKERS, insertDmEmoji, loadDmSticker } from '../src/utils/dmEmoji.js'
import { DM_MAX_TEXT_LENGTH, validateDmImageFile } from '../src/utils/dm.js'

describe('私信表情面板', () => {
  it('按输入框选区替换，光标可以继续插入表情', () => {
    const first = insertDmEmoji('😀你好！', 2, 4, '😂')
    assert.deepEqual(first, { text: '😀😂！', caret: 4 })
    assert.deepEqual(insertDmEmoji(first.text, first.caret, first.caret, '❤️'),
      { text: '😀😂❤️！', caret: 6 })
  })

  it('按码点校验替换后的长度，不截断表情', () => {
    const draft = '好'.repeat(DM_MAX_TEXT_LENGTH - 1)
    assert.equal(insertDmEmoji(draft, 0, 0, '❤️'), null)
    assert.equal(insertDmEmoji(draft, 0, 0, '😂').text, '😂' + draft)
    assert.equal(insertDmEmoji(draft, 0, 1, '❤️').text, '❤️' + draft.slice(1))
    assert.equal(new Set(DM_EMOJIS.map(([emoji]) => emoji)).size, DM_EMOJIS.length)
  })

  it('每张内置贴图都能以合法的 PNG 文件发送', async t => {
    const fetch = t.mock.method(globalThis, 'fetch', async url =>
      new Response(readFileSync(new URL(url)), { headers: { 'Content-Type': 'image/png' } }))
    assert.deepEqual(DM_STICKERS.map(s => s.id), [
      'hello', 'ok', 'haha', 'love', 'like', 'cheer', 'thanks', 'sad', 'night'
    ])
    for (const { id } of DM_STICKERS) {
      const file = await loadDmSticker(id)
      assert.equal(file.name, id + '.png')
      assert.ok(validateDmImageFile(file).ok)
      assert.deepEqual([...new Uint8Array(await file.slice(0, 8).arrayBuffer())],
        [137, 80, 78, 71, 13, 10, 26, 10])
    }
    assert.equal(fetch.mock.callCount(), DM_STICKERS.length)
  })

  it('拒绝目录外的资源、加载失败和 SPA 回退页面', async t => {
    const fetch = t.mock.method(globalThis, 'fetch', async () => new Response('<html>'))
    await assert.rejects(loadDmSticker('../other'), /未知表情包/)
    assert.equal(fetch.mock.callCount(), 0)
    await assert.rejects(loadDmSticker('hello'), /文件不可用/)
    fetch.mock.mockImplementation(async () => new Response('', { status: 404 }))
    await assert.rejects(loadDmSticker('hello'), /加载失败/)
  })
})
