/**
 * 布局与导航结构测试（node:test，无构建依赖）
 *
 * 覆盖范围（对应验收 AC2：内页层次清楚、窄屏无横溢、保留交互）：
 *   1. 共享布局骨架 App.vue —— 顶栏 / 主内容 / 页脚三段式与导航项
 *   2. 导航高亮 activeNav 的映射行为（从源码提取 computed 求值）
 *   3. 顶栏交互保留 —— 搜索联想与回车跳转、写文章、消息铃铛、登录注册、用户菜单、未读轮询
 *   4. 路由表完整性 router/index.js —— 全部路由可解析、组件文件真实存在
 *   5. 路由守卫与体验 —— requiresAuth 集合、登录回跳、catch-all、文档标题、滚动复位
 *   6. 全局样式 main.css —— 断点阶梯、900px/560px 收缩规则、防横溢护栏
 *   7. 内页统一层次 —— 各视图以 .portal-container 为根，无未收敛的固定大宽度
 *
 * 运行：cd frontend/portal && node --test tests/layout.test.mjs
 * 仅读取 src/ 下源码做结构断言，不写任何 src 文件。
 */
import { describe, it } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync, existsSync } from 'node:fs'
import { fileURLToPath } from 'node:url'
import path from 'node:path'

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..')
const read = (rel) => readFileSync(path.join(ROOT, rel), 'utf8').replace(/\r/g, '')

const appVue = read('src/App.vue')
const routerSrc = read('src/router/index.js')
const css = read('src/styles/main.css')
const appTemplate = appVue.slice(appVue.indexOf('<template>'))

/** 去掉块级注释，避免注释里的示例文本干扰匹配 */
const cssBody = css.replace(/\/\*[\s\S]*?\*\//g, '')

/** 提取命中的第一段，未命中则断言失败并给出可读信息 */
function mustMatch(re, src, label) {
  const m = src.match(re)
  assert.ok(m, `应能从源码中匹配到：${label}`)
  return m
}

/** 提取 .selector { ... } 或 @media (...) { ... } 的花括号块 */
function cssBlock(selector, label) {
  const idx = cssBody.indexOf(selector)
  assert.ok(idx >= 0, `main.css 中应存在 ${label || selector}`)
  const open = cssBody.indexOf('{', idx)
  let depth = 0
  for (let i = open; i < cssBody.length; i++) {
    if (cssBody[i] === '{') depth++
    else if (cssBody[i] === '}') {
      depth--
      if (depth === 0) return cssBody.slice(open + 1, i)
    }
  }
  assert.ok(false, `main.css 中 ${label || selector} 花括号块不闭合`)
}

/** 从 router/index.js 源码解析路由表：path/name/component/requiresAuth/title/redirect */
function parseRoutes(src) {
  const from = src.indexOf('const routes')
  const to = src.indexOf('const router =')
  const arraySrc = src.slice(from, to)
  const marks = [...arraySrc.matchAll(/path:\s*'([^']+)'/g)]
  return marks.map((m, i) => {
    const seg = arraySrc.slice(m.index, i + 1 < marks.length ? marks[i + 1].index : undefined)
    return {
      path: m[1],
      name: seg.match(/name:\s*'([^']+)'/)?.[1] ?? null,
      component: seg.match(/import\('@\/([^']+)'\)/)?.[1] ?? null,
      requiresAuth: /requiresAuth:\s*true/.test(seg),
      title: seg.match(/title:\s*'([^']+)'/)?.[1] ?? null,
      redirect: seg.match(/redirect:\s*'([^']+)'/)?.[1] ?? null
    }
  })
}

const routes = parseRoutes(routerSrc)
const routeByPath = (p) => routes.find((r) => r.path === p)

describe('共享布局骨架（App.vue）', () => {
  it('顶栏、主内容、页脚三段式依序渲染', () => {
    const header = appTemplate.indexOf('class="portal-header"')
    const main = appTemplate.indexOf('class="page-main"')
    const footer = appTemplate.indexOf('class="portal-footer"')
    assert.ok(header >= 0, '应有 .portal-header 顶栏')
    assert.ok(main > header, '.page-main 应在顶栏之后')
    assert.ok(footer > main, '.portal-footer 应在主内容之后')
    mustMatch(/<main class="page-main">\s*<RouterView \/>/, appTemplate, '主内容挂载 RouterView')
  })

  it('页脚保留站点签名（站点名插值 + 标语）', () => {
    mustMatch(/const siteName = '云栖小筑'/, appVue, '站点名常量')
    mustMatch(
      /<span class="portal-footer__inner">\s*\{\{ siteName \}\} · 技术、生活与旅行/,
      appTemplate,
      '页脚文案由站点名 + 标语组成'
    )
  })

  it('Logo 是指向首页的 RouterLink 且渲染站点名', () => {
    mustMatch(
      /<RouterLink to="\/" class="portal-logo">[\s\S]*?<img[^>]+alt=""[^>]*\/?>[\s\S]*?\{\{ siteName \}\}/,
      appTemplate,
      'Logo RouterLink → / 且渲染站点名'
    )
  })

  it('主导航包含 首页/归档/创作者中心 三项，目标路径正确', () => {
    const nav = mustMatch(/<nav class="portal-nav">([\s\S]*?)<\/nav>/, appTemplate, '主导航').at(1)
    const links = [...nav.matchAll(/to="([^"]+)"[\s\S]*?>\s*([^<]+?)\s*<\/RouterLink>/g)]
    assert.deepEqual(
      links.map((m) => [m[1], m[2]]),
      [
        ['/', '首页'],
        ['/archives', '归档'],
        ['/creator', '创作者中心']
      ],
      '导航项与目标应为 首页→/、归档→/archives、创作者中心→/creator'
    )
  })

  it('导航高亮样式由 router-link-active 驱动（模板与全局样式两侧都在）', () => {
    mustMatch(/'router-link-active': activeNav === /, appVue, '模板绑定 router-link-active')
    mustMatch(/\.portal-nav a\.router-link-active \{/, cssBody, '全局样式定义高亮态')
  })

  it('主内容区 flex:1 + #app min-height:100vh，短内容页脚仍贴底', () => {
    const app = cssBlock('#app')
    assert.match(app, /min-height:\s*100vh/)
    assert.match(app, /display:\s*flex/)
    assert.match(app, /flex-direction:\s*column/)
    assert.match(cssBlock('.page-main'), /flex:\s*1/, '.page-main 应 flex:1 撑满')
  })
})

describe('导航高亮 activeNav 映射行为', () => {
  // 从 App.vue 源码中提取 computed 函数体直接求值，验证路由路径 → 导航键的映射
  const body = mustMatch(
    /const activeNav = computed\(\(\) => \{([\s\S]*?)\n\}\)/,
    appVue,
    'activeNav computed 块'
  ).at(1)
  const activeNavOf = new Function('route', body)

  it('首页与文章详情归入 home', () => {
    assert.equal(activeNavOf({ path: '/' }), 'home')
    assert.equal(activeNavOf({ path: '/article/42' }), 'home')
  })

  it('归档、创作者中心（含子页）各自归入对应导航', () => {
    assert.equal(activeNavOf({ path: '/archives' }), 'archives')
    assert.equal(activeNavOf({ path: '/creator' }), 'creator')
    assert.equal(activeNavOf({ path: '/creator/editor/3' }), 'creator')
  })

  it('其余页面不高亮任何导航项', () => {
    for (const p of ['/search', '/login', '/register', '/user/9', '/me', '/notifications', '/messages', '/messages/1001']) {
      assert.equal(activeNavOf({ path: p }), '', `路径 ${p} 不应高亮导航`)
    }
  })
})

describe('顶栏交互保留（App.vue）', () => {
  it('搜索框：输入联想防抖 300ms，回车触发搜索', () => {
    mustMatch(/@input="onSuggestInput"/, appTemplate, '搜索联想绑定 @input')
    mustMatch(/@keyup\.enter="onSearch"/, appTemplate, '回车触发搜索')
    mustMatch(/suggestTimer = setTimeout\(async \(\) => \{[\s\S]*?\}, 300\)/, appVue, '联想防抖 300ms')
    mustMatch(/\} catch \{\s*suggestions\.value = \[\]/, appVue, '联想失败时清空候选，不弹错误')
  })

  it('搜索跳转：空关键词提示、带 q 参数进入搜索页、同词不重复跳转', () => {
    mustMatch(/ElMessage\.warning\('请输入搜索关键词'\)/, appVue, '空关键词警告')
    mustMatch(/router\.push\(\{ name: 'search', query: \{ q \} \}\)/, appVue, '跳转携带 q 参数')
    mustMatch(/route\.name === 'search' && route\.query\.q === q\) return/, appVue, '同词重复搜索短路')
  })

  it('搜索选中联想项同样进入搜索页', () => {
    mustMatch(
      /@select="\(item\) => router\.push\(\{ name: 'search', query: \{ q: item\.value \} \}\)"/,
      appTemplate,
      '选中联想项跳转搜索页'
    )
  })

  it('写文章：登录直达 /creator/editor，游客引导登录并携带回跳地址', () => {
    mustMatch(/router\.push\('\/creator\/editor'\)/, appVue, '已登录直达编辑器')
    mustMatch(
      /ElMessage\.warning\('登录后即可创作文章'\)[\s\S]*?query: \{ redirect: '\/creator\/editor' \}/,
      appVue,
      '游客警告并携带 redirect 回跳'
    )
  })

  it('消息铃铛进入通知中心，未读徽标绑定轮询计数', () => {
    mustMatch(/@click="router\.push\('\/notifications'\)"/, appTemplate, '铃铛跳转通知中心')
    mustMatch(/:value="notificationStore\.unread"/, appTemplate, '徽标绑定未读数')
    mustMatch(/:hidden="notificationStore\.unread <= 0"/, appTemplate, '无未读时隐藏徽标')
    mustMatch(/:max="99"/, appTemplate, '徽标封顶 99')
  })

  it('游客态保留 登录/注册 入口', () => {
    mustMatch(/<RouterLink to="\/login">/, appTemplate, '登录入口')
    mustMatch(/<RouterLink to="\/register">/, appTemplate, '注册入口')
  })

  it('用户菜单四项命令：主页/创作者中心/设置/退出登录', () => {
    mustMatch(/command === 'profile'/, appVue, 'profile 命令')
    mustMatch(/router\.push\(`\/user\/\$\{auth\.user\?\.id\}`\)/, appVue, '主页跳转携带用户 id')
    mustMatch(/command === 'creator'/, appVue, 'creator 命令')
    mustMatch(/command === 'settings'/, appVue, 'settings 命令')
    mustMatch(/command === 'logout'/, appVue, 'logout 命令')
  })

  it('私信入口位于操作区，未读徽标封顶 99 且登出/卸载重置', () => {
    mustMatch(/@click="router\.push\('\/messages'\)"/, appTemplate, '私信入口跳转 /messages')
    mustMatch(/:value="dmStore\.unread"/, appTemplate, '私信徽标绑定未读数')
    mustMatch(/:hidden="dmStore\.unread <= 0"/, appTemplate, '无私信未读时隐藏徽标')
    assert.match(appVue, /dmStore\.reset\(\)/, '登出/卸载清理私信连接与状态')
  })

  it('退出登录清空会话并停止轮询；仅在受保护页时跳登录页', () => {
    const logout = mustMatch(
      /if \(command === 'logout'\) \{([\s\S]*?)\n  \}/,
      appVue,
      'logout 分支'
    ).at(1)
    assert.match(logout, /auth\.logout\(\)/)
    assert.match(logout, /stopPolling\(\)/)
    assert.match(logout, /notificationStore\.reset\(\)/)
    assert.match(logout, /route\.meta\.requiresAuth[\s\S]*?router\.push\('\/login'\)/)
  })

  it('未读消息 30s 轮询：登录启动、登出停止、卸载清理', () => {
    mustMatch(/setInterval\(pollUnread, 30000\)/, appVue, '轮询间隔 30s')
    mustMatch(
      /\(\) => auth\.isLoggedIn,[\s\S]*?immediate: true/,
      appVue,
      'watch 登录态并立即执行一次'
    )
    mustMatch(/clearInterval\(pollTimer\)/, appVue, '停止轮询清理定时器')
    mustMatch(/onUnmounted\(\(\) => \{[\s\S]*?clearTimeout\(suggestTimer\)[\s\S]*?stopPolling\(\)/, appVue, '卸载时清理联想与轮询定时器')
  })
})

describe('路由表完整性（router/index.js）', () => {
  it('全部 15 条路由可解析', () => {
    assert.equal(routes.length, 15, '路由表应有 15 条（14 个业务路由 + catch-all）')
  })

  it('导航三项目标路由均已注册', () => {
    assert.equal(routeByPath('/')?.name, 'home')
    assert.equal(routeByPath('/archives')?.name, 'archives')
    assert.equal(routeByPath('/creator')?.name, 'creator-center')
  })

  it('每个路由的组件文件真实存在（懒加载目标不悬空）', () => {
    for (const r of routes.filter((r) => r.component)) {
      const file = path.join(ROOT, 'src', r.component)
      assert.ok(existsSync(file), `路由 ${r.path} 的组件 src/${r.component} 应存在`)
    }
  })

  it('十一个内页 + 首页的视图文件齐备', () => {
    const views = [
      'views/Home.vue',
      'views/ArticleDetail.vue',
      'views/Archives.vue',
      'views/Search.vue',
      'views/Login.vue',
      'views/Register.vue',
      'views/UserProfile.vue',
      'views/Notifications.vue',
      'views/Messages.vue',
      'views/Me.vue',
      'views/creator/CreatorCenter.vue',
      'views/creator/ArticleEditor.vue'
    ]
    for (const v of views) {
      assert.ok(existsSync(path.join(ROOT, 'src', v)), `视图 src/${v} 应存在`)
    }
  })

  it('受保护路由集合恰好为 通知/私信(列表+详情)/创作者中心/编辑器(新+编)/设置', () => {
    assert.deepEqual(
      routes.filter((r) => r.requiresAuth).map((r) => r.path).sort(),
      ['/creator', '/creator/editor', '/creator/editor/:id', '/me', '/messages', '/messages/:conversationId', '/notifications']
    )
  })

  it('公开路由：首页/详情/归档/搜索/登录/注册/他人主页 均不要求登录', () => {
    const publicPaths = ['/', '/article/:id', '/archives', '/search', '/login', '/register', '/user/:id']
    for (const p of publicPaths) {
      assert.equal(routeByPath(p)?.requiresAuth, false, `路由 ${p} 应公开访问`)
    }
  })
})

describe('路由守卫与体验（router/index.js）', () => {
  it('未登录访问受保护页时重定向登录页并携带回跳地址', () => {
    mustMatch(/import \{ getToken \} from '@\/api\/request'/, routerSrc, '令牌读取来自 api/request')
    mustMatch(
      /if \(to\.meta\.requiresAuth && !getToken\(\)\) \{\s*return \{ name: 'login', query: \{ redirect: to\.fullPath \} \}\s*\}/,
      routerSrc,
      '守卫携带 redirect 回跳'
    )
  })

  it('未知路径兜底回首页', () => {
    const fallback = routes.find((r) => r.path.includes('pathMatch'))
    assert.ok(fallback, '应存在 catch-all 路由')
    assert.equal(fallback.redirect, '/')
  })

  it('路由切换后滚动复位到顶部', () => {
    mustMatch(/scrollBehavior\(\) \{\s*return \{ top: 0 \}/, routerSrc, 'scrollBehavior 置顶')
  })

  it('文档标题按路由元信息拼接站点名', () => {
    mustMatch(
      /document\.title = to\.meta\.title \? `\$\{to\.meta\.title\} · 云栖小筑` : '云栖小筑'/,
      routerSrc,
      'afterEach 设置标题'
    )
  })

  it('使用 history 模式（无 # 锚路由）', () => {
    mustMatch(/createWebHistory\(\)/, routerSrc, 'history 模式')
  })

  it('登录页支持 redirect 回跳参数', () => {
    const login = read('src/views/Login.vue')
    mustMatch(/route\.query\.redirect/, login, '登录页读取 redirect 参数')
  })
})

describe('窄屏无横溢（main.css）', () => {
  it('全局内容宽度收敛：容器 max-width + 居中 + 流式内边距', () => {
    mustMatch(/--portal-max-width:/, cssBody, '定义 --portal-max-width')
    const container = cssBlock('.portal-container')
    assert.match(container, /max-width:\s*var\(--portal-max-width\)/)
    assert.match(container, /margin:\s*0 auto/)
    assert.match(container, /padding:\s*0 clamp\(/, '内边距应为 clamp() 流式取值')
    const headerInner = cssBlock('.portal-header__inner')
    assert.match(headerInner, /max-width:\s*var\(--portal-max-width\)/)
  })

  it('断点阶梯 1050 → 900 → 560px 依序定义', () => {
    const at = (w) => {
      const m = cssBody.indexOf(`@media (max-width: ${w}px)`)
      assert.ok(m >= 0, `应存在 @media (max-width: ${w}px) 断点`)
      return m
    }
    assert.ok(at(1050) < at(900) < at(560), '断点应由宽到窄递减排列')
  })

  it('≤900px：顶栏换行收缩，搜索框换行自适应且带最小宽度', () => {
    const m900 = mustMatch(/@media \(max-width: 900px\) \{([\s\S]*?)\n\}/, cssBody, '900px 断点块').at(1)
    assert.match(m900, /\.portal-header__inner \{ flex-wrap: wrap; height: auto/, '顶栏允许换行')
    assert.match(m900, /\.portal-nav \{ order: 3/, '导航换行到独立行')
    assert.match(m900, /\.portal-search-box \{ order: 4; flex: 1; min-width: 112px/, '搜索框占满剩余行宽')
    assert.match(m900, /\.header-actions \{ margin-left: auto/, '操作区靠右')
  })

  it('≤900px：详情双栏折叠为单列通栏', () => {
    const m900 = cssBody.match(/@media \(max-width: 900px\) \{([\s\S]*?)\n\}/).at(1)
    assert.match(m900, /\.detail-layout \{ flex-direction: column; \}/)
    assert.match(m900, /\.detail-main,\.detail-aside \{ width: 100%; \}/)
  })

  it('≤560px：内边距与按钮进一步压缩', () => {
    const m560 = mustMatch(/@media \(max-width: 560px\) \{([\s\S]*?)\n\}/, cssBody, '560px 断点块').at(1)
    assert.match(m560, /\.portal-container,\.portal-header__inner \{ padding-inline: 12px; \}/)
    assert.match(m560, /\.header-actions \.el-button,\.header-actions \.write-btn \{ padding: 6px 8px/, '小屏压缩写文章与登录按钮')
    assert.match(m560, /\.portal-nav \{ gap: 0; \}/)
  })

  it('长内容防溢出护栏：长词折行、表格与代码横向滚动、图片不撑破容器', () => {
    mustMatch(
      /\.detail-title, \.profile-name, \.archive-title, \.markdown-body \{ overflow-wrap: anywhere; \}/,
      cssBody,
      '标题与正文长词折行'
    )
    mustMatch(/\.markdown-body table \{ display: block; overflow-x: auto; \}/, cssBody, '宽表格容器内滚动')
    mustMatch(/\.markdown-body img \{\s*max-width: 100%/, cssBody, '图片最大 100%')
    mustMatch(/\.feed-tabs \{ display: flex; overflow-x: auto/, cssBody, '标签页横向滚动')
    const pre = cssBlock('.markdown-body pre.md-code')
    assert.match(pre, /overflow-x:\s*auto/, '代码块容器内滚动')
    assert.ok((cssBody.match(/min-width:\s*0/g) || []).length >= 3, 'flex 子项需 min-width:0 防撑破')
  })

  it('顶栏吸顶、动效降级与键盘焦点环保留', () => {
    const header = cssBlock('.portal-header')
    assert.match(header, /position:\s*sticky/)
    assert.match(header, /z-index:\s*100/)
    assert.match(cssBody, /@media \(prefers-reduced-motion: reduce\)/, '减少动效偏好适配')
    assert.match(cssBody, /:focus-visible \{ outline: 2px solid/, '键盘焦点环')
  })
})

describe('内页统一层次（views）', () => {
  const views = [
    'views/ArticleDetail.vue',
    'views/Archives.vue',
    'views/Search.vue',
    'views/UserProfile.vue',
    'views/Notifications.vue',
    'views/Messages.vue',
    'views/Me.vue',
    'views/creator/CreatorCenter.vue',
    'views/creator/ArticleEditor.vue',
    'views/Login.vue',
    'views/Register.vue'
  ]

  it('每个内页均为 script setup + template 的 SFC', () => {
    for (const v of views) {
      const src = read('src/' + v)
      assert.match(src, /<script setup>/, `src/${v} 应为 <script setup> 组件`)
      assert.match(src, /<template>/, `src/${v} 应含模板`)
    }
  })

  it('每个内页以 .portal-container 为根容器，层次统一居中', () => {
    for (const v of views) {
      const template = read('src/' + v).slice(read('src/' + v).indexOf('<template>'))
      assert.match(
        template,
        /class="portal-container"/,
        `src/${v} 根容器应为 .portal-container`
      )
    }
  })

  it('内页无未收敛的大宽度固定值（≥1000px 只允许以 max-width 形式出现）', () => {
    const widthRe = /(?:^|[^-\w])width:\s*(\d{4,})px/m
    for (const [label, rel] of [...views.map((v) => [v, 'src/' + v]), ['App.vue', 'src/App.vue']]) {
      const src = read(rel)
      const m = src.match(widthRe)
      assert.ok(!m, `src/${label} 出现未收敛固定宽度 ${m?.[0]}，窄屏会横向溢出`)
    }
  })
})
