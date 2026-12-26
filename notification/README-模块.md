# notification-service（站内信服务 · 契约 v1.0）

端口 **8105** · 库 `notification_db` · 包名 `com.blog.notification` · 注册名 `notification-service`

依赖中间件：MySQL 8.4（notification_db）、RabbitMQ 3.13（消费 comment.created / article.published）、Nacos（服务注册）；Feign 调 article-service / user-service 内部接口。

## 接口清单（前缀 /api/v1/notification，全部 [AUTH]，service 层读网关 X-User-* 身份头校验，缺失 40101）

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | /api/v1/notification/list | `?page&size`（默认 1/10，size≤100）当前用户通知，时间倒序 → PageResult&lt;NotificationDTO&gt; |
| GET | /api/v1/notification/unread-count | → `{count}` |
| PUT | /api/v1/notification/{id}/read | 单条已读；不存在 40401，非本人 40301 |
| PUT | /api/v1/notification/read-all | 全部已读 |

`NotificationDTO = {id, type(COMMENT/ARTICLE), title, content, refId, read, createdAt}`（表列 `is_read` ↔ DTO `read`）。

## MQ 消费（exchange `blog.topic`，队列 `notification.q`，JSON payload）

| routing key | 事件 | 行为 |
|---|---|---|
| comment.created | CommentEvent | 调 `ArticleInternalClient.getById(articleId)` 取 **authorId**（不信任事件字段），排除评论者本人（authorId==userId 跳过），按 (userId=authorId, type=COMMENT, refId=commentId) 幂等写入；标题 `《articleTitle》`（缺失回退 Feign 返回的文章标题），正文 contentSnippet |
| article.published | ArticleEvent | 调 `UserClient.allUserIds()` 取全体未删除 USER 角色用户，去掉 authorId，逐条按 (userId, type=ARTICLE, refId=articleId) 幂等写入；标题 `《title》`，正文 summary |

**幂等**：同一 (userId, type, refId) 已存在则跳过（`selectByUserTypeRef` 检查后插入）。
**重试与死信**：队列声明 `x-dead-letter-exchange=blog.dlx` / `x-dead-letter-routing-key=notification.dead`；监听方法不捕获异常，application.yml 配置重试 3 次（2s 起指数退避）后以 `default-requeue-rejected=false` 拒绝，经 blog.dlx 路由进 `notification.dlq`。区分两类失败：**Feign 网络故障 → 抛出重试→死信（不静默丢通知）**；**文章/用户不存在或响应非 0 → 数据问题，告警后丢弃（重试无意义）**。

## 单测（21 个，纯 Mockito，不连 MySQL/MQ/Nacos）

- `NotificationServiceImplTest`：列表分页与 is_read→read 映射、未读数、已读归属校验（40401/40301/本人通过）、全部已读、未登录 40101；comment.created 作者通知字段完整性/自我评论过滤/幂等跳过/文章不存在丢弃/Feign 故障上抛/非法事件丢弃；article.published 全员通知排除作者/逐用户幂等/Feign 故障上抛/非法事件丢弃。
- `NotificationEventConsumerTest`：按消息体类型分发（CommentEvent/ArticleEvent），未知类型与 null 丢弃。

```bash
mvn -B -pl notification,media -am test   # 21+19 全绿，退出码 0
```

## curl 示例（经 Gateway，本地 http://localhost:8080）

```bash
# 通知列表 / 未读数（Gateway 校验 JWT 后下发 X-User-*）
curl "http://localhost:8080/api/v1/notification/list?page=1&size=10" -H "Authorization: Bearer <token>"
curl "http://localhost:8080/api/v1/notification/unread-count" -H "Authorization: Bearer <token>"

# 单条已读 / 全部已读
curl -X PUT http://localhost:8080/api/v1/notification/1/read -H "Authorization: Bearer <token>"
curl -X PUT http://localhost:8080/api/v1/notification/read-all -H "Authorization: Bearer <token>"

# 模拟事件（开发自测）：向 blog.topic 发 routing key=comment.created 的 JSON CommentEvent
# {"action":"CREATED","commentId":100,"articleId":20,"articleTitle":"Spring 入门","userId":5,"username":"alice","contentSnippet":"好文！"}
```

## 环境变量（application.yml 全部 `${ENV_VAR:默认}` 注入）

| 变量 | 默认值 | 说明 |
|---|---|---|
| MYSQL_HOST / MYSQL_PORT | 127.0.0.1 / 3306 | MySQL 地址 |
| MYSQL_DB | notification_db | 库名 |
| MYSQL_USER / MYSQL_PASSWORD | root / root | 凭据 |
| RABBITMQ_HOST / RABBITMQ_PORT / RABBITMQ_USER / RABBITMQ_PASSWORD | 127.0.0.1 / 5672 / guest / guest | MQ |
| NACOS_ADDR | 127.0.0.1:8848 | 注册中心（不接配置中心） |

K8s 注入键名与 ARCHITECTURE.md 第 7 节一致（NACOS_ADDR/MYSQL_HOST/RABBITMQ_HOST）。

## 契约缺口与决策（报 Lead 备案）

1. **NotificationDTO 未收录进 contract 模块**：契约文档定义了字段但 contract 工程无该类；仅本服务产出、无跨服务 Feign 消费方，按既有先例（article 的 CategoryDTO/TagDTO）落地在 `com.blog.notification.dto`。若 Lead 后续收录，可直接平移。
2. **分页未用 PaginationInnerInterceptor**：MP 3.5.9 起该拦截器在独立构件 mybatis-plus-jsqlparser，父 pom 未管理且禁止自写版本号，故用 Mapper 自定义 `LIMIT #{offset}, #{size}` + COUNT SQL（与 article 模块一致）；`MybatisPlusConfig` 仅注册 MybatisPlusInterceptor 占位。
3. **幂等实现为"查后插"**：notification 表无 (user_id,type,ref_id) 唯一索引（schema 为 Lead 专管不可改）。MQ 重复投递按契约"已存在则跳过"覆盖；极端并发重复投递理论上可能双写（概率极低，且只造成重复通知，不影响一致性）。需唯一索引请 Lead 增补 schema。
4. **comment.created 的 authorId 以 Feign 查询为准**：契约要求"从 ArticleInternalClient.getById(authorId) 获取"，事件携带的 articleTitle 仅作标题展示；Feign 返回缺失 authorId 视为数据异常丢弃。
5. **article.published 不发通知给 ADMIN**：`allUserIds()` 契约语义即"全部未删除 USER 角色用户"，照实现。
6. **同一队列双 routing key**：notification.q 同时绑定 comment.created 与 article.published，消费者按反序列化后的消息类型（生产方写入的 __TypeId__）分发；非法类型告警丢弃。
7. **错误码经 GlobalExceptionHandler 统一 HTTP 200 + Result.code**（common-core 既有行为，前端按 code 判断）。
8. **Feign 身份头透传**：`FeignIdentityRelay` 把网关 X-User-* 复制到出站 Feign 请求；MQ 消费线程无请求上下文，调 /internal/* 不携带身份头（内部接口语义）。

## 遗留项

1. **死信队列只存不消费**：notification.dlq 落消息后无人工/自动重放工具（全仓统一约定，Lead 决定是否补运维脚本）。
2. **article.published 大批量用户逐条 insert**：用户量增长后可优化为批量插入；按"简单实现"先逐条幂等写。
3. **通知不支持分类型筛选/删除**：契约 v1.0 未定义，未自行扩展。
