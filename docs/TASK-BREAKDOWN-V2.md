# blog-ms v2.0 任务拆分、批次依赖与验证门禁方案

> 版本：v2.0（待用户评审冻结） · 对应正式工单 `blog-ms-multi-user-v2`  
> 执行原则：公共契约与数据库脚本由 Lead 统一先落盘冻结，随后按低冲突波次并行推进微服务与双端前端，最后由 Lead 统一集成、全栈构建、权限越权测试、Docker 17 容器联调及四维独立代码评审。

---

## 1. 环境就绪核查报告（2026-12-26 实测）

| 检查项 | 实测结果 | 状态 |
|---|---|---|
| JDK | OpenJDK 17.0.21.1（Microsoft LTS） | 就绪 |
| Maven | Apache Maven 3.9.9（`mvn`） | 就绪 |
| Node / npm | Node v20.11.1 / npm 10.2.4 | 就绪 |
| Docker | Docker 29.10.1，Compose 16 容器运行中 | 就绪 |
| MySQL 8.4 | `blog-ms-mysql-1` healthy，存量 5 库数据已核实 | 就绪 |
| Redis / RabbitMQ / Nacos / ES / MinIO | 全部运行中且关键中间件 healthy | 就绪 |
| Git 基线 | `main` 已本地快照 `72f8782`，当前分支 `feat/multi-user-platform` 干净 | 就绪 |
| 环境变量/凭据 | 全部沿用 `compose.yaml` 环境注入（`MYSQL_PASSWORD`/`RABBITMQ_PASSWORD`/`MINIO_SECRET_KEY`/`JWT_SECRET`），不在代码/日志记录明文 | 就绪 |

---

## 2. Phase 2 研发任务拆分与依赖图

```mermaid
flowchart LR
  W0["Wave 0 (Lead)\n公共契约 common + DB迁移脚本 + interaction 脚手架 + compose/pom"]
  W1A["Wave 1A (be-core)\ngateway + user + media"]
  W1B["Wave 1B (be-inter)\ninteraction-service (新增)"]
  W1C["Wave 1C (be-content)\narticle + comment"]
  W2A["Wave 2A (be-async)\nnotification + search + admin"]
  W3A["Wave 3A (fe-portal)\nportal 首页/创作者中心/主页/互动/消息"]
  W3B["Wave 3B (fe-admin)\nadmin 审核/下架/封禁/举报/运营看板"]
  W4["Wave 4 (Lead + 独立评审)\nMaven全量单测 + DB无损迁移 + Docker 17容器联调与越权E2E + 四维独立评审"]

  W0 --> W1A
  W0 --> W1B
  W0 --> W1C
  W1A --> W2A
  W1B --> W2A
  W1C --> W2A
  W2A --> W3A
  W2A --> W3B
  W3A --> W4
  W3B --> W4
```

### 2.1 各任务详细范围与写入边界（严格零交叠）

| 批次 | 岗位 ID | 负责范围（严格写入边界） | 前置依赖 | 对应 AC | 模块级自检命令 |
|---|---|---|---|---|---|
| **Wave 0** | `lead-foundation`（Lead 亲自执行） | `pom.xml`、`common/blog-common-core/**`、`common/blog-common-contract/**`、`docker/db/migration/v2_upgrade.sql`、`docker/db/init/**`、`interaction/pom.xml`、`compose.yaml`、`docker/dockerfiles/build-images.ps1`、`docs/ARCHITECTURE.md` & `API-CONTRACTS.md` 索引说明 | Phase 1 冻结 | AC1, AC8 | `mvn -pl common/blog-common-core,common/blog-common-contract -am test-compile` + DB 幂等迁移演练 |
| **Wave 1A** | `be-core` | `gateway/**`、`user/**`、`media/**` | Wave 0 | AC2, AC5 | `mvn -pl gateway,user,media -am test` |
| **Wave 1B** | `be-inter` | `interaction/**`（新增完整服务实现与单测） | Wave 0 | AC4, AC5, AC7 | `mvn -pl interaction -am test` |
| **Wave 1C** | `be-content` | `article/**`、`comment/**` | Wave 0 | AC2, AC3, AC4, AC6 | `mvn -pl article,comment -am test` |
| **Wave 2A** | `be-async` | `notification/**`、`search/**`、`admin/**` | Wave 1A/1B/1C | AC4, AC6, AC7 | `mvn -pl notification,search,admin -am test` |
| **Wave 3A** | `fe-portal` | `frontend/portal/**`（含 `md-editor-v3` 引入、掘金风首页、创作者中心、个人主页、互动/举报、消息中心） | Wave 2A | AC3, AC4, AC5, AC6, AC9 | `npm --prefix frontend/portal run build` |
| **Wave 3B** | `fe-admin` | `frontend/admin/**`（事后审核/违规下架、用户封禁/解封、评论审核隐藏、举报管理页、运营看板） | Wave 2A | AC7, AC9 | `npm --prefix frontend/admin run build` |
| **Wave 4A** | `qa-integration`（Lead 执行 + 实机验证） | 执行 `v2_upgrade.sql` 无损迁移、全量 Maven 打包与单测、Docker 17 容器重建启动、跨角色权限/越权 API 自动化脚本验证、真实浏览器双端联调与零 Mock 核查 | Wave 3A/3B | AC2~AC10 | 全量 `mvn test` + 权限/E2E 验证脚本 + `docker compose ps` |
| **Wave 4B** | 4 岗独立评审（`rev-arch` / `rev-qual` / `rev-sec` / `rev-style`） | 只读审查集成后的最终代码快照，按架构 30% / 质量 40% / 安全 20% / 规范 10% 独立打分与交叉质疑 | Wave 4A PASS | 全量 AC | ≥90 且无一票否决（凭据泄露/缺失鉴权/SQL 注入等） |

> **隔离与并发说明**：
> - Wave 1 的 `be-core` / `be-inter` / `be-content` 各自写入严格互不交叠的 Maven 子模块目录（且 `common/` 与父 `pom.xml` 已在 Wave 0 锁定），若在独立 worktree 中并行开发，每岗提交纯净模块补丁由 Lead 核对集成；若因环境隔离受限则按 `be-core → be-inter → be-content` 串行或工作树隔离执行。
> - Wave 3 的 `fe-portal` 与 `fe-admin` 分别写入 `frontend/portal/` 与 `frontend/admin/`，完全零交叠，可并行开发。

---

## 3. 测试与门禁策略（对应 `dev-test-gate` & `dev-review-gate`）

| 门禁层 | 必跑内容 | 通过判据 |
|---|---|---|
| **L1 单元测试与前端构建** | 全部 9 个后端模块 `mvn test`（重点覆盖归属越权 `40301`、封禁拦截、状态机非法流转 `40901`、点赞/收藏/关注幂等、举报防重、事件消费幂等）+ `portal`/`admin` 各自 `npm run build` | 零失败、零编译告警阻塞 |
| **L2 真实依赖与权限集成测试** | 针对运行中的 Docker 17 容器栈，构造 4 种真实身份（游客、注册用户 A、注册用户 B、管理员）：1）验证游客写操作全部 `40101`；2）验证用户 B 改/删/下架用户 A 的文章、评论、媒体及调用管理端全部 `40301`；3）验证封禁用户 A 无法登录且旧 JWT 被网关 `40301` 拦截；4）验证先发后审发布→点赞收藏关注→评论回复→举报→管理员下架/隐藏→ES 剔除→站内消息全链路 | 全部用例 100% PASS，且存量 `admin`/`testtttt`/文章/分类/评论数据零丢失 |
| **L3 真实浏览器端到端验证** | 访问 `http://127.0.0.1:5173`（portal）与 `http://127.0.0.1:5174`（admin），逐项验证首页三栏/Tab/热门作者跳转、创作者中心编辑/图片上传/自动保存/发布/统计、个人主页、互动/举报/通知、后台审核/下架/封禁/举报/看板 | 无控制台致命报错、所有请求真实落网关返回 `code=0`、无 Mock 数据 |
| **L4 轻量基线检查** | 对首页列表、详情、互动接口做本机轻量并发基线核验 | 错误率 <1%、P95 <800ms |
| **四维独立代码评审** | 测试 PASS 后，4 名独立只读评审员对最终快照审查并交叉质疑 | 加权 ≥90 且无安全/鉴权/SQL 注入一票否决 |
