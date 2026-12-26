# 云栖小筑 · blog-ms

基于 Spring Cloud Alibaba 和 Vue 3 的多用户博客平台。读者可以搜索文章、发表评论、关注作者，创作者可以管理文章和上传图片，管理员可以处理举报和管理用户。

**仅限非商业使用** · [许可全文](LICENSE) · [架构](docs/ARCHITECTURE-V2.md) · [接口](docs/API-CONTRACTS-V2.md) · [数据库迁移](docs/DB-MIGRATION-V2.md)

## 本地启动

准备 JDK 17、Maven 3.9 和带 Compose 的 Docker。在仓库根目录执行以下命令。

~~~sh
git clone https://github.com/dayinliu/blog-ms.git
cd blog-ms
cp .env.example .env
~~~

编辑 .env，为 MySQL、RabbitMQ 和 MinIO 分别设置随机密码。JWT_SECRET 使用至少 32 字节的独立随机值。请勿提交 .env。

~~~sh
mvn clean package -DskipTests
docker compose up -d --build
docker compose ps
~~~

后端镜像直接复制 Maven 生成的 JAR，前端镜像在构建时安装依赖。首次启动需要等待数据库初始化和各服务注册。

| 入口 | 本机地址 |
| --- | --- |
| 博客与创作中心 | http://127.0.0.1:5173 |
| 管理后台 | http://127.0.0.1:5174 |

**安全提示**　初始管理员为 admin，初始密码为 admin123。仅用于本机测试，请立即修改密码。对外部署前请替换所有示例凭据并检查访问控制。已有数据库卷不会重新执行初始化脚本。

想预览示例文章，可按[演示数据说明](docker/db/demo/README.md)导入。使用 docker compose logs -f gateway 查看网关日志，使用 docker compose down 停止服务并保留数据卷。

## 项目结构

- frontend/portal 和 frontend/admin 分别提供读者端与管理端。
- gateway 负责路由和鉴权，common 提供公共组件与服务接口。
- user、article、comment、interaction、notification、media、search 和 admin 分别承载业务服务。
- docker 提供数据库脚本与镜像构建文件，k8s 提供部署参考。多用户版本的本地运行配置以 compose.yaml 为准。

## 使用许可

Required Notice: Copyright 2026 dayinliu

项目原创代码采用 [PolyForm Noncommercial License 1.0.0](LICENSE)。允许按许可条款为非商业目的学习、运行、修改和分发。分发时请附上许可全文或许可链接，并保留必要声明。商业用途请事先向权利人取得单独书面授权。具体允许的用途和机构范围以许可原文为准。

第三方依赖和[演示封面照片](docker/db/demo/covers.md)沿用各自的许可。
