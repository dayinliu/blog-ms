import { countCodePoints, DM_MAX_TEXT_LENGTH, validateDmImageFile } from './dm.js'

export const DM_EMOJIS = [
  ['😊', '微笑'], ['😂', '笑哭'], ['🤣', '笑翻'], ['😆', '大笑'], ['😁', '露齿笑'], ['🤭', '偷笑'], ['😅', '尬笑'], ['😉', '眨眼'],
  ['😍', '花痴'], ['🥰', '喜欢'], ['😘', '飞吻'], ['😋', '美味'], ['😜', '调皮'], ['😎', '酷'], ['🤩', '崇拜'], ['🥳', '庆祝'],
  ['🤔', '思考'], ['🙃', '倒脸'], ['😏', '坏笑'], ['🙄', '白眼'], ['😳', '脸红'], ['😮', '惊讶'], ['😱', '惊恐'], ['🤯', '震惊'],
  ['🥺', '可怜'], ['😭', '大哭'], ['😢', '流泪'], ['😔', '难过'], ['😤', '哼'], ['😡', '生气'], ['😴', '睡觉'], ['🤗', '抱抱'],
  ['👍', '赞'], ['👎', '踩'], ['👏', '鼓掌'], ['🤝', '握手'], ['🙏', '感谢'], ['💪', '加油'], ['👌', '好的'], ['👋', '挥手'],
  ['❤️', '红心'], ['💔', '心碎'], ['🌹', '玫瑰'], ['🎉', '礼花'], ['🎂', '蛋糕'], ['☕', '咖啡'], ['🔥', '火'], ['🌙', '月亮']
]

function createStickerPack(id, name, items, subdir = '') {
  const stickers = items.map(([stickerId, label]) => {
    const relPath = subdir ? `${subdir}/${stickerId}.png` : `${stickerId}.png`
    return {
      id: stickerId,
      label,
      packId: id,
      url: new URL(`../assets/dm/${relPath}`, import.meta.url).href
    }
  })
  return { id, name, coverUrl: stickers[0].url, stickers }
}

export const DM_STICKER_PACKS = [
  createStickerPack('mochi', '糯米猫', [
    ['hello', '你好'], ['ok', '收到'], ['haha', '哈哈哈'],
    ['love', '比心'], ['like', '赞'], ['cheer', '加油'],
    ['thanks', '谢谢'], ['sad', '委屈'], ['night', '晚安']
  ]),
  createStickerPack('shiba', '柴犬阿福', [
    ['shiba-morning', '早安'], ['shiba-there', '在吗'], ['shiba-ok', '收到'],
    ['shiba-like', '点赞'], ['shiba-go', '出发'], ['shiba-peek', '偷看'],
    ['shiba-cheers', '干杯'], ['shiba-please', '拜托'], ['shiba-night', '晚安']
  ], 'shiba'),
  createStickerPack('panda', '打工熊猫', [
    ['panda-checkin', '打卡'], ['panda-slack', '摸鱼'], ['panda-boss', '收到老板'],
    ['panda-work', '搬砖'], ['panda-dizzy', '头大'], ['panda-offwork', '下班'],
    ['panda-coffee', '续命'], ['panda-read', '已读'], ['panda-overtime', '加班中']
  ], 'panda'),
  createStickerPack('bunny', '奶油兔', [
    ['bunny-nuzzle', '贴贴'], ['bunny-hug', '抱抱'], ['bunny-awesome', '好棒'],
    ['bunny-thanks-hard', '辛苦啦'], ['bunny-sad', '委屈'], ['bunny-love', '爱你'],
    ['bunny-cheer', '加油'], ['bunny-thanks', '谢谢'], ['bunny-good', '乖乖']
  ], 'bunny'),
  createStickerPack('duck', '搞怪鸭', [
    ['duck-huh', '啊？'], ['duck-wild', '离谱'], ['duck-lol', '笑死'],
    ['duck-broken', '破防'], ['duck-meh', '就这'], ['duck-sour', '酸了'],
    ['duck-yummy', '真香'], ['duck-run', '溜了'], ['duck-respect', 'Respect']
  ], 'duck')
]

export const DM_STICKERS = DM_STICKER_PACKS.flatMap(pack => pack.stickers)

// textarea 选区按 UTF-16 偏移，服务端长度按 Unicode 码点。
export function insertDmEmoji(draft, start, end, emoji) {
  const text = draft.slice(0, start) + emoji + draft.slice(end)
  if (countCodePoints(text) > DM_MAX_TEXT_LENGTH) return null
  return { text, caret: start + emoji.length }
}

export async function loadDmSticker(id) {
  const sticker = DM_STICKERS.find(item => item.id === id)
  if (!sticker) throw new Error('未知表情包')
  const controller = new AbortController()
  const timeout = setTimeout(() => controller.abort(), 12000)
  try {
    const response = await fetch(sticker.url, { signal: controller.signal })
    if (!response.ok) throw new Error('表情包加载失败')
    const blob = await response.blob()
    const file = new File([blob], `${id}.png`, { type: blob.type })
    if (file.type !== 'image/png' || !validateDmImageFile(file).ok) throw new Error('表情包文件不可用')
    return file
  } finally {
    clearTimeout(timeout)
  }
}
