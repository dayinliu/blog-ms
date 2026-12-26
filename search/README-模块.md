# search-service（搜索服务）

端口 `8104`，数据源仅 Elasticsearch（无 MySQL）。索引 `article_v1`，通过消费 MQ（`search.q` ← `blog.topic` / `article.*`）维护，使用 `ElasticsearchOperations` 直接存取（未引 Repository）。

## 接口清单

| 方法 | 路径 | 权限 | 说明 |
|---|---|---|---|
| GET | `/api/v1/search?q=&page=&size=&categoryId=` | 公开 | multi_match(title^3, summary, content)；categoryId 可选过滤；title+summary 高亮（`<em>`，fragment 150）→ `PageResult<SearchHitDTO>` |
| GET | `/api/v1/search/suggest?q=` | 公开 | title match 前 8 条 → `Result<List<String>>` |
| POST | `/internal/search/reindex` | 内部 | Feign 分页（size=50）拉取 article-service 已发布文章，清空索引后全量重建 → `Result<Integer>` 重建条数 |
| MQ | `search.q` | — | 消费 `ArticleEvent`：PUBLISHED/UPDATED → 覆盖写索引（幂等）；DELETED → 按 id 删除 |

模块结构：`controller / service(+impl) / entity(ArticleDocument) / dto(SearchHitDTO) / config(RabbitConfig) / mq(ArticleEventConsumer)`。

## curl 示例

```bash
# 全文搜索（第 1 页、10 条、按分类过滤）
curl "http://localhost:8104/api/v1/search?q=spring&page=1&size=10&categoryId=7"

# 搜索联想
curl "http://localhost:8104/api/v1/search/suggest?q=spring"

# 全量重建索引（走网关示例：http://localhost:8080/...）
curl -X POST "http://localhost:8104/internal/search/reindex"

# 健康检查
curl "http://localhost:8104/actuator/health"
```

`SearchHitDTO` 返回示例：

```json
{
  "total": 1,
  "list": [{
    "id": 42, "title": "Spring Boot 入门", "summary": "本文介绍 Spring Boot",
    "coverUrl": "http://...", "categoryName": "后端", "tags": ["Java", "Spring"],
    "createdAt": "2024-05-01T12:00:00",
    "highlight": { "title": ["<em>Spring</em> Boot 入门"], "summary": ["本文介绍 <em>Spring</em> Boot"] }
  }]
}
```

## 环境变量

| 变量 | 默认值 | 说明 |
|---|---|---|
| `ES_HOST` | `http://localhost:9200` | Elasticsearch（`spring.elasticsearch.uris`） |
| `NACOS_ADDR` | `127.0.0.1:8848` | Nacos 注册中心 |
| `RABBITMQ_HOST` / `RABBITMQ_PORT` / `RABBITMQ_USER` / `RABBITMQ_PASSWORD` | `127.0.0.1` / `5672` / `guest` / `guest` | RabbitMQ |

## 依赖的中间件与外部服务

- Elasticsearch 8.11（唯一数据源）；RabbitMQ 3.13（`blog.topic` 拓扑声明幂等）；Nacos（服务发现）
- Feign：`blog-common-contract` 的 `ArticleInternalClient`（`/internal/article/published`，重建索引用）

## 备注与遗留项

1. **消费异常策略**：监听方法不捕获异常；`application.yml` 配置 `spring.rabbitmq.listener.simple.retry`（3 次、间隔递增）+ `default-requeue-rejected=false`，重试耗尽后消息被拒绝丢弃（不无限 requeue）。架构文档的"重试 3 次后进死信"依赖 `blog.dlx` 拓扑，队列声明未绑定 DLX（见遗留项 2）。
2. **遗留**：`search.q` 未配置 `x-dead-letter-exchange=blog.dlx`（契约的死信拓扑归属尚无 Owner，多处声明需一致，待 Lead 统一定夺后补齐 QueueBuilder.durable("search.q").deadLetterExchange("blog.dlx")）。
3. **highlight 结构决策**：契约未定义 highlight 类型，实现为 `Map<String, List<String>>`（key=title/summary，value=`<em>` 片段列表），无损保留两个字段的高亮，前端可用 `hit.highlight?.title?.[0] ?? hit.title` 兜底渲染；无命中片段时为 null。
4. **createdAt 字段决策**：契约 SearchHitDTO 有 `createdAt`，但 `ArticleEvent`/`ArticleIndexDTO` 均只含 `updatedAt`，索引文档按契约仅存 `updatedAt`，出参 `createdAt` 取 `updatedAt` 值。
5. **reindex 顺序**：先全量拉取成功才清空旧索引再写入（article-service 中途挂掉不会清空现有索引）；清空到写回之间搜索短暂为空，属预期。
6. **降级策略**：ES 连不上时 `search`/`suggest` 返回空结果（空 PageResult / 空列表），不抛 500；reindex 不降级（走全局异常 → 50001），避免误报"重建成功"。
7. `page`/`size` 容错：`page<1` 取 1；`size<1` 取 10，上限 100；`q` 为空白直接返回空结果。

## 验证记录

```
mvn -pl search -am compile   # BUILD SUCCESS
mvn -pl search test          # Tests run: 11, Failures: 0, Errors: 0（纯 Mockito，不连 ES/MQ）
```
