# blog-ms 镜像构建说明（契约 v1.0 · 仅本地 docker build，不推送任何仓库）

## 文件

| 文件 | 用途 | 构建上下文 | 产物镜像 |
|---|---|---|---|
| `Dockerfile.service` | 后端通用镜像（eclipse-temurin:17-jre-alpine，`JAVA_OPTS=-Xmx512m`，非 root） | 各后端模块目录 | `blog/{gateway,user,article,comment,search,notification,media,admin,interaction}:dev-<12 位提交号>` |
| `Dockerfile.portal` | 读者端前端（node:22-alpine 构建 + nginx:alpine 运行，SPA try_files + /api 反代） | `frontend/portal` | `blog/portal:dev-<12 位提交号>` |
| `Dockerfile.admin` | 管理端前端（同上） | `frontend/admin` | `blog/admin-ui:dev-<12 位提交号>` |
| `build-images.ps1` | 一键构建全部 11 个镜像（校验 JAR 存在，失败即停） | — | — |

## 一键构建

```powershell
# 1) 先打包后端 JAR（仓库根目录）
mvn clean verify

# 2) 构建 11 个镜像（脚本内部会逐个 docker build）
./docker/dockerfiles/build-images.ps1
```

默认标签为 `dev-<12 位提交号>`。加 `-Plan` 可检查 JAR 和构建计划。正式构建请在全新检出的标签上执行 `mvn clean verify`，再执行 `./docker/dockerfiles/build-images.ps1 -Version v1.2.3`。版本必须与当前提交匹配。脚本不推送或部署。

## 手动构建示例

```bash
# 后端（上下文 = 模块目录）
docker build -f docker/dockerfiles/Dockerfile.service -t blog/user:dev-example user
docker build -f docker/dockerfiles/Dockerfile.service -t blog/admin:dev-example admin

# 前端（上下文 = 对应前端目录）
docker build -f docker/dockerfiles/Dockerfile.portal -t blog/portal:dev-example frontend/portal
docker build -f docker/dockerfiles/Dockerfile.admin   -t blog/admin-ui:dev-example frontend/admin
```

## 前端 nginx 配置

两个前端镜像内置相同的 `/etc/nginx/conf.d/default.conf`：

- `location /api/ { proxy_pass http://gateway.blog:8080; }` —— 反向代理到 K8s 内 Gateway（**不 StripPrefix**，路径原样透传）；其他环境（docker compose / 裸机）需改写 proxy_pass；
- `location / { try_files $uri $uri/ /index.html; }` —— SPA 路由回退；
- `client_max_body_size 10m` —— 媒体上传 multipart 兜底（media-service 业务限 5MB）。

## 注意

- 本目录只构建镜像；K8s 部署清单与顺序见 `k8s/README.md`。
- `docker/db/`（初始化 SQL）由 Lead 维护，本目录不涉及。
- 构建上下文务必按上表指定，否则 COPY 路径不匹配。
