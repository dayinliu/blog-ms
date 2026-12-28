# 只读检查，不记录响应正文，不请求会增加浏览量的详情接口。
[CmdletBinding()]
param(
    [Parameter(Mandatory)] [uri]$BaseUrl,
    [int]$TimeoutSec = 12
)
$ErrorActionPreference = 'Stop'
if (!$BaseUrl.IsAbsoluteUri -or $BaseUrl.UserInfo -or $BaseUrl.Query -or
    $BaseUrl.Fragment -or $BaseUrl.AbsolutePath -ne '/' -or
    ($BaseUrl.Scheme -ne 'https' -and !($BaseUrl.IsLoopback -and $BaseUrl.Scheme -eq 'http'))) {
    throw '请提供 HTTPS 站点根地址，只有本机测试允许 HTTP'
}
function Read-Endpoint([string]$Path) {
    try {
        $response = Invoke-WebRequest -Uri ([uri]::new($BaseUrl, $Path)) -UseBasicParsing -MaximumRedirection 0 -TimeoutSec $TimeoutSec
        if ($response.StatusCode -ne 200) { throw 'HTTP' }
        return $response
    } catch {
        throw "请求失败 $Path"
    }
}
$page = Read-Endpoint '/'
if ($page.Content -notmatch '<title>\s*云栖小筑\s*</title>' -or
    $page.Content -notmatch '<script[^>]*\bsrc="(/assets/[^"]+\.js)"') {
    throw '首页标题或入口脚本不符合预期'
}
$asset = Read-Endpoint $Matches[1]
if ($asset.Headers['Content-Type'] -notmatch 'javascript' -or !$asset.RawContentLength) {
    throw '入口脚本加载失败'
}
$result = Read-Endpoint '/api/v1/article/list?page=1&size=1'
try { $body = ConvertFrom-Json -InputObject $result.Content -ErrorAction Stop }
catch { throw '文章接口响应不是有效 JSON' }
if ($null -eq $body.code -or $body.code -ne 0 -or $null -eq $body.data.total -or
    $body.data.list -isnot [array] -or ($body.data.total -gt 0 -and !$body.data.list.Count)) {
    throw '文章列表业务状态或分页结构异常'
}
Write-Output '首页、入口脚本、文章列表检查通过'
