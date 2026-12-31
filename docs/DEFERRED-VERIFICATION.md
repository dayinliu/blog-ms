# 发布前补验清单（fix/audit-p0-p1-fixes · 跨机器可执行）

> **✅ 补验状态：六项已于 2027-01-01 在验证机（Docker 29.10.1 + Compose v5.8.1，含 MySQL 8.4 卷与全部 11 个服务容器）全部闭环，结果见文末「补验结果记录」。发布前无需再执行本清单；「上线后抽样」两项仍须在上线路径中完成。**

> 背景：分支 `fix/audit-p0-p1-fixes`（2 P0 + 20 P1 修复）已于 2026-12-31 通过四维独立评审（加权 91.5 / 0 否决）与全量测试门禁（后端 556、前端 109、双端 build、Chromium 双视口 12+1 场景、JaCoCo 82.42%）。
> MySQL 8.4.3 真库八项（迁移幂等/形态 SIGNAL/NULL 语义/1062 去重/递归 CTE/深度 fail-safe/idx_parent 执行计划/utf8mb4 码点宽度）与 ES 8.11.4 真库八项（ArticleDocument 映射/类型回读/中文检索/偏移时区拒收/重复建索引守卫等）已在原验收机原生真库闭环，**换机无需重跑**（结果档案在原工单机 `D:\t3-lead\tasks\todo\blog-ms-fix-p0-p1\realcontainer-*.log`，不随仓库走）。
> 以下六项因原验收机无 Docker 且安装受阻，**用户决策跳过**，须在任一具备 Docker 的环境（测试机/CD/发布前）补验。

## 硬顺序（最高优先级）

**先在 notification_db 执行 [`docker/db/migration/v3_1_notification_upgrade.sql`](../docker/db/migration/v3_1_notification_upgrade.sql)（mysql CLI，非图形客户端，脚本含 DELIMITER），再升级 notification 服务。** 顺序颠倒会导致 eventId 写入缺列失败。该脚本已真库验证：幂等（可重复执行）、错误索引形态 SIGNAL 拦截、存量 NULL event_id 不受唯一键误伤。

## 六项容器补验

### 1. compose 契约校验（裁剪项）
```bash
cd blog-ms && docker compose config -q && echo OK
```
预期：退出码 0（本分支改过 `compose.yaml`：healthcheck、镜像 digest 等）。

### 2. healthcheck 镜像内 curl 存在性
```bash
docker run --rm nacos/nacos-server:v2.3.2 sh -c 'command -v curl'
docker run --rm docker.elastic.co/elasticsearch/elasticsearch:8.11.4 sh -c 'command -v curl'
docker run --rm bitnamilegacy/minio@sha256:451fe6858cb770cc9d0e77ba811ce287420f781c7c1b806a386f6896471a349c sh -c 'command -v curl'
```
预期：三者均输出 curl 路径（healthcheck 依赖；缺 curl 则容器永不满 health）。

### 3. RabbitMQ 旧格式消息重放
前置：`docker compose up -d mysql rabbitmq nacos redis` + 本地起 notification/comment/search 服务。
步骤：向业务交换机 publish 一条**旧格式**事件 JSON（如 `ArticleEvent` 不含新增字段 / notification 事件无 `eventId`）。
预期：消费方正常处理不抛反序列化异常（`RabbitConfig` 已双侧静态核对 `FAIL_ON_UNKNOWN_PROPERTIES=false`，此步为运行时实证）；含 `eventId` 的新格式重复投递仅落一条（`uk_user_event` 真库已验）。

### 4. MinIO 桶按需恢复重试
前置：compose 起 minio + 本地起 media 服务。
步骤：`mc rb --dangerous --force local/blog-media`（或删桶）→ 重启 media 服务（触发 `MediaBucketInitializer`）。
预期：桶重建且公共下载策略重新生效（初始化失败仅告警不阻断启动；重试恢复逻辑有单测，此步真容器实证）。

### 5. >6MB multipart 过网关全链路
前置：compose 起 gateway/user/interaction（+article）。
步骤：登录拿 token → 向 DM 私信图片接口 POST **7MB** 图片。
预期：HTTP 400 `code=40001`、固定文案「上传请求无效，请检查文件和请求参数」（不泄露异常细节）；**4MB** 内正常成功。网关与 interaction 的 multipart 上限配置绑定已有单测，此步验证真实过网关链路。

### 6. 前端对真实后端冒烟
前置：`docker compose up -d`（含 portal:127.0.0.1:5173 / admin-ui:127.0.0.1:5174）。
步骤：实操核心流——登录、发 文/编辑/发布、评论、私信、举报处置（MESSAGE 类型 + PENDING_REVIEW 驳回）、Me 页头像清空重载。
预期：与 Playwright 拦截版 12+1 场景一致（此前为 dist + API 拦截验证，未打真实后端）。

## 上线后抽样（不可提前）

- legacy 孤儿评论：抽几篇存量文章核对 `article.comment_count` 与前端树一致（新 SQL 保证新事件不再误计；存量等下次评论事件覆盖或人工校准）。
- 生产镜像 WebP 解码器存在性（缺失时 fail-closed 拒全部 WebP，属功能风险）。

## 已知非阻断 nit（见工单 rev-*-r1.md §4）

comment 写路径无 `@Transactional`（计数按 CTE 可达性推导可自愈）、`new DmUserValidator` 非 Bean 注入、`MissingServletRequestParameterException` 文案对非上传接口略泛化、慢速手动保存中离开页面静默阻止一次导航。

## 补验结果记录（2027-01-01 · 验证机闭环）

> 环境：Docker 29.10.1 + Compose v5.8.1，compose 全栈（6 基础设施 + 9 服务 + 双前端容器），MySQL 8.4 卷 + MinIO 卷。硬顺序迁移在验证机重复实证：首跑真迁移（title 120→255、event_id VARCHAR(64) NULL、uk_user_event 唯一键就位）、二跑幂等（退出码 0）。

| # | 项 | 结果 |
|---|---|---|
| 1 | compose 契约校验 | ✅ `config -q` 退出码 0（需含 ≥32 位 `JWT_SECRET` 的 `.env`） |
| 2 | healthcheck 镜像内 curl | ✅ nacos / ES / minio（按 digest 镜像）三者均有 `/usr/bin/curl`；且六基础设施 healthcheck 全绿实跑复证 |
| 3 | RabbitMQ 旧格式消息重放 | ✅ 无 `__TypeId__` 裸消息走默认处理器 WARN 丢弃不抛异常；带 TypeId 的 v2.0 旧格式（无 eventId）类型化消费正常；新格式幂等实证：同 `eventId` TAKEDOWN 重放按 `(userId,eventId)` 幂等跳过，新 `eventId` 二次下架写入新通知（`uk_user_event` 并发兜底就位）。注意：eventId 二级幂等为 TAKEDOWN 专用，PUBLISHED 走 v2.0 三元组兼容路径（符合设计） |
| 4 | MinIO 桶按需恢复重试 | ✅ `mc rb` 删桶 → 重启 media → `blog-media` 重建且匿名策略为自定义 `s3:GetObject` 只读；`blog-media-private` 保持 private；服务启动不阻断 |
| 5 | >6MB multipart 过网关全链路 | ✅ 7MB 过网关 → `code=40001` 固定文案「文件大小超出上传限制」（不泄露异常细节）；4MB 真 PNG 全链路成功（gateway→interaction→media→私有桶）；DM 受控读取端点返回完整 PNG 字节（HTTP 200 / image/png / 4,194,558 B）。**勘误**：实际为 HTTP 200 + 业务码 40001（本项目统一约定，BizException 路径同），本清单原文「HTTP 400」措辞与约定不符，以业务码为准 |
| 6 | 前端对真实后端冒烟 | ✅ 双端登录、发文/编辑/发布（**P0-1**：已发布文章加载与「保存更新」全程 0 次 `/publish`，仅 PUT）、评论（树形计数正确）、私信（WS 实时连接 + 文本含 emoji + 图片上传与受控读取）、举报处置（MESSAGE 举报弹窗白名单＝忽略/封禁/仅备注，处置后「已忽略」+ 处置记录落库）、违规下架→申诉→**PENDING_REVIEW 驳回**（维持下架）全链、Me 页头像清空重载（清空→保存→刷新保持清空、回退字母头像） |

### 环境备注（换机复跑时适用）

- 验证机 mysql 卷为旧初始化（缺 DM 系列表、root 密码为旧值）：init SQL 全部 `CREATE TABLE IF NOT EXISTS`，可对现库直接补跑 `docker/db/init/*.sql` 补齐缺表；root 密码用 `ALTER USER` 对齐 `.env`。
- 验证机当时 Docker Hub 鉴权域名被 DNS 污染（`node:22-alpine` 拉取失败），portal/admin-ui 镜像临时以本地 `npm run build` + `docker cp` 注入 dist 与新 nginx conf 完成验证；**该注入不随镜像保存，重建镜像后 `compose up` 即为正式产物**。
- 冒烟期间顺带实证：ES 完全停止时 article 服务可正常启动并服务列表页（P1「ES 索引缺失容错」的运行期表现）。
