# 私信表情面板设计增量

2026-12-30 用户确认小表情与点按直发的内置表情包；2026-12-31 扩充为 5 套共 45 张原创贴图与系列头像切换栏。基线见 [私信 V3](../DM-DESIGN-V3.md)，首套工单见 [验收范围](../../tasks/done/dm-emoji-stickers/task.md)。

## 1. 范围与数据模型（`frontend/portal/src/utils/dmEmoji.js`）

- 保留 48 个 Unicode 小表情 `DM_EMOJIS`、`insertDmEmoji`（选区按 UTF-16 偏移替换，长度按 Unicode 码点计数，上限 `DM_MAX_TEXT_LENGTH = 1000`）以及 `loadDmSticker(id)` 的全部安全校验。
- 新增 `DM_STICKER_PACKS`（5 套，每套 9 张），顺序固定为：
  1. `mochi`（糯米猫）：沿用原 9 个 ID 与路径 `assets/dm/<id>.png`（`hello`/`ok`/`haha`/`love`/`like`/`cheer`/`thanks`/`sad`/`night`），原 9 个 PNG 文件内容与 sha256 完全不变。
  2. `shiba`（柴犬阿福）：`shiba-morning`（早安）、`shiba-there`（在吗）、`shiba-ok`（收到）、`shiba-like`（点赞）、`shiba-go`（出发）、`shiba-peek`（偷看）、`shiba-cheers`（干杯）、`shiba-please`（拜托）、`shiba-night`（晚安）。
  3. `panda`（打工熊猫）：`panda-checkin`（打卡）、`panda-slack`（摸鱼）、`panda-boss`（收到老板）、`panda-work`（搬砖）、`panda-dizzy`（头大）、`panda-offwork`（下班）、`panda-coffee`（续命）、`panda-read`（已读）、`panda-overtime`（加班中）。
  4. `bunny`（奶油兔）：`bunny-nuzzle`（贴贴）、`bunny-hug`（抱抱）、`bunny-awesome`（好棒）、`bunny-thanks-hard`（辛苦啦）、`bunny-sad`（委屈）、`bunny-love`（爱你）、`bunny-cheer`（加油）、`bunny-thanks`（谢谢）、`bunny-good`（乖乖）。
  5. `duck`（搞怪鸭）：`duck-huh`（啊？）、`duck-wild`（离谱）、`duck-lol`（笑死）、`duck-broken`（破防）、`duck-meh`（就这）、`duck-sour`（酸了）、`duck-yummy`（真香）、`duck-run`（溜了）、`duck-respect`（Respect）。
- 每套结构为 `{ id, name, coverUrl: stickers[0].url, stickers }`；每张结构为 `{ id, label, packId, url }`。
- `DM_STICKERS` 为 5 套按序展平的 45 项扁平数组（前 9 项为糯米猫原 ID，向后兼容既有引用）。
- URL 构造使用单变量模板 `new URL(\`../assets/dm/${relPath}\`, import.meta.url).href`（`relPath` 不带前导或重复斜杠），同时兼容 Node 单测直接导入与 Vite 生产构建静态资产映射（双变量模板会被 Vite 编译为错误查找键，且 `subdir` 尾斜杠叠加会产生 `//` 双斜杠）。

## 2. 面板交互（`frontend/portal/src/components/dm/DmEmojiPicker.vue`）

- 默认仍打开「表情」小表情页，默认态下 DOM 与样式与基线完全一致；「表情包」页顶栏、关闭按钮与键盘 Esc 关闭保持不变。
- 「表情包」页自上而下为：
  1. 系列头像栏 `.dm-picker__packs`（`role="group"`）：5 个按钮复用各套 `coverUrl`，`aria-label="切换表情包：<系列名>"`、`:title="pack.name"`、`:aria-pressed="activePackId === pack.id"`。点击切换不关闭面板；选择通过 `sessionStorage`（键 `dm_sticker_pack`，读写均 `try/catch` 容错并校验合法性）在本次会话内记忆，跨会话刷新回退糯米猫。
  2. 提示栏 `.dm-picker__hint`（`role="status"`）：`canImage=true` 显示 `<当前系列名> · 点按直接发送`；`canImage=false` 显示 `对方回复或关注你后可发送表情包`。
  3. 3×3 贴图网格 `.dm-picker__grid.dm-picker__stickers`：展示 `activePack.stickers` 共 9 张，`img` 固定 1:1 `aspect-ratio` + `object-fit: contain`；按钮 `:disabled="!canImage"`，`sendSticker` 内部仍双重校验 `disabled || !canImage`，点按关闭面板并 `emit('send-sticker', id)`。
- 贴图页独立高度修饰类 `.dm-picker__panel--stickers`（`max-height: min(430px, 56dvh, 100cqh - 200px)`），常规视口 3 行贴图完整可见，320×640 短屏保留基线 composer 安全间距并内部纵向滚动；不改变小表情页的 `max-height`。
- 贴图发送链路完全复用既有 `Messages.vue`：`loadDmSticker`（本地静态资源、精确 ID 白名单、12s `AbortController` 超时、`image/png` MIME 与文件校验）→ `uploadDmImage`（`canImage` 与会话/登录态二次校验）→ `sendMessage`（`buildSendPayload` 要求 `mediaId` 为纯数字字符串，保留原 `clientMsgId`/`mediaId` 重试），保留文字草稿、历史图预览、撤回与私有图片存储语义。后端接口、库表、鉴权与频控零改动。

## 3. 原画切图工艺与素材规格

- 来源：`raw-sheets/{shiba,panda,bunny,duck}-sheet.png`（1024×1024，3×3 绿幕，实测背景 RGB 约 `(20, 246, 12)`，`g - max(r,b)` 中位数约 228）。
- 处理流程：
  1. 按 `g_ex = g - max(r,b)` 估计 alpha：`alpha = clamp((228 - g_ex)/228, 0, 1)`，边缘去绿边（反预乘还原前景 RGB 并对残余绿色做 `g = min(g, max(r,b))` 去溢色），完整保留白色模切描边与黑色文字。
  2. 整图前景掩膜经 15×15 椭圆核形态学闭运算后连通域分组（每套恰好 9 组，按质心映射到 3×3 格），再按组归属回取软边缘像素，避免熊猫底部轻微越格被切断及画布右缘噪点混入。
  3. 裁剪 alpha 外接框，等比缩放至最长边 148px 并居中置于 160×160 透明画布（四周 6px 安全边距），Pillow `FASTOCTREE` 256 色量化 `optimize=True` 保存。
- 结果：36 张新增 PNG 均为 160×160 RGBA/P 透明 PNG、带透明通道，单张大小 5,334～7,455 字节（远小于 25 KB 上限）；连同原 9 张糯米猫共 45 张全部通过 PNG 魔数、尺寸、透明度检查与 Java 17 `ImageIO.read` 解码验证（`hasAlpha() == true`）。

## 4. 验证范围与结果

- 门户单测与覆盖率：Node 24（`v24.24.0`）`--test` 全量 80/80 通过（原有其他测试 75 项零回归；`dmEmoji.test.mjs` 的 `[TC-EMOJI-01]`～`[TC-EMOJI-05]` 覆盖原 4 个用例全部断言，并覆盖 5 套元数据、45 张 PNG 魔数/≤25KB、非法 ID、非 PNG MIME、SPA HTML 回退与 12s 超时校验）；`dmEmoji.js` LCOV 行覆盖 77/77 = 100%。
- 生产构建与素材：`npm --prefix frontend/portal run build` 通过；45 张 160×160 透明 PNG 全部通过 Pillow 与 Java 17 `ImageIO.read` 解码及单张 ≤25KB 校验，兼容糯米猫原 9 个 ID。
- 官方门禁范围：L1（构建与素材）、L3（门户单测）、L5（45 张素材规格与解码）、L6（安全权限、`canImage=false` 禁发、非法 ID/非 PNG/超时拒绝）、L7（小表情上限、预览/撤回/重试与兼容回归）、L9（点图直发、失败复用原 `clientMsgId`/`mediaId` 重试且不重复上传、草稿保留、离页/换号零误上传与零外链）及 coverage 全部通过；预置 E2E 在 mock `mediaId` 修正为符合协议的数字字符串后全部用例通过，基线 `buildSendPayload` ID 校验未改动。
- 视觉与多视口审计：
  - L11 官方 `visualRun` 对照已批准基线：6 组设备×浅深色全部 `ratio = 0`、`errors = []`，满足 `maxDiff: 0`（测试服补齐 `/unread-count`、`/stranger-summary`、`/user/me` 确定性响应后，tablet-light 顶栏头像抖动已消除）。
  - 1440×900、768×1024、390×844、320×640 视口 × 浅/深色共 8 组贴图页审计全部零横向溢出、零提示文字裁切、零控件遮挡、零贴图破图。
- 证据与截图见工单目录 `impl-evidence/`（`node-test-tap.txt`、`node-test-report.json`、`dmEmoji.lcov`、`l1-assets-report.json`、`l11-result.json`、`impl-e2e-report.json`、`screenshots/`）。
