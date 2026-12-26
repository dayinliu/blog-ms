# admin-service（管理后台 BFF · 契约 v1.0）

端口 **8107** · **无自有数据库** · 包名 `com.blog.admin` · 注册名 `admin-service`

BFF 聚合/透传层：经 OpenFeign + Nacos 调 article、comment、user、media 四个服务（Feign 接口仅定义在 `blog-common-contract`，本模块零自建 Feign）。依赖中间件：仅 Nacos（服务注册发现）。

## 鉴权（全部 13 个接口）

service 层统一 `UserContext.requireAdmin()`（读网关下发身份头，头缺失由 common-core `UserContextFilter` → `UserContext` 兜底）：

- 未登录（无 X-User-Id 头）→ **40101**；
- 已登录但角色非 ADMIN → **40301**。

`config/FeignIdentityRelay`（RequestInterceptor）把 `X-User-Id / X-Username / X-User-Role` 三个身份头复制到**全部出站 Feign 请求**，下游服务据此以原始调用者（ADMIN）身份完成二次鉴权与归属记录；无 HTTP 请求上下文或无 X-User-Id 时不透传、不写 null 头。

## 接口清单（前缀 /api/v1/admin，全部 [ADMIN]）

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | /api/v1/admin/dashboard | 聚合：`{articleTotal, publishedTotal, commentTotal, pendingComments, userTotal, mediaTotal, recentArticles(≤5), pendingList(≤5)}` |
| GET | /api/v1/admin/articles | `?page&size&status&keyword` 透传 article/admin/list（全状态）→ PageResult&lt;ArticleDetailDTO&gt; |
| POST | /api/v1/admin/articles | 透传创建（body 原样转发）→ ArticleDetailDTO（DRAFT） |
| PUT | /api/v1/admin/articles/{id} | 透传更新 |
| POST | /api/v1/admin/articles/{id}/publish | 透传发布（DRAFT→PUBLISHED） |
| POST | /api/v1/admin/articles/{id}/withdraw | 透传下架（PUBLISHED→DRAFT） |
| DELETE | /api/v1/admin/articles/{id} | 透传删除（下游逻辑删除 + article.deleted 事件） |
| GET | /api/v1/admin/comments | `?page&size&status(PENDING/APPROVED/REJECTED)` → PageResult&lt;CommentNodeDTO&gt; |
| PUT | /api/v1/admin/comments/{id}/approve | 透传审核通过（下游发 comment.approved） |
| PUT | /api/v1/admin/comments/{id}/reject | 透传审核拒绝 |
| GET | /api/v1/admin/users | `?page&size&keyword` → PageResult&lt;UserInfoDTO&gt; |
| PUT | /api/v1/admin/users/{id}/role | `{role}` USER/ADMIN 透传 |
| GET | /api/v1/admin/media | `?page&size` → PageResult&lt;MediaDTO&gt; |

**透传语义**：下游 `Result` 信封原样返回（含 code!=0 的业务错误，如 40901 状态冲突、40401 不存在），Controller 不二次包装，前端按 code 直接处理。Controller 路径与契约表逐条一致，未新增/改名接口。

## dashboard 聚合（6 次 Feign，串行）

| 统计项 | 下游调用 |
|---|---|
| articleTotal + recentArticles | article/admin/list?page=1&size=5（全状态，共用来 total 与前 5 条） |
| publishedTotal | article/admin/list?page=1&size=1&status=PUBLISHED |
| commentTotal | comment/admin/list?page=1&size=1 |
| pendingComments + pendingList | comment/admin/list?page=1&size=5&status=PENDING |
| userTotal | user/list?page=1&size=1 |
| mediaTotal | media/list?page=1&size=1 |

- `recentArticles` 显式降级映射为 `ArticleCardDTO`（不把 content/status 带给前端）；`pendingList` 截断至 5 条。
- 任一下游 code!=0 / data 缺失 → `BizException(50001)`；Feign 连接异常原样上抛，均由 common-core `GlobalExceptionHandler` 兜底。
- Feign 超时：connect 3s / read 8s（application.yml，低于网关与前端等待阈值）。

## 配置（application.yml）

`server.port: 8107` · `spring.application.name: admin-service` · `spring.cloud.nacos.server-addr: ${NACOS_ADDR:127.0.0.1:8848}` · actuator 暴露 health,info · springdoc 开启 /v3/api-docs。

## 单测（25 个，纯 Mockito，不连 Nacos/下游服务）

- `AdminServiceImplTest`（21）：
  - 鉴权拦截（3）：13 个 service 方法逐一未登录 40101、逐一 USER 角色 40301、拦截先于任何下游调用；
  - dashboard 聚合（7）：6 路统计与前 5 条列表组装、DetailDTO→CardDTO 降级映射、超量截断 5 条、下游 code!=0 → 50001、下游 data=null → 50001、下游异常上抛、全空数据全 0；
  - 文章透传（5）：page/size/status/keyword 透传、body 透传、id+body 透传、publish/withdraw/delete 透传且信封原样、下游错误信封不包装；
  - 评论透传（3）：list 参数透传、approve/reject 透传、下游 40401 信封原样；
  - 用户透传（2）：keyword 透传、role body 透传；
  - 媒体透传（1）：page/size 透传。
- `FeignIdentityRelayTest`（4）：三头全部复制、无 X-User-Id 不透传、无请求上下文静默跳过、缺 username/role 不写 null 头。

```bash
mvn -B -pl admin -am test   # 25 全绿，退出码 0
```

## curl 示例（经 Gateway，本地 http://localhost:8080）

```bash
TOKEN=$(curl -s -X POST http://localhost:8080/api/v1/user/login \
  -H "Content-Type: application/json" -d '{"username":"admin","password":"<密码>"}' | jq -r .data.token)

# 仪表盘
curl http://localhost:8080/api/v1/admin/dashboard -H "Authorization: Bearer $TOKEN"

# 文章管理（透传）
curl "http://localhost:8080/api/v1/admin/articles?page=1&size=10&status=DRAFT" -H "Authorization: Bearer $TOKEN"
curl -X POST http://localhost:8080/api/v1/admin/articles -H "Authorization: Bearer $TOKEN" \
  -H "Content-Type: application/json" \
  -d '{"title":"新文章","summary":"摘要","content":"# 正文","categoryId":1,"tags":["spring"]}'
curl -X POST http://localhost:8080/api/v1/admin/articles/1/publish -H "Authorization: Bearer $TOKEN"

# 评论审核
curl "http://localhost:8080/api/v1/admin/comments?page=1&size=10&status=PENDING" -H "Authorization: Bearer $TOKEN"
curl -X PUT http://localhost:8080/api/v1/admin/comments/5/approve -H "Authorization: Bearer $TOKEN"

# 用户与媒体
curl "http://localhost:8080/api/v1/admin/users?page=1&size=10&keyword=ali" -H "Authorization: Bearer $TOKEN"
curl -X PUT http://localhost:8080/api/v1/admin/users/2/role -H "Authorization: Bearer $TOKEN" \
  -H "Content-Type: application/json" -d '{"role":"ADMIN"}'
curl "http://localhost:8080/api/v1/admin/media?page=1&size=10" -H "Authorization: Bearer $TOKEN"
```

## 遗留项

- dashboard 为串行聚合（6 次 Feign，最坏 ~40s+ 超时上限远大于实际）；如需并行可改 `CompletableFuture`，当前规模无必要。
- 上传接口未在本服务透传（契约：前端直调 `/api/v1/media/upload`，Gateway 路由 media-service）。
- 未做接口级缓存/限流（契约 v1.0 未约定；如需报 Lead）。
