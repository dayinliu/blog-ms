# blog-ms 架构与编码规范（契约 v1.0 · 全体开发者必读）

> 本文件是全项目唯一事实来源。与本文件冲突 = 你的实现是错的。
> docs/、common/、docker/db/、k8s/ 的契约为 Lead 专管，子代理不得改动；发现缺口报 Lead，不得自行发明。

## 1. 技术栈与版本（父 pom dependencyManagement 统一管理，禁止自选版本号）

- JDK 17 · Spring Boot **3.2.7** · Spring Cloud **2023.0.1** · Spring Cloud Alibaba **2023.0.1.0**
- MyBatis-Plus **3.5.9**（`mybatis-plus-spring-boot3-starter`）· MySQL 连接器（Boot 管理 `mysql-connector-j`）
- jjwt **0.12.6** · Lombok · springdoc-openapi **2.5.0**（每服务开放 /v3/api-docs）
- 前端：Vue **3.4** + Vite **5** + Pinia **2** + Vue Router **4** + Element Plus **2.7** + axios **1.7**；admin 编辑器用 **md-editor-v3**
- 中间件：MySQL **8.4** · Redis **7.2** · Nacos **2.3.2**（standalone）· Elasticsearch **8.11** · RabbitMQ **3.13**（management 端口开放）· MinIO（bucket `blog-media` 公开读）

## 2. 服务清单与端口

| 服务 | Maven 模块 | 本地端口 | K8s 暴露 | 数据 |
|---|---|---|---|---|
| gateway-service | gateway | 8080 | NodePort **30080** | — |
| user-service | user | 8101 | ClusterIP | `user_db` + Redis |
| article-service | article | 8102 | ClusterIP | `article_db` |
| comment-service | comment | 8103 | ClusterIP | `comment_db` |
| search-service | search | 8104 | ClusterIP | Elasticsearch |
| notification-service | notification | 8105 | ClusterIP | `notification_db` |
| media-service | media | 8106 | ClusterIP | `media_db` + MinIO |
| admin-service | admin | 8107 | ClusterIP | 无库（Feign 聚合） |
| portal 前端 | frontend/portal | 5173(开发) | NodePort **30081**（nginx 镜像） | — |
| admin 前端 | frontend/admin | 5174(开发) | NodePort **30082**（nginx 镜像） | — |

## 3. 通信与认证规则

- 所有外部流量只走 Gateway：`http://<gateway>/api/v1/{svc}/...`
- 路由规则：`Path=/api/v1/user/**` → `lb://user-service`，**不 StripPrefix**；各服务 controller 直接映射 `/api/v1/xxx`
- 内部调用：OpenFeign + Nacos 服务发现；**Feign 接口只能定义在 `blog-common-contract`**，禁止模块内自建 Feign 接口
- 认证：登录后 user-service 签发 JWT（HS256，secret 由环境变量 `JWT_SECRET` 注入）；**Gateway 统一校验**并把身份下发为请求头 `X-User-Id` / `X-Username` / `X-User-Role`（USER/ADMIN）；下游服务只读这三个头，**禁止再解析 JWT**；Gateway 必须剥离外部请求自带的所有 `X-User-*` 头
- 白名单（Gateway 放行）：`/api/v1/user/login`、`/api/v1/user/register`、`/api/v1/article/list`、`/api/v1/article/{id}`(GET)、`/api/v1/article/archives`、`/api/v1/category/list`、`/api/v1/tag/list`、`/api/v1/search/**`、`/api/v1/comment/tree/**`、`/v3/api-docs/**`

## 4. 统一响应与异常（实现在 blog-common-core，禁止重复造）

```java
Result<T>  { int code; String message; T data; }      // code==0 成功
PageResult<T> { long total; List<T> list; }
```

- 业务错误码：`40001` 参数错误 · `40101` 未登录 · `40301` 无权限 · `40401` 资源不存在 · `40901` 状态冲突 · `50001` 服务器错误
- 抛 `BizException(code, message)`，由 common 的 `GlobalExceptionHandler` 兜底；下游读取身份头缺失时视为 40101
- 常量类 `AuthHeaders`（X-User-Id/X-Username/X-User-Role）与 `Roles` 也在 common-core

## 5. MQ 约定（RabbitMQ）

- Topic Exchange：`blog.topic`（durable）；死信：`blog.dlx`；队列命名 `{svc}.q`
- 事件 DTO 在 `blog-common-contract`（**禁止私加必填字段**）：
  - `ArticleEvent`：`action`(PUBLISHED/UPDATED/DELETED), `id, title, summary, content, coverUrl, authorId, authorName, categoryId, categoryName, tags(List<String>), updatedAt`
  - `CommentEvent`：`action`(CREATED/APPROVED), `commentId, articleId, articleTitle, userId, username, contentSnippet`
- 发送方：article-service 发 `article.published/updated/deleted`；comment-service 发 `comment.created/approved`
- 消费方：search-service 消费 `article.*` 同步 ES；notification-service 消费 `comment.created`（通知文章作者）与 `article.published`（通知关注/全体用户站内信，本地版通知所有 USER）
- 消费必须幂等（按事件 id/业务 id 去重），失败重试 3 次后进死信

## 6. 数据库规范

- 每服务独立库，禁止跨库 join；库名/表名/列名小写下划线，`utf8mb4_general_ci`
- 必备列：`id BIGINT PK AUTO_INCREMENT`、`created_at DATETIME DEFAULT CURRENT_TIMESTAMP`、`updated_at DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP`
- 逻辑删除列 `deleted TINYINT DEFAULT 0`（user、article）；article 带 `version` 乐观锁
- 初始脚本：`docker/db/init/{db}.sql`（Lead 维护；需要改结构报 Lead）

## 7. K8s 部署约定（namespace：`blog`）

- 镜像：`blog/{module}:1.0.0`，本地 `docker build`，不推送任何仓库
- 中间件：单副本 Deployment + PVC（名称 `blog-{svc}-data`），业务配置用 ConfigMap；ES 设 `discovery.type=single-node`、`xpack.security.enabled=false`、堆上限 1g
- 业务服务：每服务 Deployment（1 副本，`-Xmx512m`），环境变量注入：`NACOS_ADDR=nacos.blog:8848`、`MYSQL_HOST=mysql.blog`、`REDIS_HOST=redis.blog`、`RABBITMQ_HOST=rabbitmq.blog`、`ES_HOST=elasticsearch.blog`、`MINIO_ENDPOINT=http://minio.blog:9000`、`JWT_SECRET`
- 对外 NodePort：gateway **30080**、portal **30081**、admin **30082**；其余 ClusterIP
- 探针：每服务 `/actuator/health`（liveness+readiness）；需要 `spring-boot-starter-actuator`

## 8. 包结构（每个服务模块一致）

```
com.blog.{svc}
├── controller / service(接口+impl) / mapper / entity / dto / config / mq(生产或消费者)
└── {Svc}Application.java  @MapperScan("com.blog.{svc}.mapper") @EnableDiscoveryClient @EnableFeignClients(仅 admin)
resources: application.yml（不用 bootstrap、不接 Nacos 配置中心；nacos 地址 `spring.cloud.nacos.server-addr: ${NACOS_ADDR:127.0.0.1:8848}`，discovery 默认开；数据源/MQ/ES/MinIO/JWT 全部用 `${ENV_VAR:默认值}` 环境变量注入，键名见第 7 节）
```

## 9. 交付门槛（子代理自查，全部满足才算完成）

1. `mvn -q -pl <模块> -am compile` 通过（Maven 路径：`mvn`，JDK17 已配）
2. service 层关键逻辑至少 1 个纯 Mockito 单测，`mvn -pl <模块> test` 通过（不连 DB/MQ）
3. 返回 `README-模块.md`：接口清单、curl 示例、依赖的中间件、遗留项
4. 未动 docs/ common/ docker/db/ k8s/ 及其他服务的文件
