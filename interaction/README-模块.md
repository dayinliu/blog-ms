# interaction-service（社区互动与举报服务 · 契约 v2.0）

- **端口**：`8108`
- **数据库**：`interaction_db`（`article_like`、`article_favorite`、`user_follow`、`content_report`）
- **依赖中间件**：MySQL 8.4 · Nacos 2.3.2 · RabbitMQ 3.13（`blog.topic`）
- **依赖服务（OpenFeign）**：`article-service`、`comment-service`、`user-service`

## 接口清单

### 公开 / 登录用户（`/api/v1/interaction`）
- `POST/DELETE /api/v1/interaction/article/{articleId}/like`：文章点赞/取消点赞（幂等，发 `interaction.liked`/`unliked` 并附带 `eventVersion`）
- `POST/DELETE /api/v1/interaction/article/{articleId}/favorite`：文章收藏/取消收藏（幂等，发 `interaction.favorited`/`unfavorited` 并附带 `eventVersion`）
- `GET /api/v1/interaction/article/{articleId}/status`：查询单篇文章点赞/收藏态与实时总数
- `GET /api/v1/interaction/user/{userId}/favorites?page&size`：用户收藏的文章列表
- `POST/DELETE /api/v1/interaction/follow/{targetUserId}`：关注/取关作者（禁止自关）
- `GET /api/v1/interaction/author/{userId}/followers|following?page&size`：粉丝/关注分页列表
- `GET /api/v1/interaction/author/{userId}/stats`：作者关注/粉丝统计与当前用户关注态
- `POST /api/v1/interaction/report`：提交文章或评论举报（同目标 `PENDING` 重复举报返回 `40901`）

### 管理端（`/api/v1/interaction/admin`，均需 `ADMIN`）
- `GET /api/v1/interaction/admin/reports?page&size&status(PENDING|PROCESSING|RESOLVED|DISMISSED)&targetType`：举报列表分页
- `GET /api/v1/interaction/admin/reports/{id}`：单条举报详情
- `POST /api/v1/interaction/admin/reports/{id}/claim?claimToken=`：原子抢占举报（`PENDING` 或超过 60s 租约的 `PROCESSING` → `PROCESSING`，并发冲突 `40901`）
- `POST /api/v1/interaction/admin/reports/{id}/release?claimToken=`：按令牌回退抢占（`PROCESSING → PENDING`，未带令牌供管理员手动恢复滞留单）
- `PUT /api/v1/interaction/admin/reports/{id}/handle`：原子落终态（携带 `claimToken` 时校验 `PROCESSING + claimToken`，否则要求 `PENDING`）并发 `report.handled`

### 内部 Feign（`/internal/interaction`）
- `GET /internal/interaction/following-ids/{userId}`
- `GET /internal/interaction/follower-ids/{userId}`
- `POST /internal/interaction/article/status-batch`
- `POST /internal/interaction/author/stats-batch`
- `GET /internal/interaction/stats`

## 常用 curl 示例

```bash
# 查询文章点赞/收藏状态（公开，带 Token 时返回 liked/favorited）
curl "http://localhost:8108/api/v1/interaction/article/1/status"

# 点赞文章（经网关或直连透传身份头）
curl -X POST "http://localhost:8108/api/v1/interaction/article/1/like" \
  -H "X-User-Id: 2" -H "X-Username: alice" -H "X-User-Role: USER"

# 关注作者
curl -X POST "http://localhost:8108/api/v1/interaction/follow/1" \
  -H "X-User-Id: 2" -H "X-Username: alice" -H "X-User-Role: USER"

# 提交举报
curl -X POST "http://localhost:8108/api/v1/interaction/report" \
  -H "Content-Type: application/json" \
  -H "X-User-Id: 2" -H "X-Username: alice" -H "X-User-Role: USER" \
  -d '{"targetType":"ARTICLE","targetId":1,"reasonType":"SPAM","reasonDetail":"广告推广"}'

# 管理端按状态筛选举报
curl "http://localhost:8108/api/v1/interaction/admin/reports?page=1&size=10&status=PENDING" \
  -H "X-User-Id: 1" -H "X-Username: admin" -H "X-User-Role: ADMIN"
```

## 遗留项与注意事项

1. 举报抢占租约默认 60 秒；若 `admin-service` 在处置中途异常退出，超过 60 秒后再次处置将自动重新抢占（下游文章下架/评论隐藏/封禁均已幂等），管理员也可在后台举报页手动点击「释放抢占」。
2. 互动计数事件通过 `MonotonicVersion.next()` 附带单调 `eventVersion`，由 `article-service` 数据库单条条件更新 `WHERE ..._ver < #{ver}` 落库防乱序倒退。
