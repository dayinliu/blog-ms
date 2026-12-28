# 在仓库根目录执行 mvn clean verify 后构建 9 个 Java 服务和 2 个前端。
# 只构建本地镜像。默认使用提交号，正式版本显式传入 -Version vX.Y.Z。
param(
    [ValidatePattern('^v(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$')]
    [string]$Version,
    [switch]$Plan
)
$ErrorActionPreference = "Stop"
$Root = (Resolve-Path (Join-Path $PSScriptRoot "../..")).Path
$Revision = git -C $Root rev-parse HEAD
if ($LASTEXITCODE -ne 0) { throw "无法确定 Git 提交" }
if (!$Version) { $Tag = "dev-" + $Revision.Substring(0,12) }
else {
    $Changes = git -C $Root status --porcelain
    if ($LASTEXITCODE -ne 0 -or $Changes) { throw "正式构建要求干净工作区" }
    $Tagged = git -C $Root rev-parse --verify --quiet "refs/tags/$Version^{commit}"
    if ($LASTEXITCODE -ne 0 -or $Tagged -ne $Revision) { throw "版本标签必须指向当前提交" }
    $Tag = $Version
}
$Dockerfiles = Join-Path $Root "docker\dockerfiles"

function Build-Image {
    param([string]$Dockerfile, [string]$Image, [string]$Context)
    Write-Host "==> docker build -f $Dockerfile -t $Image $Context"
    if ($Plan) { return }
    docker build --label "org.opencontainers.image.revision=$Revision" --label "org.opencontainers.image.version=$Tag" -f $Dockerfile -t $Image $Context
    if ($LASTEXITCODE -ne 0) {
        Write-Error "构建失败：$Image (exit $LASTEXITCODE)"
        exit $LASTEXITCODE
    }
}

# ---------- 后端 9 个镜像（通用 Dockerfile，上下文 = 模块目录） ----------
$Modules = @("gateway", "user", "article", "comment", "search", "notification", "media", "admin", "interaction")
foreach ($m in $Modules) {
    $jar = @(Get-ChildItem -Path (Join-Path $Root "$m/target/*.jar") -ErrorAction SilentlyContinue |
        Where-Object { $_.Name -notlike "*.original" } |
        Select-Object -ExpandProperty FullName)
    if ($jar.Count -ne 1) {
        Write-Error "要求唯一 JAR：$m/target/*.jar，请先执行 mvn clean verify"
        exit 1
    }
    Build-Image -Dockerfile (Join-Path $Dockerfiles "Dockerfile.service") `
        -Image "blog/${m}:$Tag" -Context (Join-Path $Root $m)
}

# ---------- 前端 2 个镜像（多阶段 node 构建 + nginx 运行） ----------
Build-Image -Dockerfile (Join-Path $Dockerfiles "Dockerfile.portal") `
    -Image "blog/portal:$Tag" -Context (Join-Path $Root "frontend\portal")
Build-Image -Dockerfile (Join-Path $Dockerfiles "Dockerfile.admin") `
    -Image "blog/admin-ui:$Tag" -Context (Join-Path $Root "frontend\admin")

Write-Host "版本 ${Tag}，提交 $Revision，共 11 个镜像"
