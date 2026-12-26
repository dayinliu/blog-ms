# article-service（文章服务 · 契约 v1.0）

端口 **8102** · 库 `article_db` · 包名 `com.blog.article` · 注册名 `article-service`

依赖中间件：MySQL 8.4（article_db）、Redis 7.2（浏览量计数）、RabbitMQ 3.13（发 article.* 事件）、Nacos（服务注册）。

## 接口清单

### 管理端（写操作 service 层 `UserContext.requireAdmin()` 校验）

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | /api/v1/article | 创建文章 `{title,summary,content,categoryId?,tags:[name],coverUrl?}` → ArticleDetailDTO（status=DRAFT，不发事件） |
| PUT | /api/v1/article/{id} | 更新文章（标签全量替换）；已发布状态下发 `article.updated` |
| DELETE | /api/v1/article/{id} | 逻辑删除（deleted=1）+ 清理 tag_rel + 发 `article.deleted` |
| POST | /api/v1/article/{id}/publish | DRAFT→PUBLISHED + 发 `article.published`；非法流转 40901 |
| POST | /api/v1/article/{id}/withdraw | PUBLISHED→DRAFT + 发 `article.deleted`（契约约定）；非法流转 40901 |
| GET | /api/v1/article/admin/list | 全状态分页 `?page&size&status&keyword`（keyword 对 title/summary LIKE） |
| POST | /api/v1/category | 创建分类 `{name}`，重名 40901 |

### 公开接口

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | /api/v1/article/{id | 详情；仅 PUBLISHED 可见（作者/ADMIN 例外，否则 40401 不泄露存在性）；PUBLISHED 时 Redis 浏览量 +1 |
| GET | /api/v1/article/list | `?page&size&categoryId&tag&keyword` → PageResult&lt;ArticleCardDTO&gt;；置顶优先、createdAt 倒序；keyword 对 title/summary LIKE；tag 过滤走 rel join |
| GET | /api/v1/article/archives | `[{year, months:[{month, items:[{id,title,date}]}]}]`，按 PUBLISHED 的 createdAt 年→月分组 |
| GET | /api/v1/category/list | → List&lt;CategoryDTO{id,name,count}&gt;（count=已发布文章数） |
| GET | /api/v1/tag/list | → List&lt;TagDTO{name,count}&gt; |

### 内部 Feign（contract：ArticleInternalClient）

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | /internal/article/published | `?page&size` → PageResult&lt;ArticleIndexDTO&gt;（search 全量重建索引；按 id 升序，页内数据稳定） |
| GET | /internal/article/{id} | → ArticleIndexDTO；不校验状态；逻辑删除视为不存在（40401） |

## curl 示例（经 Gateway，本地 http://localhost:8080）

```bash
# 创建文章（Gateway 校验 JWT 后下发 X-User-*，ADMIN）
curl -X POST http://localhost:8080/api/v1/article \
  -H "Authorization: Bearer <token>" -H "Content-Type: application/json" \
  -d '{"title":"第一篇","summary":"摘要","content":"# 正文","categoryId":1,"tags":["Java","Spring"],"coverUrl":"http://a/1.png"}'

# 发布 / 下架 / 删除
curl -X POST http://localhost:8080/api/v1/article/1/publish -H "Authorization: Bearer <token>"
curl -X POST http://localhost:8080/api/v1/article/1/withdraw -H "Authorization: Bearer <token>"
curl -X DELETE http://localhost:8080/api/v1/article/1 -H "Authorization: Bearer <token>"

# 公开列表 / 详情 / 归档
curl "http://localhost:8080/api/v1/article/list?page=1&size=10&tag=Java&keyword=spring"
curl http://localhost:8080/api/v1/article/1
curl http://localhost:8080/api/v1/article/archives

# 管理端全状态列表
curl "http://localhost:8080/api/v1/article/admin/list?page=1&size=10&status=DRAFT" -H "Authorization: Bearer <token>"

# 分类 / 标签
curl http://localhost:8080/api/v1/category/list
curl -X POST http://localhost:8080/api/v1/category -H "Authorization: Bearer <token>" -H "Content-Type: application/json" -d '{"name":"随笔"}'

# 内部接口（不经 Gateway）
curl "http://localhost:8102/internal/article/published?page=1&size=20"
curl http://localhost:8102/internal/article/1
```

## 环境变量（application.yml 全部 `${ENV_VAR:默认}` 注入）

| 变量 | 默认值 | 说明 |
|---|---|---|
| MYSQL_HOST / MYSQL_PORT | 127.0.0.1 / 3306 | MySQL 地址 |
| MYSQL_DB | article_db | 库名 |
| MYSQL_USER / MYSQL_PASSWORD | root / root | 凭据 |
| REDIS_HOST / REDIS_PORT / REDIS_PASSWORD | 127.0.0.1 / 6379 / 空 | Redis（浏览量） |
| RABBITMQ_HOST / RABBITMQ_PORT / RABBITMQ_USER / RABBITMQ_PASSWORD | 127.0.0.1 / 5672 / guest / guest | MQ |
| NACOS_ADDR | 127.0.0.1:8848 | 注册中心（不接配置中心） |

K8s 注入键名与 ARCHITECTURE.md 第 7 节一致（NACOS_ADDR/MYSQL_HOST/REDIS_HOST/RABBITMQ_HOST）。

## MQ 事件（exchange `blog.topic`，durable，JSON payload）

| 触发 | routing key | ArticleEvent.action |
|---|---|---|
| 发布 | article.published | PUBLISHED |
| 已发布状态下更新 | article.updated | UPDATED |
| 删除 / 下架 | article.deleted | DELETED |

payload 全字段：action/id/title/summary/content/coverUrl/authorId/authorName/categoryId/categoryName/tags/updatedAt。发送失败仅记日志降级，不阻断主流程（最终一致）。同时幂等声明 `blog.dlx`（durable）供消费方绑定。

## 浏览量方案

- GET 详情（PUBLISHED）：`INCR view:article:{id}` + `SADD view:dirty {id}`；key 首次创建时以库中累计值为基数，保证回写不丢量。Redis 不可用 try-catch 降级，不影响主流程。
- `@Scheduled(fixedDelay=60000)`：读 `view:dirty`，逐个 `UPDATE article SET view_count=GREATEST(view_count, redis值)`，成功后 SREM。Redis 不可用则本轮跳过。

## 单测

`ArticleServiceImplTest`（8 个，纯 Mockito，不连 MySQL/Redis/MQ）：状态机非法流转 40901（publish/withdraw）、ArticleEvent 组装字段完整、article.updated 仅已发布触发、删除事件、Redis 降级、未发布详情对访客隐藏。

```bash
mvn -B -f pom.xml -pl article -am compile
mvn -B -f pom.xml -pl article test
```

## 契约缺口与决策（报 Lead 备案）

1. **pom 缺 `blog-common-contract` 依赖**：ArticleEvent/ArticleDetailDTO/ArticleIndexDTO 均在 contract 模块。已在 article/pom.xml 补充（version 由父 pom 管理，未写版本号）。
2. **分页未用 PaginationInnerInterceptor**：MP 3.5.9 起该拦截器在独立构件 `mybatis-plus-jsqlparser`，父 pom 未管理且约定不得自写版本号，故全部列表分页改为 Mapper 自定义 `LIMIT #{offset}, #{size}` + COUNT SQL（`ArticleMapper`）；`MybatisPlusConfig` 仅注册乐观锁拦截器。若 Lead 后续在父 pom 管理 jsqlparser，可平滑切回 IPage。
3. **CategoryDTO/TagDTO 未收录进 contract 模块**：仅 article-service 产出、无 Feign 消费方，落地在本模块 `com.blog.article.dto`。
4. **下架事件 action=DELETED**：契约要求 withdraw 发 `article.deleted`，事件 action 对应填 DELETED（search 据此移出索引）。
5. **POST /api/v1/category 响应**：契约未写返回体，按 `Result<CategoryDTO>`（含新 id）实现。
6. **未发布详情对无权限访客返回 40401**（而非 40301）：不泄露存在性。
7. **/internal/article/{id} 过滤逻辑删除**：契约写"不校验状态"，未提删除态；按"已删除=不存在"实现（40401）。
8. **update 请求体 null 字段不覆盖旧值**（MP 忽略 null）：admin 前端始终提交完整表单；不支持"置空摘要/封面"的显式清空。
9. **公开列表 keyword 同时匹配 title 与 summary**（契约仅写 title/summary LIKE，与指令一致）；admin/list keyword 同口径。
10. **乐观锁冲突返回 40901**"文章已被他人修改"（version 列 + OptimisticLockerInnerInterceptor）。

## 遗留项

1. **置顶（top）无设置接口**：表结构与列表排序（top DESC 优先）已实现，但契约未提供"置顶/取消置顶"接口，top 恒为 0。需 Lead 增补契约（如 `PUT /api/v1/article/{id}/top`）。
2. **create 响应的 createdAt/updatedAt** 来自插入后 re-select（`selectById`），非 DB 端 `RETURNING`；与库内值一致。
3. **事件发送在事务提交前**（@Transactional 内 convertAndSend）：MQ 成功但事务回滚的极端场景会产生多余事件，消费方按业务 id 幂等即可；未引入事务性发件箱（超出"简单实现"范围）。
4. **admin/list 的 status 参数未做枚举校验**：传入非法值（如 `xxx`）视为精确匹配返回空列表，不报错。
5. **浏览量回写与自增间存在微小竞态**（GET 与 SREM 之间并发 INCR 可能少回写一次）：按指令"简单实现即可"；GREATEST 保证不回退。
6. **错误码 404/401 等经 GlobalExceptionHandler 统一返回 HTTP 200 + Result.code**（common-core 既有行为，gateway/前端需按 code 判断）。
