# blog-ms · 多 CLI 通用项目入口（AGENTS.md）

> 任何 AI CLI（DSH / Claude Code / Kimi Code / Antigravity / Codex）进入本仓库时，**第一步先读本文件**。

## 1. 环境与部署真相源（防换 CLI 失忆）

- 本仓库为 **公开仓库**，不存放任何真实生产 IP、云项目 ID、服务器路径或密钥。
- **涉及生产部署、线上巡检、回滚或环境排查前，必须先读取本机环境台账**：
  - Windows：`%USERPROFILE%\.secrets\project-env\blog-ms.json`
  - Linux / macOS：`~/.secrets/project-env/blog-ms.json`
- **生产发布与运维一律通过台账中登记的私有 CD 仓库（GitHub Actions + OIDC）执行**：
  - 统一复用本机已登录的 `gh` CLI（`gh workflow run` / `gh run watch`），本地不需要配置云厂商密钥，也不得手改线上容器代码。
  - 若台账缺失，按 `dev-env-bootstrap` 引导补齐，严禁将密钥明文写入任何文件或日志。

## 2. 项目结构与常用命令

- **后端（Spring Cloud Alibaba + Java 17）**：`common/`、`gateway/`、`user/`、`article/`、`comment/`、`search/`、`notification/`、`media/`、`admin/`、`interaction/`
  - 单元测试：`mvn -pl common/blog-common-core,<涉事模块> -am test`（本机 Maven 路径见环境台账 `commands.maven`）
  - 全量验证：`mvn -B -ntp clean verify`
- **前端（Vue 3 + Vite）**：`frontend/portal/`（门户）、`frontend/admin/`（管理台）
  - 门户构建：`npm --prefix frontend/portal run build`
  - 管理台构建：`npm --prefix frontend/admin run build`
- **镜像发布 CI**：[.github/workflows/release-images.yml](.github/workflows/release-images.yml)（在 `main` 推送附注标签 `vX.Y.Z` 自动构建并推送全部 11 个服务镜像至 GHCR）。

## 3. Bug 修复与迭代标准流程

1. **小 Bug（Fast Path）**：影响 1~3 个文件、无表结构/API 契约/权限/架构变更、根因明确 → 遵循通用技能 `bug-fix-standard`：
   - 先用四句人话汇报根因（位置 / 正确 vs 实际 / 触发场景 / 现象）+ `file:line`
   - 从 `main` 切 `fix/<主题或单号>` 分支（严禁在 `main` 直接改码）
   - 最小修复 + 补回归测试（可行时做反向验证）
   - **本地真验**：后端跑测；涉及移动端/UI 改动必须在真实对应视口（如 390×844）加载数据并截屏核验，不能只跑 `npm run build`
   - 经授权后 push 并 `gh pr create` → 等 `verify` CI 全绿 → 合入 `main` → 如需上线则递增 patch 版本打 `vX.Y.Z` 附注标签并走私有 CD 仓发布
2. **复杂 Bug / 新功能（Heavy Path）**：跨多微服务/公共层、涉及 DB 迁移或接口契约、并发一致性、根因存疑 → 转 `t3-team-lead` 或 `dev-pipeline`（工单冻结 AC → 隔离工作树 → `dev-test-gate` → `dev-review-gate`）。

## 4. 红线约定

- 禁止直推 `main`；禁止未经用户授权执行 `git push`、合并 PR、打发版 tag、生产发布或线上数据库写操作。
- 生产环境严禁执行带删卷参数的命令（如 `docker compose down -v`）或重跑初始化 SQL。
- 所有容器与数据库时间统一使用 `Asia/Shanghai`（东八区）。
