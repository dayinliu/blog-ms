# blog-ms API 与事件契约（v2.0 · 待用户评审冻结）

> 统一前缀 `/api/v1/{svc}`，统一信封 `Result<T>{code, message, data}`，分页 `PageResult<T>{total, list}`。  
> 权限标识：`[PUBLIC]` 公开 · `[OPT_AUTH]` 公开且支持登录态透传 · `[AUTH]` 需登录且未封禁 · `[OWNER|ADMIN]` 需本人或管理员 · `[ADMIN]` 仅管理员。  
> 向下兼容：所有 v1.0 既有路径保持兼容，新增字段均为可空/默认扩展。

---

## 1. 公共 DTO 扩展（`common/blog-common-contract`）

### 1.1 `UserInfoDTO`（扩展）
```text
id, username, nickname, avatarUrl, bio, role, status(ACTIVE/BANNED), banReason, bannedAt, createdAt
```
> 公开接口（`/api/v1/user/{id}`）不返回 `banReason`/`bannedAt`，仅本人/管理员接口返回。

### 1.2 `ArticleCardDTO` & `ArticleDetailDTO`（扩展）
```text
ArticleCardDTO:
  id, title, summary, coverUrl,
  authorId, authorName, authorNickname, authorAvatar,
  categoryId, categoryName, tags(List<String>),
  viewCount, likeCount, favoriteCount, commentCount,
  status(DRAFT/PUBLISHED/OFFLINE/TAKEDOWN/PENDING_REVIEW),
  reviewStatus(UNREVIEWED/APPROVED/REJECTED),
  publishedAt, createdAt

ArticleDetailDTO extends ArticleCardDTO:
  content, takedownReason, takedownAt, updatedAt,
  liked(Boolean), favorited(Boolean), followedAuthor(Boolean)
```

### 1.3 `CommentNodeDTO`（扩展）
```text
id, articleId, parentId, userId, username, nickname, avatarUrl,
replyToUserId, replyToNickname,
content, status(APPROVED/REJECTED/PENDING), createdAt, children(List<CommentNodeDTO>)
```

### 1.4 新增公共 DTO
- `AuthorStatsDTO`: `{ userId, articleCount, totalViews, totalLikes, totalFavorites, totalComments, followerCount, followingCount, followed(Boolean) }`
- `HotAuthorDTO`: `{ userId, username, nickname, avatarUrl, bio, articleCount, totalViews, totalLikes, followerCount, followed(Boolean) }`
- `CreatorStatsDTO`: `{ totalArticles, publishedCount, draftCount, offlineCount, takedownCount, totalViews, totalLikes, totalFavorites, totalComments, followerCount }`
- `ReportDTO`: `{ id, reporterId, reporterName, targetType(ARTICLE/COMMENT), targetId, targetTitle, targetSnippet, targetAuthorId, targetAuthorName, reasonType, reasonDetail, status(PENDING/PROCESSING/RESOLVED/DISMISSED), claimedAt, handleAction, handleNote, handlerId, handledAt, createdAt }`
- `InteractionStatusDTO`: `{ liked, favorited, likeCount, favoriteCount }`
- `PlatformStatsDTO`（供 Admin 看板聚合）：扩展既有 `DashboardDTO` 字段，增加 `bannedUsers`、`newUsers7d`、`takedownArticles`、`unreviewedArticles`、`pendingReports`、`totalViews`、`totalLikes`、`totalFavorites`、`totalFollows`、`recentReports`。

---

## 2. Gateway 路由与白名单（`gateway-service`）

### 2.1 路由新增
- `interaction-route`: `Path=/api/v1/interaction/**` → `lb://interaction-service`

### 2.2 公开/可选鉴权白名单（均支持可选 JWT 解析透传 `X-User-*`）
- 精确公开：`POST /api/v1/user/login`、`POST /api/v1/user/register`
- 前缀公开（GET）：`/api/v1/search`、`/api/v1/comment/tree`、`/v3/api-docs`
- 精确/正则 GET 公开：
  - `GET /api/v1/article/list`、`GET /api/v1/article/{id}`（数字）、`GET /api/v1/article/archives`、`GET /api/v1/article/hot-authors`
  - `GET /api/v1/category/list`、`GET /api/v1/tag/list`、`GET /api/v1/tag/hot`
  - `GET /api/v1/user/{id}`（数字）、`GET /api/v1/user/{id}/profile`
  - `GET /api/v1/interaction/author/{id}/stats`、`GET /api/v1/interaction/author/{id}/followers`、`GET /api/v1/interaction/author/{id}/following`、`GET /api/v1/interaction/user/{id}/favorites`、`GET /api/v1/interaction/article/{id}/status`

---

## 3. 各微服务接口契约

### 3.1 `user-service`（8101）

| 方法 | 路径 | 权限 | 说明 |
|---|---|---|---|
| POST | `/api/v1/user/register` | `[PUBLIC]` | 注册（默认 `role=USER`, `status=ACTIVE`） |
| POST | `/api/v1/user/login` | `[PUBLIC]` | 登录；若 `status=BANNED` 返回 `40301`（附封禁原因） |
| GET | `/api/v1/user/me` | `[AUTH]` | 当前用户信息 |
| PUT | `/api/v1/user/me` | `[AUTH]` | 修改 `nickname`/`avatarUrl`/`bio` |
| GET | `/api/v1/user/{id}` | `[OPT_AUTH]` | 用户公开基础资料 |
| GET | `/api/v1/user/{id}/profile` | `[OPT_AUTH]` | 用户公开主页聚合（基础资料 + 获赞/阅读/关注/粉丝/文章数 + `followed` 态） |
| GET | `/api/v1/user/list` | `[ADMIN]` | 分页 `?page&size&keyword&status(ACTIVE/BANNED)` |
| PUT | `/api/v1/user/{id}/role` | `[ADMIN]` | 修改角色（禁止降级自己或最后一个管理员） |
| PUT | `/api/v1/user/{id}/ban` | `[ADMIN]` | `{reason}` 封禁用户并写 Redis `user:banned:{id}`（禁止封禁自己/管理员） |
| PUT | `/api/v1/user/{id}/unban` | `[ADMIN]` | 解封用户并删 Redis `user:banned:{id}` |
| GET | `/internal/user/{id}` | Feign | 单查用户 |
| POST | `/internal/user/batch` | Feign | `{ids: List<Long>}` → `Map<Long, UserInfoDTO>` |
| GET | `/internal/user/ids` | Feign | 既有兼容 |
| GET | `/internal/user/stats` | Feign | `{totalUsers, bannedUsers, newUsers7d}` |

### 3.2 `article-service`（8102）

| 方法 | 路径 | 权限 | 说明 |
|---|---|---|---|
| POST | `/api/v1/article` | `[AUTH]` | 创建草稿（`authorId=当前用户`, `status=DRAFT`） |
| PUT | `/api/v1/article/{id}` | `[OWNER\|ADMIN]` | 更新文章（本人或管理员；若已发布发 `article.updated`） |
| PUT | `/api/v1/article/{id}/autosave` | `[OWNER\|ADMIN]` | 自动保存草稿（跳过严格非空标题/摘要限制，允许草稿阶段轻量落库；对已发布文章不直接覆写线上态或仅更新草稿/编辑内容） |
| DELETE | `/api/v1/article/{id}` | `[OWNER\|ADMIN]` | 逻辑删除 + 发 `article.deleted` |
| POST | `/api/v1/article/{id}/publish` | `[OWNER\|ADMIN]` | `DRAFT`/`OFFLINE` → `PUBLISHED`（先发后审，`reviewStatus=UNREVIEWED`，设置 `publishedAt`）+ 发 `article.published`；若当前为 `TAKEDOWN`，普通用户调用返回 `40301` 提示走整改申诉 |
| POST | `/api/v1/article/{id}/withdraw` | `[OWNER\|ADMIN]` | 作者自主下架：`PUBLISHED` → `OFFLINE` + 发 `article.deleted`（移出索引） |
| POST | `/api/v1/article/{id}/appeal` | `[OWNER]` | 违规下架整改申诉：`TAKEDOWN` → `PENDING_REVIEW` |
| GET | `/api/v1/article/my` | `[AUTH]` | 创作者中心个人文章/草稿分页 `?page&size&status&keyword` |
| GET | `/api/v1/article/my/stats` | `[AUTH]` | 个人创作数据统计 → `CreatorStatsDTO` |
| GET | `/api/v1/article/following` | `[AUTH]` | 关注动态文章流 `?page&size` |
| GET | `/api/v1/article/list` | `[OPT_AUTH]` | 公开文章流 `?page&size&categoryId&tag&keyword&authorId&sort(latest\|hot)` |
| GET | `/api/v1/article/{id}` | `[OPT_AUTH]` | 文章详情（`PUBLISHED` 公开，其他态仅本人/管理员可见；返回作者资料、互动数及登录态 `liked`/`favorited`/`followedAuthor`） |
| GET | `/api/v1/article/archives` | `[PUBLIC]` | 归档（仅 `PUBLISHED`） |
| GET | `/api/v1/article/hot-authors` | `[OPT_AUTH]` | 热门作者榜 `?limit=5` → `List<HotAuthorDTO>` |
| GET | `/api/v1/category/list` | `[PUBLIC]` | 分类列表与已发布文章计数 |
| POST | `/api/v1/category` | `[ADMIN]` | 新增分类 |
| GET | `/api/v1/tag/list` | `[PUBLIC]` | 全量标签列表 |
| GET | `/api/v1/tag/hot` | `[PUBLIC]` | 热门标签榜 `?limit=12` → `List<TagDTO>`（按已发布文章数倒序） |
| GET | `/api/v1/article/admin/list` | `[ADMIN]` | 后台全状态分页 `?page&size&status&reviewStatus&keyword&authorId` |
| PUT | `/api/v1/article/admin/{id}/approve` | `[ADMIN]` | 事后审核合规（`reviewStatus=APPROVED`）；若为 `PENDING_REVIEW` 同时恢复为 `PUBLISHED` 并重入索引 |
| POST | `/api/v1/article/admin/{id}/takedown` | `[ADMIN]` | `{reason}` 违规下架（`status=TAKEDOWN`, `reviewStatus=REJECTED`）+ 发 `article.takedown` |
| POST | `/api/v1/article/admin/{id}/restore` | `[ADMIN]` | 恢复上架（`TAKEDOWN`/`OFFLINE` → `PUBLISHED`, `reviewStatus=APPROVED`）+ 发 `article.published` |
| POST | `/internal/article/batch-cards` | Feign | `{ids: List<Long>}` → `List<ArticleCardDTO>`（仅 `PUBLISHED`，供收藏列表） |
| GET | `/internal/article/author/{authorId}/stats` | Feign | 作者已发布文章数、总阅读、总获赞、总收藏、总评论 |
| GET | `/internal/article/stats` | Feign | 平台文章运营统计（总数、已发布、草稿、违规下架、待巡检、总阅读） |
| GET | `/internal/article/published` / `/{id}` | Feign | 既有兼容 |

### 3.3 `interaction-service`（8108 · 新增）

| 方法 | 路径 | 权限 | 说明 |
|---|---|---|---|
| POST | `/api/v1/interaction/article/{articleId}/like` | `[AUTH]` | 点赞（幂等），返回最新 `InteractionStatusDTO` + 发 `interaction.liked` |
| DELETE | `/api/v1/interaction/article/{articleId}/like` | `[AUTH]` | 取消点赞（幂等），返回最新 `InteractionStatusDTO` + 发 `interaction.unliked` |
| POST | `/api/v1/interaction/article/{articleId}/favorite` | `[AUTH]` | 收藏（幂等），返回最新 `InteractionStatusDTO` + 发 `interaction.favorited` |
| DELETE | `/api/v1/interaction/article/{articleId}/favorite` | `[AUTH]` | 取消收藏（幂等），返回最新 `InteractionStatusDTO` + 发 `interaction.unfavorited` |
| GET | `/api/v1/interaction/article/{articleId}/status` | `[OPT_AUTH]` | 单篇文章当前用户点赞/收藏态与实时计数 |
| GET | `/api/v1/interaction/user/{userId}/favorites` | `[OPT_AUTH]` | 指定用户收藏的文章列表（分页，Feign 回填 `ArticleCardDTO`） |
| POST | `/api/v1/interaction/follow/{targetUserId}` | `[AUTH]` | 关注作者（禁止关注自己 `40001`，幂等）+ 发 `interaction.followed` |
| DELETE | `/api/v1/interaction/follow/{targetUserId}` | `[AUTH]` | 取消关注（幂等） |
| GET | `/api/v1/interaction/author/{userId}/followers` | `[OPT_AUTH]` | 粉丝分页列表（含用户资料与当前用户是否已关注） |
| GET | `/api/v1/interaction/author/{userId}/following` | `[OPT_AUTH]` | 关注分页列表（含用户资料与当前用户是否已关注） |
| GET | `/api/v1/interaction/author/{userId}/stats` | `[OPT_AUTH]` | 作者关注数、粉丝数、当前用户是否已关注 |
| POST | `/api/v1/interaction/report` | `[AUTH]` | `{targetType(ARTICLE\|COMMENT), targetId, reasonType, reasonDetail?}` 提交举报（同一用户对同一目标存在 `PENDING` 举报返回 `40901`） |
| GET | `/api/v1/interaction/admin/reports` | `[ADMIN]` | 举报分页 `?page&size&status&targetType` |
| PUT | `/api/v1/interaction/admin/reports/{id}/handle` | `[ADMIN]` | `{status(RESOLVED\|DISMISSED), handleAction, handleNote}` 更新处置状态 + 发 `report.handled` |
| GET | `/internal/interaction/following-ids/{userId}` | Feign | 返回关注作者 ID 列表 |
| GET | `/internal/interaction/follower-ids/{userId}` | Feign | 返回粉丝 ID 列表（供发文章通知） |
| POST | `/internal/interaction/article/status-batch` | Feign | 批量查询当前用户对多篇文章的点赞/收藏态 |
| POST | `/internal/interaction/author/stats-batch` | Feign | 批量查询多位作者粉丝数与关注态 |
| GET | `/internal/interaction/stats` | Feign | 平台互动运营汇总（总点赞/总收藏/总关注/待处理举报数） |

### 3.4 `comment-service`（8103）

| 方法 | 路径 | 权限 | 说明 |
|---|---|---|---|
| POST | `/api/v1/comment` | `[AUTH]` | `{articleId, parentId?, replyToUserId?, content}` → 默认 `APPROVED` 直接展示；发 `comment.created` |
| GET | `/api/v1/comment/tree/{articleId}` | `[PUBLIC]` | 仅展示 `APPROVED` 评论树，包含昵称/头像/`replyToNickname` |
| DELETE | `/api/v1/comment/{id}` | `[OWNER\|ADMIN]` | 逻辑删除 + 发 `comment.deleted` |
| GET | `/api/v1/comment/admin/list` | `[ADMIN]` | `?page&size&status(APPROVED/REJECTED/PENDING)&keyword` |
| PUT | `/api/v1/comment/admin/{id}/approve` | `[ADMIN]` | 审核通过/恢复展示 + 发 `comment.approved` |
| PUT | `/api/v1/comment/admin/{id}/reject` | `[ADMIN]` | 隐藏/驳回评论 + 发 `comment.hidden` |
| GET | `/internal/comment/{id}` | Feign | 查询单条评论元信息（供举报校验与后台展示摘要） |
| GET | `/internal/comment/count` | Feign | 既有兼容 |

### 3.5 `notification-service`（8105）

| 方法 | 路径 | 权限 | 说明 |
|---|---|---|---|
| GET | `/api/v1/notification/list` | `[AUTH]` | `?page&size&category(ALL\|COMMENT\|INTERACTION\|FOLLOW\|SYSTEM)` |
| GET | `/api/v1/notification/unread-count` | `[AUTH]` | `{count}` |
| PUT | `/api/v1/notification/{id}/read` | `[OWNER]` | 标记单条已读（非本人 `40301`） |
| PUT | `/api/v1/notification/read-all` | `[AUTH]` | 全部标记已读 |

### 3.6 `media-service`（8106）

| 方法 | 路径 | 权限 | 说明 |
|---|---|---|---|
| POST | `/api/v1/media/upload` | `[AUTH]` | 注册用户即可上传 jpg/jpeg/png/webp/gif ≤5MB，记录 `uploaderId=当前用户` |
| GET | `/api/v1/media/my` | `[AUTH]` | 当前用户自己上传的媒体分页 |
| GET | `/api/v1/media/list` | `[ADMIN]` | 全站媒体分页 |
| DELETE | `/api/v1/media/{id}` | `[OWNER\|ADMIN]` | 本人或管理员可删除（非本人普通用户 `40301`） |

### 3.7 `admin-service`（8107 · BFF）

在既有 `/api/v1/admin/**` 全部路径基础上新增/增强：
- `GET /api/v1/admin/dashboard`：返回增强版 `PlatformStatsDTO`（含运营统计与最近文章/待处理举报/待审评论）。
- `PUT /api/v1/admin/articles/{id}/approve`：事后审核通过/复审上架。
- `POST /api/v1/admin/articles/{id}/takedown`：`{reason}` 违规下架。
- `POST /api/v1/admin/articles/{id}/restore`：恢复上架。
- `PUT /api/v1/admin/users/{id}/ban`：`{reason}` 封禁用户。
- `PUT /api/v1/admin/users/{id}/unban`：解封用户。
- `DELETE /api/v1/admin/comments/{id}`：删除评论。
- `GET /api/v1/admin/reports`：举报列表分页 `?page&size&status&targetType`。
- `PUT /api/v1/admin/reports/{id}/handle`：`{action(DISMISS\|TAKEDOWN_ARTICLE\|HIDE_COMMENT\|BAN_USER\|TAKEDOWN_AND_BAN\|HIDE_AND_BAN), note}` 一站式联动处置。

---

## 4. MQ 事件 DTO 规范（`blog-common-contract`）

1. **`ArticleEvent`**（兼容扩展）：新增 `Action.TAKEDOWN`、可选字段 `reason`、`authorNickname`、`authorAvatar`、`publishedAt`。
2. **`CommentEvent`**（兼容扩展）：新增 `Action.HIDDEN`、`Action.DELETED`、可选字段 `parentId`、`replyToUserId`、`articleAuthorId`、`currentArticleCommentCount`。
3. **`InteractionEvent`**（新增）：`action(LIKED/UNLIKED/FAVORITED/UNFAVORITED/FOLLOWED/UNFOLLOWED)`、`actorId`、`actorName`、`targetUserId`、`articleId`、`articleTitle`、`currentCount`、`occurredAt`。
4. **`ReportEvent`**（新增）：`reportId`、`reporterId`、`targetType`、`targetId`、`status`、`handleAction`、`handleNote`、`occurredAt`。
