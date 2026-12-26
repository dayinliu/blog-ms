<div align="center">

<img src="frontend/portal/public/favicon.svg" width="68" alt="云栖小筑山湖标志">

# 云栖小筑 · blog-ms

**一个支持多人写作、阅读与互动的微服务博客平台**

Java 17　·　Spring Boot 3　·　Spring Cloud Alibaba　·　Vue 3　·　Docker Compose

[界面预览](#界面预览)　/　[快速启动](#快速启动)　/　[架构与源码](#架构与源码)　/　[仅限非商业使用](#使用许可)

</div>

![云栖小筑首页，左侧是湖畔木屋的精选文章，右侧是技术和生活专题，下方是文章流与热门榜](docs/screenshots/home.jpg)

在首页选一篇山野游记，点进作者主页，关注他下一次出发的消息。也可以打开创作者中心，用 Markdown 写下自己的路线、照片和沿途见闻。

云栖小筑把读者和作者放在同一个站点，另设独立管理后台。仓库包含两套前端、网关、八个业务服务，以及一组可以在本机导入的[示例文章与封面](docker/db/demo/README.md)。

## 界面预览

以下截图来自本地 Docker Compose 环境。点击图片可查看原图。

| 阅读文章 | 搜索文章 |
| :--- | :--- |
| [![文章详情与作者名片](docs/screenshots/reading.jpg)](docs/screenshots/reading.jpg) | [![搜索“山”返回摄影与旅行两篇文章](docs/screenshots/search.jpg)](docs/screenshots/search.jpg) |
| 从封面进入正文，查看作者名片，点赞、收藏或参与评论。 | 搜索「山」，既能找到山脊摄影教程，也能读到湖边徒步游记。还可以按分类缩小范围。 |

| 创作者中心 | 管理后台 |
| :--- | :--- |
| [![Markdown 编辑器与实时预览](docs/screenshots/editor.jpg)](docs/screenshots/editor.jpg) | [![仪表盘展示用户、内容、互动和待办统计](docs/screenshots/dashboard.jpg)](docs/screenshots/dashboard.jpg) |
| 左侧写 Markdown，右侧看排版。草稿自动保存，发布前可设置封面、摘要、分类和标签。 | 从仪表盘查看文章状态和待办数量，进入评论审核、举报管理、媒体库和用户管理。 |

### 手机端

| 精选与文章流 | 按月归档 | 关键词搜索 |
| :---: | :---: | :---: |
| ![手机首页](docs/screenshots/mobile-home.jpg) | ![手机归档页](docs/screenshots/mobile-archives.jpg) | ![手机搜索页](docs/screenshots/mobile-search.jpg) |

## 快速启动

准备 **JDK 17、Maven 3.9 和 Docker Compose v2**。前端在镜像内构建，本机无需单独安装 Node.js。

### 1. 获取项目

~~~sh
git clone https://github.com/dayinliu/blog-ms.git
cd blog-ms
cp .env.example .env
~~~

在 `.env` 中为 MySQL、RabbitMQ 和 MinIO 分别设置随机密码。为 `JWT_SECRET` 设置至少 32 字节的独立随机值。请勿提交该文件。

### 2. 构建并启动

~~~sh
mvn clean package -DskipTests
docker compose up -d --build
docker compose ps
~~~

后端镜像会复制 Maven 生成的 JAR，因此需要先打包。首次启动请等待数据库初始化和服务注册完成。

| 入口 | 本机地址 | 可以先试试 |
| --- | --- | --- |
| 博客与创作中心 | [127.0.0.1:5173](http://127.0.0.1:5173) | 注册账号，写一篇带封面的文章并发布 |
| 管理后台 | [127.0.0.1:5174](http://127.0.0.1:5174) | 通过仪表盘查看已发布文章数 |

> [!WARNING]
> 初始管理员为 `admin`，初始密码为 `admin123`，仅供本机测试。首次登录后请立即修改密码。对外部署前请替换示例凭据并检查访问控制。已有数据库卷不会自动重新执行初始化脚本。

### 3. 复现截图中的内容（可选）

新环境默认不含截图中的游记和摄影文章。先用 Python 3 在项目根目录预览导入计划。

~~~sh
python docker/db/demo/seed.py
~~~

确认目标是本机的 `blog-ms-mysql-1` 容器后，按[演示数据说明](docker/db/demo/README.md)导入并保留回执。脚本会跳过同名文章，也可能下架匹配的自动化测试文章。截图中的互动数和后台统计取决于本地数据。

<details>
<summary>查看日志、停止环境与运行测试</summary>

~~~sh
# 查看网关日志
docker compose logs -f gateway

# 停止服务并保留数据卷
docker compose down

# 运行后端测试
mvn test

# 运行门户布局测试（需本机安装 Node.js 20）
node --test frontend/portal/tests/layout.test.mjs
~~~

</details>

## 架构与源码

### 一篇文章发布后，搜索页如何找到它？

~~~mermaid
flowchart LR
    A[创作者] --> B[网关]
    B --> C[文章服务]
    C --> D[(MySQL<br/>文章与事件发件箱)]
    D --> E[事件投递器]
    E --> F[RabbitMQ]
    F --> G[搜索服务]
    G --> H[(Elasticsearch)]
    I[读者搜索] --> B
    B --> G
~~~

文章服务在同一个数据库事务中保存文章和待发送的事件。提交后，投递器尝试把事件发给 RabbitMQ。若发送失败，定时任务会重新投递。搜索服务消费事件后更新 Elasticsearch 索引，因此刚发布的文章可能稍晚才出现在搜索结果里。

沿着这条路径读源码，可以从 [文章发布](article/src/main/java/com/blog/article/service/impl/ArticleServiceImpl.java) 看到 [事件投递与重试](article/src/main/java/com/blog/article/mq/ArticleOutboxRelay.java)，再看 [索引事件消费](search/src/main/java/com/blog/search/mq/ArticleEventConsumer.java) 和 [搜索查询](search/src/main/java/com/blog/search/service/impl/SearchServiceImpl.java)。

### 按功能找代码

| 功能 | 目录 | 主要职责 |
| --- | --- | --- |
| 网页入口 | [portal](frontend/portal) · [admin](frontend/admin) | 读者与创作者共用的门户、独立管理后台 |
| 身份与访问 | [gateway](gateway) · [user](user) | 网关路由、JWT 鉴权、账号与个人资料 |
| 内容与检索 | [article](article) · [media](media) · [search](search) | 草稿与发布、MinIO 图片存储、全文检索 |
| 社区互动 | [comment](comment) · [interaction](interaction) · [notification](notification) | 评论、点赞、收藏、关注与站内通知 |
| 管理与公共组件 | [admin](admin) · [common](common) | 后台统计、内容治理、跨服务接口与公共组件 |
| 环境与部署 | [Compose](compose.yaml) · [docker](docker) · [k8s](k8s) | 本地运行、数据库脚本、镜像构建与 Kubernetes 部署参考 |

深入了解多用户版本，请查看[架构设计](docs/ARCHITECTURE-V2.md)、[接口契约](docs/API-CONTRACTS-V2.md)和[数据库迁移说明](docs/DB-MIGRATION-V2.md)。

## 使用许可

Required Notice: Copyright 2026 dayinliu

项目原创代码采用 [PolyForm Noncommercial License 1.0.0](LICENSE)。允许按许可条款为非商业目的学习、运行、修改和分发。分发时请附上许可全文或许可链接，并保留必要声明。商业用途请事先向权利人取得单独书面授权。具体允许的用途和机构范围以许可原文为准。

第三方依赖和[演示封面照片](docker/db/demo/covers.md)沿用各自的许可。
