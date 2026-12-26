# blog-ms 全量镜像构建脚本（契约 v1.0 · 仅本地 docker build，不推送任何仓库）
#
# 前置（在仓库根目录执行）：
#   1. 后端 JAR： mvn -pl gateway,user,article,comment,search,notification,media,admin -am package -DskipTests
#   2. 前端依赖无需预装（多阶段构建内部 npm ci/install + vite build）
# 执行：
#   ./docker/dockerfiles/build-images.ps1
#
# 产物（10 个镜像）：
#   blog/gateway:1.0.0  blog/user:1.0.0  blog/article:1.0.0  blog/comment:1.0.0
#   blog/search:1.0.0   blog/notification:1.0.0  blog/media:1.0.0  blog/admin:1.0.0
#   blog/portal:1.0.0   blog/admin-ui:1.0.0
#
# 本脚本只负责构建；不执行 docker push / kubectl 等任何部署动作。

$ErrorActionPreference = "Stop"
$Version = "1.0.0"

# 仓库根目录 = docker/dockerfiles/ 上两级
$Root = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
$Dockerfiles = Join-Path $Root "docker\dockerfiles"

function Build-Image {
    param([string]$Dockerfile, [string]$Image, [string]$Context)
    Write-Host "==> docker build -f $Dockerfile -t $Image $Context"
    docker build -f $Dockerfile -t $Image $Context
    if ($LASTEXITCODE -ne 0) {
        Write-Error "构建失败：$Image (exit $LASTEXITCODE)"
        exit $LASTEXITCODE
    }
}

# ---------- 后端 9 个镜像（通用 Dockerfile，上下文 = 模块目录） ----------
$Modules = @("gateway", "user", "article", "comment", "search", "notification", "media", "admin", "interaction")
foreach ($m in $Modules) {
    $jar = Get-ChildItem -Path (Join-Path $Root "$m\target\*.jar") -ErrorAction SilentlyContinue |
        Where-Object { $_.Name -notlike "*.original" } |
        Select-Object -First 1
    if (-not $jar) {
        Write-Error "缺少 JAR：$m/target/*.jar —— 请先执行 mvn -pl ... -am package -DskipTests"
        exit 1
    }
    Build-Image -Dockerfile (Join-Path $Dockerfiles "Dockerfile.service") `
        -Image "blog/${m}:$Version" -Context (Join-Path $Root $m)
}

# ---------- 前端 2 个镜像（多阶段 node 构建 + nginx 运行） ----------
Build-Image -Dockerfile (Join-Path $Dockerfiles "Dockerfile.portal") `
    -Image "blog/portal:$Version" -Context (Join-Path $Root "frontend\portal")
Build-Image -Dockerfile (Join-Path $Dockerfiles "Dockerfile.admin") `
    -Image "blog/admin-ui:$Version" -Context (Join-Path $Root "frontend\admin")

Write-Host ""
Write-Host "全部 10 个镜像构建完成："
docker images --format "{{.Repository}}:{{.Tag}}  {{.Size}}" | Select-String "^blog/"
