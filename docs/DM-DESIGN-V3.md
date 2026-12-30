# 私信功能（DM V3 / 设计增量单 v1.0）后端实现记录

- **分支**：`feat/direct-message`（基线 `dafd4e68210705018e6cba322d6d9a5e56f714e7`）
- **归属服务**：`interaction-service` / `interaction_db`，协同 `gateway`、`media-service`、`common/blog-common-contract`、`docker/db`、`docker/dockerfiles/Dockerfile.portal`
- **不变量**：不修改 `media_db.media`、不修改 `frontend/admin`、不修改全局 `ObjectMapper`（仅 DM DTO 字段级 `@JsonSerialize(using = ToStringSerializer.class)`）、禁止 Gateway 使用 `@RestController` 暴露签票端点。

---

## 1. 数据库与迁移

- 新增 7 张表（`interaction_db`，InnoDB / `utf8mb4_general_ci` / `DATETIME(3)`）：
  `dm_setting`、`dm_block`、`dm_conversation`、`dm_member`、`dm_media`、`dm_message`、`dm_outbox`
- `content_report.target_type` 注释扩展为 `ARTICLE/COMMENT/MESSAGE`（字段类型仍为 `VARCHAR(16)`）
- 幂等正向迁移：`docker/db/migration/v3_dm_upgrade.sql`
  - 命名锁 `GET_LOCK('blog.interaction.dm.v3', 30)` + `v3_spec_dm_*` 标准空表比对（引擎、排序规则、列、索引、匿名 CHECK、外键）；漂移/归档残留 `SIGNAL SQLSTATE '45000'`。
  - 修复 `v3_dm_cleanup_spec` 使用精确 `SELECT COUNT(*)` 与变量 `SIGNAL` 避免 MySQL 语法错误与估算误差。
- 幂等归档回滚：`docker/db/migration/v3_dm_rollback.sql`（归档为 `*_v3_archive`，禁止永久删除）。

---

## 2. Gateway 与 WebSocket 安全

- `AuthGlobalFilter`：
  - 全请求大小写不敏感剥离 `x-user*` / `x-dm*`。
  - `POST /api/v1/interaction/dm/ws-ticket` 同链完成 JWT + `checkAuthState` + Origin 校验后短路签票（`Cache-Control: no-store`）。
  - 任何 `/api/v1/interaction/dm/ws*`、含编码/模糊路径或带 `Upgrade` 头请求强制进入 WS 分支，严禁降级为普通 JWT 代理。
  - 拒绝非空 `rawQuery` 且不记录查询串；拒绝用 Bearer 代替票据。
  - 票据键 `dm:ws:ticket:{sha256Hex}`，TTL = `min(30s, JWT剩余有效期)`，NX 写入保存 6 字段 `{uid, username, role, tokenVersion, jwtExpiresAtMs, origin}`；握手 `GETDEL` 单次消费后复核权威态。
  - 注入 5 个可信头：`X-User-Id`、`X-Username`、`X-User-Role`、`X-Dm-Jwt-Exp-Ms`、`X-Dm-Token-Version`，并覆盖 `Sec-WebSocket-Protocol: dm.v1`。
- `interaction-service` WebSocket（`/api/v1/interaction/dm/ws`，协商 `dm.v1`）：
  - `DmWsHandshakeInterceptor` 校 5 头 + 仅 `dm.v1`，身份存 session attributes（无 ThreadLocal）。
  - `DmWebSocketHandler` 限帧 4 KiB、仅允许 `PING`→`PONG`，拒绝任何代发/订阅/撤回/举报业务帧。
  - `DmWsSessionRegistry` 默认每用户 5 连接、≤25s 周期复核 + 60s 心跳超时 + **每次业务推送前**复核 `Redis user:auth:{uid}`（缺失/异常回源 `UserAuthClient#authState`）与 `jwtExpiresAtMs`/`tokenVersion`。
  - `DmOutboxRelayJob` 短租约抢占 `dm_outbox` 投递 Redis Pub/Sub `dm:events`，指数退避 `1/2/4/8/16/30s + jitter`。

---

## 3. REST 接口契约（前缀 `/api/v1/interaction/dm`）

| 方法与路径 | 说明 |
|---|---|
| `GET /conversations?box=PRIMARY\|STRANGER&cursor?&size=20` | 会话分页（联合倒序游标绑定用户与分组） |
| `GET /conversations/stranger-summary` | 陌生人折叠摘要（固定文案防骚扰外露） |
| `GET /conversations/{id}/messages?beforeId?&afterId?&size=30` | 历史/补偿（互斥，强加 `id > cleared_up_to_id`） |
| `DELETE /conversations/{id}` | 单侧删除（幂等，不动首发/解锁/对端/证据） |
| `GET /permissions/{peerId}` | 四层权限预览（零副作用） |
| `POST /messages` | 发送 TEXT/IMAGE（UUID 幂等、摘要冲突 40901、Redis TIME+Lua 2/s & 30/min 频控 429/40901） |
| `POST /messages/{id}/recall` | 数据库同源毫秒时间 ≤120s 撤回，全响应脱敏 |
| `PUT /conversations/{id}/read` | 单调推进阅读游标并按 SQL 重算未读 |
| `GET /unread-count` | `{count, primaryUnreadCount, strangerUnreadCount}` |
| `GET /settings` / `PUT /settings` | 三档隐私（默认 `ALL`，`ALL`/`FOLLOWING_ONLY`/`NONE`） |
| `GET /blocks` / `PUT /blocks/{peerId}` / `DELETE /blocks/{peerId}` | 幂等拉黑（同事务删除双向关注，MQ `afterCommit`）/ 幂等解黑 |
| `POST /image-uploads` | multipart `file, peerId`，先验权限再写私有桶并落 `dm_media TEMP`（30min） |
| `GET /messages/{id}/image` | 显式 `ResponseEntity`（401/403/404/503 JSON；成功 `private, no-store` + `nosniff`） |
| `POST /ws-ticket` | Gateway 同链短路签票（无后端 Controller） |

举报复用 `POST /api/v1/interaction/report`（扩展 `targetType=MESSAGE`）：锁顺序 `会话 → 成员 → 消息 → FOR UPDATE 在途查重`，自举报 40301、非参与者/已清除 40401；普通端隐去 `targetSnippet`，管理端保留 ≤255 或 `[图片消息]`；`handleReport` 对 `MESSAGE` 仅允许 `DISMISS/BAN_USER/NONE`，其余 40001。

---

## 4. 私有媒体与 Nginx 部署

- `media-service`：`minio.private-bucket: blog-media-private`，`MediaBucketInitializer` 绝不设匿名读策略，JSON 解析检出匿名 `GetObject` 即停用私信图片能力；内部 `/internal/media/private/objects`（`POST/GET/DELETE`）无状态运行；WebP 修复多 Chunk 偏移并校验真实尺寸/总像素预算，JPEG/PNG/GIF 解码前检查 `≤16384` 单边、`≤40M` 总像素、GIF 帧数与累计像素上限。
- `docker/dockerfiles/Dockerfile.portal`：修复 `log_format dm_ws_safe` 结尾分号，保留 `gateway.blog:8080`、`10m`、`/blog-media/` 只读与 SPA 回退；精确 `location = /api/v1/interaction/dm/ws` 透传 Upgrade/Host/Origin。
