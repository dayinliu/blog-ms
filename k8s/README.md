# blog-ms K8s 部署说明（契约 v1.0 · ARCHITECTURE.md 第 7 节）

namespace：`blog` · 镜像：`blog/{module}:1.0.0`（本地构建，不推送任何仓库） · 对外 NodePort：gateway **30080** / portal **30081** / admin **30082**。

## 目录结构

```
k8s/
├── 00-namespace.yaml            # namespace blog
├── 01-configmap-secret.yaml     # blog-app-env（公共环境变量）+ blog-app-secret（占位密钥 ⚠ 部署前替换）
├── 10-middleware/               # mysql / redis / nacos / elasticsearch / rabbitmq / minio（单副本 + PVC）
├── 20-services/                 # gateway(30080) user(8101) article(8102) comment(8103)
│                                # search(8104) notification(8105) media(8106) admin(8107) 全部 1 副本 -Xmx512m
└── 30-frontend/                 # portal(30081) admin(30082)
```

环境变量按第 7 节约定经 `envFrom`（`blog-app-env` + `blog-app-secret`）注入全部业务服务；
各服务独有的库名（`MYSQL_DB` / `MYSQL_DATABASE`）在各自清单中单独注入。
探针：业务服务统一 `/actuator/health`（liveness + readiness）。

## 部署顺序

```bash
# 0) 前置（仅 Linux 节点）：ES 需要 vm.max_map_count>=262144
#    sudo sysctl -w vm.max_map_count=262144 并写入 /etc/sysctl.conf

# 1) namespace
kubectl apply -f k8s/00-namespace.yaml

# 2) 配置与密钥 —— 先编辑 k8s/01-configmap-secret.yaml，把 change-me-* 换成强随机值！
kubectl apply -f k8s/01-configmap-secret.yaml

# 3) MySQL 初始化 SQL（可选但推荐；首次启动自动执行 docker/db/init/*.sql）
kubectl -n blog create configmap mysql-init-sql --from-file=docker/db/init/
#    然后取消 10-middleware/mysql.yaml 中 init-sql 挂载两处注释，再 apply

# 4) 中间件（先等全部 Ready 再上业务）
kubectl apply -f k8s/10-middleware/
kubectl -n blog get pods -w        # mysql/redis/nacos/elasticsearch/rabbitmq/minio 全部 Running

# 5) 构建并加载镜像（Windows PowerShell，仓库根目录）
mvn -pl gateway,user,article,comment,search,notification,media,admin -am package -DskipTests
./docker/dockerfiles/build-images.ps1
#    minikube：  for m in gateway user article comment search notification media admin portal admin-ui; do minikube image load blog/$m:1.0.0; done
#    kind：      for m in ...; do kind load docker-image blog/$m:1.0.0; done
#    （镜像不入仓库，本地集群需显式加载；imagePullPolicy 为 IfNotPresent）

# 6) 业务服务（gateway 依赖 nacos 注册发现，等业务服务全部就绪后再验前端）
kubectl apply -f k8s/20-services/

# 7) 前端
kubectl apply -f k8s/30-frontend/
```

## 验证命令

```bash
# 全部 Pod Running/Ready
kubectl -n blog get pods
# Service 与 NodePort
kubectl -n blog get svc

# 探活（NODE_IP 为任一节点地址）
curl http://$NODE_IP:30080/actuator/health                       # gateway
curl "http://$NODE_IP:30080/api/v1/article/list?page=1&size=10"  # 公开文章列表（经 gateway 路由）
curl http://$NODE_IP:30081/                                      # portal 首页（SPA）
curl http://$NODE_IP:30082/                                      # admin 登录页（SPA）

# 注册管理员并调 dashboard（ADMIN 账号由 user_db 种子数据提供，或注册后改 role）
TOKEN=$(curl -s -X POST http://$NODE_IP:30080/api/v1/user/login \
  -H "Content-Type: application/json" \
  -d '{"username":"admin","password":"<种子密码>"}' | jq -r .data.token)
curl http://$NODE_IP:30080/api/v1/admin/dashboard -H "Authorization: Bearer $TOKEN"

# 日志排查
kubectl -n blog logs deploy/gateway --tail=100
kubectl -n blog logs deploy/admin --tail=100
```

## 卸载

```bash
kubectl delete -f k8s/30-frontend/ -f k8s/20-services/ -f k8s/10-middleware/
kubectl -n blog delete secret blog-app-secret configmap blog-app-env   # 及 mysql-init-sql（如已创建）
kubectl delete -f k8s/00-namespace.yaml                                # PVC 随 namespace 级联删除，数据不可恢复
```

## 注意事项

- `01-configmap-secret.yaml` 内均为**占位密钥**，只可本地/演示环境直接使用；JWT_SECRET 需 ≥32 字符且 user/gateway 两端一致。
- ES 单节点 + `xpack.security.enabled=false`、`ES_JAVA_OPTS=-Xms512m -Xmx1g`；首次启动较慢（readiness 宽限 5 分钟）。
- 中间件 PVC 使用集群默认 StorageClass；如集群未配置默认 SC，需在各 PVC 中补 `spec.storageClassName`。
- MinIO bucket `blog-media`（匿名只读）由 media-service 启动时自动创建，无需手工初始化。
