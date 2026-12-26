# comment-service 评论服务（契约 v1.0）

- 模块：`comment` · 端口 **8103** · 数据库 `comment_db`（表 `comment`） · 包名 `com.blog.comment`
- 启动类：`com.blog.comment.CommentApplication`（`@MapperScan("com.blog.comment.mapper")` + `@EnableDiscoveryClient` + `@EnableFeignClients(basePackages="com.blog.contract.feign")`）
- 认证：只读网关下发的 `X-User-Id` / `X-Username` / `X-User-Role` 三个头（common-core 的 `UserContextFilter` 自动填充），**不解析 JWT**；服务层用 `UserContext.require()/requireAdmin()` 兜底校验（直连 8103 无头时返回 40101/40301）
- 统一响应 `Result<T>`，异常由 common-core `GlobalExceptionHandler` 兜底（40001/40101/40301/40401/40901/50001）

## 接口清单

| 方法 | 路径 | 权限 | 说明 |
|---|---|---|---|
| POST | /api/v1/comment | [AUTH] | 发表评论 `{articleId, parentId?, content(1~1000 字)}` → CommentDTO；文章不存在→40401；parentId 须存在且同文章（不存在→40401、跨文章→40001）；落库 status=PENDING；发 `comment.created` |
| GET | /api/v1/comment/tree/{articleId} | 公开 | `?page=1&size=10` 评论树：仅 APPROVED 且未删除；顶级分页（total=顶级数）、children 全量嵌套；每层 created_at,id 正序；作者信息走 Feign 补全（5 分钟本地缓存） |
| DELETE | /api/v1/comment/{id} | [AUTH] | 本人或 ADMIN；逻辑删除（deleted=1）；不存在→40401，非本人→40301 |
| GET | /api/v1/comment/admin/list | [ADMIN] | `?page&size&status(PENDING/APPROVED/REJECTED)`；created_at 倒序；非法 status→40001 |
| PUT | /api/v1/comment/admin/{id}/approve | [ADMIN] | PENDING/REJECTED→APPROVED + 发 `comment.approved`（articleTitle 尽力而为，取不到为 null） |
| PUT | /api/v1/comment/admin/{id}/reject | [ADMIN] | →REJECTED，不发事件 |
| GET | /internal/comment/count | 内部Feign | `?articleIds=1,2` → `Result<Map<Long,Long>>`，仅统计 APPROVED 且未删除；JSON 键为字符串（`{"1":2}`） |

分页参数：`page` 从 1 起，`size` 默认 10，服务端钳制到 1~100。

## curl 示例（经 Gateway，`http://localhost:8080`）

```bash
# 发表评论（登录后由 Gateway 注入身份头）
curl -X POST http://localhost:8080/api/v1/comment \
  -H 'Content-Type: application/json' \
  -H 'X-User-Id: 7' -H 'X-Username: bob' -H 'X-User-Role: USER' \
  -d '{"articleId":1,"parentId":null,"content":"好文章，学习了！"}'

# 公开评论树（白名单，免登录）
curl 'http://localhost:8080/api/v1/comment/tree/1?page=1&size=10'

# 删除自己的评论
curl -X DELETE http://localhost:8080/api/v1/comment/55 \
  -H 'X-User-Id: 7' -H 'X-Username: bob' -H 'X-User-Role: USER'

# 管理端：待审列表
curl 'http://localhost:8080/api/v1/comment/admin/list?page=1&size=10&status=PENDING' \
  -H 'X-User-Id: 1' -H 'X-Username: admin' -H 'X-User-Role: ADMIN'

# 管理端：通过 / 拒绝
curl -X PUT http://localhost:8080/api/v1/comment/admin/55/approve \
  -H 'X-User-Id: 1' -H 'X-Username: admin' -H 'X-User-Role: ADMIN'
curl -X PUT http://localhost:8080/api/v1/comment/admin/55/reject \
  -H 'X-User-Id: 1' -H 'X-Username: admin' -H 'X-User-Role: ADMIN'

# 内部接口（admin-service 等经 Feign 调用）
curl 'http://localhost:8103/internal/comment/count?articleIds=1,2,3'
```

## 环境变量（application.yml 全部 `${ENV_VAR:默认值}` 注入）

| 变量 | 默认值 | 说明 |
|---|---|---|
| `SERVER_PORT`（server.port） | 8103 | 固定 8103（契约） |
| `NACOS_ADDR` | `127.0.0.1:8848` | K8s 内 `nacos.blog:8848` |
| `MYSQL_HOST` / `MYSQL_PORT` | `127.0.0.1` / `3306` | K8s 内 `mysql.blog` |
| `MYSQL_DATABASE` | `comment_db` | |
| `MYSQL_USER` / `MYSQL_PASSWORD` | `blog` / `blog123` | |
| `RABBITMQ_HOST` / `RABBITMQ_PORT` | `127.0.0.1` / `5672` | K8s 内 `rabbitmq.blog` |
| `RABBITMQ_USER` / `RABBITMQ_PASSWORD` | `guest` / `guest` | |

依赖中间件：MySQL 8.4（comment_db）· RabbitMQ 3.13（生产者，声明 `blog.topic` durable TopicExchange）· Nacos 2.3.2（仅注册发现）。健康检查 `/actuator/health`，API 文档 `/v3/api-docs`。

## MQ 事件（exchange=`blog.topic`）

| routing key | 触发 | 载荷 CommentEvent |
|---|---|---|
| `comment.created` | 发表评论成功后 | `action=CREATED, commentId, articleId, articleTitle(取自 article internal getById), userId, username(网关头), contentSnippet(截断 100 字)` |
| `comment.approved` | 管理端通过审核 | `action=APPROVED, commentId, articleId, articleTitle(降级可为 null), userId, username(经 UserClient 补全), contentSnippet` |

事件体 JSON 序列化（`Jackson2JsonMessageConverter`）；消费方 notification-service 需按同样方式解析并做幂等。

## 单测（纯 Mockito，不连 MySQL/MQ/Feign）

- `CommentServiceImplTreeTest`：平铺列表→树形组装、每层时间正序、孤儿回复剔除、PENDING/APPROVED 过滤与分页 SQL 断言、顶级为空短路、作者信息 Feign 失败降级
- `CommentServiceImplWriteTest`：发表评论落库与 CREATED 事件（含 100 字截断）、内容长度/文章校验/父评论校验、approve→APPROVED 事件、reject 不发事件、删除权限（本人/ADMIN）、内部计数解析
- `UserAuthorEnricherTest`：5 分钟缓存命中、TTL 过期刷新、Feign 失败/非 0 响应降级且不缓存失败
- `CommentEventPublisherTest`：routing key = comment.created / comment.approved

运行：`mvn -pl comment test`（当前 29 个用例全绿）。

## 契约缺口与实现决策（记录给 Lead）

1. **CommentDTO 未定义**：API-CONTRACTS 写 POST /api/v1/comment 返回 `CommentDTO`，但 blog-common-contract 无此类型（禁止改契约）。在本模块 `com.blog.comment.dto.CommentDTO` 定义为 `{id, articleId, parentId, userId, username, content, status, createdAt}`（username 取网关身份头，免一次 Feign）。
2. **分页实现**：MP 3.5.9 将 `PaginationInnerInterceptor` 拆到独立模块 `mybatis-plus-jsqlparser`，父 pom dependencyManagement 未纳管（本地仓库也无缓存），按“缺依赖写报告”约定未擅自加依赖，改用 `wrapper.last("LIMIT n OFFSET m")` 手工分页（见遗留项）。
3. **article-service 不可用**：无法确认文章存在性，发表评论按 40401 失败（fail-closed）；审核动作取文章标题失败则降级为 null，不阻塞审核。
4. **树展示语义**：`total` = 顶级 APPROVED 评论数；回复全量取回内存组树；**父评论未过审/被删除/不在当前页时，其回复不展示**（不挂孤儿节点）。
5. **作者展示名**：`CommentNodeDTO.username` 用 `UserInfoDTO.username`，为空时回退 `nickname`；头像取 `avatarUrl`。Feign 失败/用户不存在时两字段为 null，接口不 500；失败结果不缓存，成功结果缓存 5 分钟。
6. **createdAt**：发表时由应用侧 `LocalDateTime.now()` 写入并回显（避免 insert 后响应无时间）；其余行 updated_at 等仍由 DB 维护。
7. **删除不级联**：删除父评论仅逻辑删除该行，子回复保留（在树中因父不可见而不展示），契约未要求级联。

## 遗留项

- 若团队统一引入 `com.baomidou:mybatis-plus-jsqlparser`（版本随 MP 3.5.9）后，可切换回标准 `PaginationInnerInterceptor`（需在父 pom dependencyManagement 加版本，Lead 决策）。
- 评论表无 article 标题冗余列：approve 事件的文章标题依赖 article-service 可用性，取不到为 null；如需强一致可加列或改由消费方补全。
- 顶级分页时，属于“当前页之外的顶级评论”的回复不会出现在本页（组树仅对当前页顶级可见集合展开）。
- 发表评论的 MQ 发送失败会向上抛错（接口 50001），此时评论已落库但事件未发出；如需最终一致可在后续版本引入本地消息表/重试。
