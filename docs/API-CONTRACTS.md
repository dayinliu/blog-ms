# API 契约（契约 v1.0 · Lead 专管，子代理不得修改本文件）

统一前缀 `/api/v1/{svc}`，响应一律 `Result<T>`。`[AUTH]`=需登录（读 X-User-* 头），`[ADMIN]`=需 ADMIN 角色。分页参数统一 `page`(1起)/`size`(默认10)。

## user-service

| 方法 | 路径 | 权限 | 说明 |
|---|---|---|---|
| POST | /api/v1/user/register | 公开 | `{username,password,nickname?}` → `{token, user:UserInfoDTO}`；用户名唯一，密码 BCrypt |
| POST | /api/v1/user/login | 公开 | `{username,password}` → `{token, user:UserInfoDTO}` |
| GET | /api/v1/user/me | [AUTH] | → UserInfoDTO |
| PUT | /api/v1/user/me | [AUTH] | `{nickname?,avatarUrl?,bio?}` → UserInfoDTO |
| GET | /api/v1/user/{id} | 公开 | 公开资料（不含密码/邮箱） |
| GET | /api/v1/user/list | [ADMIN] | 分页，`?keyword=` 模糊 |
| PUT | /api/v1/user/{id}/role | [ADMIN] | `{role}` USER/ADMIN |
| GET | /internal/user/{id} | 内部Feign | → UserInfoDTO |
| GET | /internal/user/ids | 内部Feign | → List<Long>，全部未删除 USER 角色用户 id（通知用） |

`UserInfoDTO = {id, username, nickname, avatarUrl, bio, role, createdAt}`

## article-service

| 方法 | 路径 | 权限 | 说明 |
|---|---|---|---|
| POST | /api/v1/article | [ADMIN] | `{title,summary,content(md),categoryId?,tags:[name],coverUrl?}` → ArticleDetailDTO，status=DRAFT |
| PUT | /api/v1/article/{id} | [ADMIN] | 同上，返回 ArticleDetailDTO |
| DELETE | /api/v1/article/{id} | [ADMIN] | 逻辑删除 + 发 `article.deleted` |
| POST | /api/v1/article/{id}/publish | [ADMIN] | DRAFT→PUBLISHED + 发 `article.published` |
| POST | /api/v1/article/{id}/withdraw | [ADMIN] | PUBLISHED→DRAFT + 发 `article.deleted` |
| GET | /api/v1/article/{id} | 公开 | PUBLISHED 才可见（作者/ADMIN 例外）；浏览量 +1（Redis 自增，定时回写） |
| GET | /api/v1/article/list | 公开 | `?page&size&categoryId&tag&keyword`，PUBLISHED，按置顶/时间倒序 → PageResult<ArticleCardDTO> |
| GET | /api/v1/article/admin/list | [ADMIN] | 全状态分页 `?page&size&status&keyword` |
| GET | /api/v1/article/archives | 公开 | `[{year, months:[{month, items:[{id,title,date}]}]}]` 按 PUBLISHED 的 createdAt 分组 |
| GET | /api/v1/category/list | 公开 | → List<CategoryDTO{id,name,count}> |
| POST | /api/v1/category | [ADMIN] | `{name}` |
| GET | /api/v1/tag/list | 公开 | → List<TagDTO{name,count}> |
| GET | /internal/article/published | 内部Feign | `?page&size` → PageResult<ArticleIndexDTO{id,authorId,title,summary,content,coverUrl,authorName,categoryId,categoryName,tags,updatedAt}>（search 全量重建索引用） |
| GET | /internal/article/{id} | 内部Feign | → ArticleIndexDTO（不校验状态；comment-service 用于校验文章存在并填 CommentEvent.articleTitle） |

`ArticleCardDTO = {id,title,summary,coverUrl,authorId,authorName,categoryId,categoryName,tags,viewCount,createdAt}`
`ArticleDetailDTO = ArticleCardDTO + {content, status, updatedAt}`

## comment-service

| 方法 | 路径 | 权限 | 说明 |
|---|---|---|---|
| POST | /api/v1/comment | [AUTH] | `{articleId,parentId?,content(≤1000字)}` → CommentDTO，status=PENDING；发 `comment.created` |
| GET | /api/v1/comment/tree/{articleId} | 公开 | `?page&size` PENDING 不显示；树形（children 嵌套，每层按时间正序）→ PageResult<CommentNodeDTO> |
| DELETE | /api/v1/comment/{id} | [AUTH] | 本人或 ADMIN；逻辑删除 |
| GET | /api/v1/comment/admin/list | [ADMIN] | `?page&size&status(PENDING/APPROVED/REJECTED)` |
| PUT | /api/v1/comment/admin/{id}/approve | [ADMIN] | APPROVED + 发 `comment.approved` |
| PUT | /api/v1/comment/admin/{id}/reject | [ADMIN] | REJECTED |
| GET | /internal/comment/count | 内部Feign | `?articleIds=1,2` → `{articleId: count}`（仅 APPROVED） |

`CommentNodeDTO = {id, articleId, parentId, userId, username, avatarUrl, content, status, createdAt, children:[CommentNodeDTO]}`（作者信息走 Feign /internal/user/{id}，缓存 5 分钟）

## search-service

| 方法 | 路径 | 权限 | 说明 |
|---|---|---|---|
| GET | /api/v1/search | 公开 | `?q&page&size&categoryId?` ES multi_match(title^3, summary, content)，高亮 → PageResult<SearchHitDTO> |
| GET | /api/v1/search/suggest | 公开 | `?q` → List<String>（title 前 8 条） |
| POST | /internal/search/reindex | 内部Feign | 全量从 article-service Feign 拉取重建索引（返回重建条数） |

`SearchHitDTO = {id,title,summary,coverUrl,categoryName,tags,createdAt,highlight:<em>片段}`；消费 `article.*` 维护索引 `article_v1`（别名 article），DELETED 时按 id 删除。

## notification-service

| 方法 | 路径 | 权限 | 说明 |
|---|---|---|---|
| GET | /api/v1/notification/list | [AUTH] | `?page&size` 当前用户，时间倒序 → PageResult<NotificationDTO> |
| GET | /api/v1/notification/unread-count | [AUTH] | → `{count}` |
| PUT | /api/v1/notification/{id}/read | [AUTH] | |
| PUT | /api/v1/notification/read-all | [AUTH] | |

`NotificationDTO = {id, type(COMMENT/ARTICLE), title, content, refId, read, createdAt}`；消费 `comment.created`（收件人=文章作者，**从 ArticleInternalClient.getById(authorId) 获取**，排除评论者本人）与 `article.published`（收件人=全体非作者用户，UserClient.allUserIds() 去掉 authorId，本地策略）。幂等：同一 (userId,type,refId) 已存在则跳过。

## media-service

| 方法 | 路径 | 权限 | 说明 |
|---|---|---|---|
| POST | /api/v1/media/upload | [ADMIN] | multipart `file`；白名单 jpg/png/webp/gif ≤5MB → MediaDTO |
| GET | /api/v1/media/list | [ADMIN] | 分页 → PageResult<MediaDTO> |
| DELETE | /api/v1/media/{id} | [ADMIN] | 删 MinIO 对象 + 记录 |

`MediaDTO = {id, url, objectKey, originalName, contentType, size, uploaderId, createdAt}`；bucket `blog-media`（不存在则启动时创建，匿名只读）。

## admin-service（BFF 聚合，无自己的库）

| 方法 | 路径 | 权限 | 说明 |
|---|---|---|---|
| GET | /api/v1/admin/dashboard | [ADMIN] | Feign 聚合 → `{articleTotal, publishedTotal, commentTotal, pendingComments, userTotal, mediaTotal, recentArticles:[ArticleCardDTO×5], pendingList:[CommentNodeDTO×5]}` |
| GET | /api/v1/admin/articles | [ADMIN] | 透传 article/admin/list |
| POST | /api/v1/admin/articles | [ADMIN] | 透传创建文章 |
| PUT | /api/v1/admin/articles/{id} | [ADMIN] | 透传更新 |
| POST | /api/v1/admin/articles/{id}/publish | [ADMIN] | 透传发布 |
| POST | /api/v1/admin/articles/{id}/withdraw | [ADMIN] | 透传下架 |
| DELETE | /api/v1/admin/articles/{id} | [ADMIN] | 透传删除 |
| GET | /api/v1/admin/comments | [ADMIN] | 透传 comment/admin/list |
| PUT | /api/v1/admin/comments/{id}/approve | [ADMIN] | 透传 |
| PUT | /api/v1/admin/comments/{id}/reject | [ADMIN] | 透传 |
| GET | /api/v1/admin/users | [ADMIN] | 透传 user/list |
| PUT | /api/v1/admin/users/{id}/role | [ADMIN] | 透传 |
| GET | /api/v1/admin/media | [ADMIN] | 透传 media/list |

透传实现 = OpenFeign 调对应服务（contract 中定义），Controller 保持上表路径不变。

## 前端路由约定

**portal（读者端）**：`/` 首页（分页列表+分类标签筛选）· `/article/:id` 详情(渲染 Markdown→markdown-it，含评论树) · `/archives` 归档 · `/search?q=` · `/login` `/register` · `/me` 个人资料；顶部未读消息数（轮询 unread-count），登录态存 localStorage。

**admin（管理端）**：`/login` · `/dashboard`（统计卡片+最近文章+待审评论）· `/articles`（列表+状态筛选）· `/articles/new` `/articles/:id/edit`（md-editor-v3 编辑器+封面选择调 media/upload）· `/comments`（审核队列）· `/media`（上传+网格）· `/users`（角色管理）；axios 实例统一带 token、401 跳登录。

Gateway 地址统一从 `VITE_API_BASE` 读取（开发 http://localhost:8080，容器内 `http://gateway.blog:8080`）。
