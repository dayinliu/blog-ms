# blog-ms 微服务架构与数据流设计（v2.0）

> 版本：v2.0（待用户评审冻结） · 延续 `docs/ARCHITECTURE.md` v1.0 核心约束并增量扩展。

---

## 1. 微服务拓扑（9 后端服务 + 2 前端 + 6 中间件）

```mermaid
flowchart TB
  Portal["frontend/portal (5173 / Nginx)"] --> GW["gateway-service (8080)"]
  AdminUI["frontend/admin (5174 / Nginx)"] --> GW

  GW --> User["user-service (8101)\nuser_db + Redis"]
  GW --> Article["article-service (8102)\narticle_db + Redis"]
  GW --> Comment["comment-service (8103)\ncomment_db"]
  GW --> Search["search-service (8104)\nElasticsearch 8.11"]
  GW --> Notif["notification-service (8105)\nnotification_db"]
  GW --> Media["media-service (8106)\nmedia_db + MinIO"]
  GW --> Admin["admin-service (8107)\nBFF 无库"]
  GW --> Inter["interaction-service (8108 · 新增)\ninteraction_db"]

  Article -. "article.*" .-> MQ[(RabbitMQ\nblog.topic)]
  Comment -. "comment.*" .-> MQ
  Inter -. "interaction.* / report.*" .-> MQ

  MQ --> Search
  MQ --> Notif
  MQ --> Article
```

### 1.1 服务清单与端口（增量新增 `interaction-service`）

| 服务名（Nacos） | Maven 模块 | 端口 | 数据存储 | 核心职责变化（v1.0 → v2.0） |
|---|---|---|---|---|
| `gateway-service` | `gateway` | 8080 | Redis（只读封禁态） | 公开路由支持**可选 JWT 解析**；认证路由增加 **Redis 封禁态拦截**；新增 `/api/v1/interaction/**` 路由 |
| `user-service` | `user` | 8101 | `user_db` + Redis | 增封禁/解封（写 Redis `user:banned:{uid}`）、批量用户查询、用户统计、头像/资料完善 |
| `article-service` | `article` | 8102 | `article_db` + Redis | 开放注册用户创作+严格归属校验；草稿自动保存；先发后审+事后审核+违规下架/复审；消费互动/评论事件维护热度计数；热门文章、关注动态、热门标签、热门作者、个人创作统计 |
| `comment-service` | `comment` | 8103 | `comment_db` | 默认 `APPROVED` 直显；`reply_to_user_id` 多级回复；支持隐藏/恢复与举报联动；发评论数变更事件 |
| `search-service` | `search` | 8104 | Elasticsearch 8.11 | 索引增加作者昵称/头像/互动数，响应 `article.deleted` / `article.takedown` 实时删索引 |
| `notification-service` | `notification` | 8105 | `notification_db` | 扩展通知类型（评论/回复/点赞/收藏/关注/文章发布给粉丝/违规下架/举报结果）与 `sender_id`/`ref_type` |
| `media-service` | `media` | 8106 | `media_db` + MinIO | 开放注册用户上传；增加「我的媒体」；删除校验 `uploaderId` 本人或 `ADMIN` |
| `admin-service` | `admin` | 8107 | 无库（Feign 聚合） | 扩展事后审核/违规下架/恢复、用户封禁/解封、举报管理与联动处置、运营统计看板 |
| **`interaction-service`** | **`interaction`** | **8108** | **`interaction_db`** | **新增服务**：点赞、收藏、关注/粉丝、举报提交与管理、作者/文章互动统计、关注列表 Feign 支撑 |

---

## 2. 认证鉴权与封禁拦截架构

### 2.1 Gateway 两段式鉴权模型

1. **剥离伪造头**：对所有请求无条件移除外部传入的 `X-User-Id`、`X-Username`、`X-User-Role`。
2. **可选鉴权（公开读路由）**：
   - 白名单路由（文章列表/详情/归档、分类、标签、搜索、评论树、用户公开主页、作者/文章公开统计、热门榜单等）若请求携带 `Authorization: Bearer <token>`：
     - 尝试解析 JWT；有效且未被封禁 → 注入 `X-User-*` 头供下游判断“是否本人草稿 / 是否已点赞 / 是否已收藏 / 是否已关注”。
     - 缺失、过期或非法 → **不报错**，以匿名游客身份放行（无 `X-User-*` 头）。
3. **强制鉴权（登录/管理路由）**：
   - 非白名单路由必须携带有效 Bearer JWT（含持久化 `tv` 权限版本与毫秒 `iatMs`），缺失/失效返回 HTTP 401 + `Result(40101)`。
   - 解析出 `uid` 后优先读取 Redis `user:auth:{uid}`（`status|role|tokenVersion|banReason`）；若缓存缺失（如 Redis 重启清库）或 Redis 异常，自动回源 `user-service` `GET /internal/user/{uid}/auth-state` 核验数据库权威态并回填缓存；缓存格式损坏或双源均不可用时严格 **fail-closed** 返回 HTTP 503 + `Result(50001)`。
   - 若权威态为 `BANNED`，返回 HTTP 403 + `Result(40301, "账号已被封禁：<原因>")`；若 JWT 的 `tv < tokenVersion` 或角色不一致（如管理员降权/并发登录窗口），立即返回 HTTP 401 + `Result(40101)`。
   - **权威鉴权态同步机制**：
     - `user_db.user` 持久化 `status` 与 `token_version`（每次角色变更/封禁原子局部更新并 `token_version = token_version + 1`）。
     - 管理员封禁/解封/改角色在 `@Transactional` 内强同步写 Redis `user:auth:{uid}`，写失败抛 `50001` 回滚事务；`user-service` 启动时预热全量用户权威态，Redis 独立清库后由网关自动按需回源恢复。
     - 登录接口在 `user-service` 直接查库校验 `status`，封禁用户拒绝签发 JWT（`40301`）。

### 2.2 下游微服务归属权强制校验

在 `common/blog-common-core` 的 `UserContext` 中新增统一工具方法：
```java
public static UserPrincipal requireOwnerOrAdmin(Long ownerId, String message)
```
- `article-service`：编辑、自动保存、发布、自主下架、删除、查看非公开文章（草稿/下架）必须校验 `authorId == currentUser.id || currentUser.isAdmin()`，否则抛 `40301`（公开详情查他人未发布文章返回 `40401` 不泄露存在性）。
- `comment-service`：删除评论校验 `comment.userId == currentUser.id || currentUser.isAdmin()`，否则抛 `40301`。
- `media-service`：删除媒体校验 `media.uploaderId == currentUser.id || currentUser.isAdmin()`，否则抛 `40301`。
- `notification-service`：标记单条已读校验 `notification.userId == currentUser.id`，否则抛 `40301`。
- `admin-service` 及各服务 `admin` 端点：全部强制 `UserContext.requireAdmin()`，非 `ADMIN` 一律 `40301`。

---

## 3. 跨服务通信与事件驱动设计

### 3.1 OpenFeign 内部调用（全部收敛于 `blog-common-contract`）

| 客户端接口 | 目标服务 | 供谁调用 | 主要用途 |
|---|---|---|---|
| `UserClient` | `user-service` | `article`/`comment`/`notification`/`interaction`/`search` | 单查/批量查用户基础信息（昵称/头像/简介/状态）、用户运营统计 |
| `UserAdminClient` | `user-service` | `admin-service` | 用户列表、改角色、封禁、解封 |
| `ArticleInternalClient` | `article-service` | `comment`/`notification`/`search`/`interaction` | 文章元信息、批量文章卡片（收藏列表回填）、作者文章与阅读量汇总、热门作者候选聚合 |
| `ArticleAdminClient` | `article-service` | `admin-service` | 文章全状态分页、事后审核通过、违规下架、恢复上架、删除、文章运营统计 |
| `CommentInternalClient` | `comment-service` | `article`/`interaction` | 批量文章评论数、评论详情校验（举报提交时校验评论存在并取作者 ID） |
| `CommentAdminClient` | `comment-service` | `admin-service` | 评论列表、审核通过/恢复、隐藏/驳回、删除 |
| `InteractionInternalClient` | `interaction-service` | `article`/`user`/`notification`/`admin` | 关注作者 ID 列表（首页关注动态）、粉丝 ID 列表（发文章通知粉丝）、单/批量用户关注/粉丝/获赞统计、单/批量文章互动态（已点赞/已收藏）、互动运营汇总 |
| `InteractionAdminClient` | `interaction-service` | `admin-service` | 举报分页列表、举报处置更新、待处理举报数 |
| `MediaClient` | `media-service` | `admin-service` | 媒体列表 |

### 3.2 RabbitMQ 事件目录（复用 Exchange `blog.topic` + 死信 `blog.dlx`）

| Routing Key | 生产方 | 消费队列与消费方 | 负载 DTO | 消费动作与幂等保证 |
|---|---|---|---|---|
| `article.published` | `article-service` | `search.q`、`notification.q` | `ArticleEvent` | `search` 写/更新 ES；`notification` 查作者粉丝列表（`InteractionInternalClient`）发 `ARTICLE` 通知，按 `(userId, type, refId)` 幂等 |
| `article.updated` | `article-service` | `search.q` | `ArticleEvent` | `search` 按文章 ID 幂等覆盖 ES 文档 |
| `article.deleted` | `article-service` | `search.q` | `ArticleEvent` | `search` 按文章 ID 删除 ES 文档 |
| `article.takedown` | `article-service` | `search.q`、`notification.q` | `ArticleEvent`（含 `reason`） | `search` 立即删除 ES 文档；`notification` 向作者发 `TAKEDOWN` 通知（附下架原因） |
| `comment.created` | `comment-service` | `notification.q`、`article.stats.q` | `CommentEvent`（含 `parentId`/`replyToUserId`） | `notification` 通知文章作者（`COMMENT`）及被回复人（`REPLY`，去重且不通知本人）；`article` 累加 `comment_count` |
| `comment.hidden` / `comment.deleted` / `comment.approved` | `comment-service` | `article.stats.q` | `CommentEvent` | `article` 重算/增减对应文章 `comment_count`（基于 `GREATEST(0, ...)` 或精准同步） |
| `interaction.liked` / `interaction.unliked` | `interaction-service` | `article.stats.q`、`notification.q` | `InteractionEvent` | `article` 更新 `like_count`（以事件附带的最新 `currentCount` 覆盖防重复漂移！）；`notification` 对 `LIKED` 通知文章作者（排除本人，按 `(userId, LIKE, articleId:actorId)` 幂等） |
| `interaction.favorited` / `interaction.unfavorited` | `interaction-service` | `article.stats.q`、`notification.q` | `InteractionEvent` | `article` 用 `currentCount` 更新 `favorite_count`；`notification` 对 `FAVORITED` 通知文章作者 |
| `interaction.followed` | `interaction-service` | `notification.q` | `InteractionEvent` | `notification` 向被关注者发 `FOLLOW` 通知 |
| `report.handled` | `interaction-service` | `notification.q` | `ReportEvent` | `notification` 向举报人发送 `REPORT_RESULT` 通知 |

> **计数一致性亮点**：`interaction-service` 在事务内落库点赞/收藏记录后直接查出该文章当前最新准确总数 `currentCount` 放入 `InteractionEvent`，`article-service` 消费后按最新总数更新 `article.like_count` / `favorite_count`（而非脆弱的 `+1/-1`），彻底避免 MQ 重复投递导致计数漂移！

---

## 4. 关键业务算法与页面架构

### 4.1 首页热门文章排序算法

`GET /api/v1/article/list?sort=hot` 在 `article_db.article` 单表内直接计算确定性热度分（零跨库 join，支持稳定分页）：

```sql
hot_score = (view_count * 1.0 + like_count * 5.0 + favorite_count * 8.0 + comment_count * 6.0 + 1.0)
            / POW(GREATEST(TIMESTAMPDIFF(HOUR, COALESCE(published_at, created_at), NOW()), 0) + 2, 1.2)
```

- `sort=latest`（默认）：`ORDER BY top DESC, COALESCE(published_at, created_at) DESC, id DESC`
- `sort=hot`：`ORDER BY top DESC, hot_score DESC, id DESC`
- `GET /api/v1/article/following`（需登录）：先通过 `InteractionInternalClient.listFollowingIds(currentUserId)` 获取已关注作者 ID 列表（为空直接返回空分页），再查询 `author_id IN (...) AND status = 'PUBLISHED'` 按 `COALESCE(published_at, created_at) DESC` 分页。

### 4.2 热门作者榜单聚合

`GET /api/v1/article/hot-authors?limit=5`（公开）：
1. 在 `article_db` 聚合已发布文章作者：`SUM(view_count) AS total_views, SUM(like_count) AS total_likes, COUNT(*) AS article_count`，按 `total_likes * 5 + total_views * 0.2 + article_count * 10 DESC` 取前 N 位活跃创作者。
2. 通过 `UserClient.batchGetByIds` 批量补全头像、昵称、简介（过滤已封禁/已删除用户）。
3. 通过 `InteractionInternalClient.batchAuthorStats` 补全 `followerCount` 与当前登录态 `followed` 标记。

### 4.3 举报一站式联动处置（`admin-service` 编排）

管理员在后台点击处置举报 `PUT /api/v1/admin/reports/{id}/handle`：
1. `admin-service` 根据 `handleAction` 先调用对应领域服务执行真实动作：
   - `TAKEDOWN_ARTICLE` → 调 `ArticleAdminClient.takedown(targetId, reason)`
   - `HIDE_COMMENT` → 调 `CommentAdminClient.reject(targetId)`
   - `BAN_USER` → 调 `UserAdminClient.ban(targetAuthorId, reason)`（若同时下架/隐藏内容可一并执行）
   - `NONE` / `DISMISS` → 不处罚内容
2. 动作成功后调 `InteractionAdminClient.markHandled(reportId, status, action, note)` 更新举报单并触发 `report.handled` 站内通知。

---

## 5. 前端改造蓝图（零 Mock）

### 5.1 `frontend/portal`（社区主站）
- **新增依赖**：`md-editor-v3`（与 `admin` 版本一致 `^4.16.7`）。
- **页面路由**：
  - `/`：掘金风原创三栏首页（左分类导航 · 中最新/热门/关注动态信息流 · 右创作快捷卡/热门标签/热门作者）。
  - `/article/:id`：文章详情（左侧悬浮互动条：点赞、收藏、评论定位、举报；右侧作者名片与一键关注；底部多级评论与 @回复）。
  - `/user/:id`：用户公开主页（头像/昵称/简介/关注按钮 + 获赞/阅读/关注/粉丝统计 + 文章/收藏/关注/粉丝 Tab）。
  - `/creator`（嵌套路由，需登录）：创作者中心（数据概览仪表盘、文章管理、草稿箱、我的素材）。
  - `/creator/editor`、`/creator/editor/:id`（需登录）：Markdown 创作编辑器（实时预览、图片上传、封面/摘要/分类/标签、自动保存草稿、立即发布）。
  - `/notifications`（需登录）：分类消息通知中心（全部/评论回复/赞和收藏/新增关注/系统通知）。
  - `/me`（需登录）：个人资料编辑（头像上传、昵称、简介）与快捷入口。
  - `/archives`、`/search`、`/login`、`/register`：保持并升级展示作者与互动信息。

### 5.2 `frontend/admin`（管理后台）
- **增量页面与功能**：
  - `/dashboard`：升级平台运营统计看板（新增用户趋势/封禁数/待巡检文章/违规下架数/待处理举报/互动总量）。
  - `/articles`：增加事后审核状态筛选、正文快速预览抽屉、「标记合规」按钮、「违规下架（填原因）」弹窗、「恢复上架」按钮。
  - `/users`：增加账号状态标签（正常/已封禁）、封禁原因展示、「封禁（填原因）」与「解封」按钮。
  - `/comments`：支持全部/已通过/已隐藏/待审筛选，提供「隐藏」「恢复」「删除」操作。
  - `/reports`（新增）：举报管理列表与处置弹窗（支持选择忽略、下架文章、隐藏评论、封禁作者并填备注）。
