# ============================================================
# 智店副驾 · 一键前后端融合同步脚本（准备上云部署前执行）
# 作用：自动打包最新 Vue 3 前端产物，并清空同步到 Spring Boot 的 static 目录
# 使用方式：在项目根目录 PowerShell 中运行 .\build-for-cloud.ps1
# ============================================================

$ErrorActionPreference = "Stop"

$RootDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$FrontendDir = Join-Path $RootDir "frontend"
$BackendStaticDir = Join-Path $RootDir "backend\src\main\resources\static"

Write-Host "[1/3] 正在打包最新 Vue 3 前端页面..." -ForegroundColor Cyan
Push-Location $FrontendDir
npm run build
Pop-Location

Write-Host "[2/3] 正在清理并同步静态资源到 Spring Boot static 目录..." -ForegroundColor Cyan
if (Test-Path $BackendStaticDir) {
    Remove-Item -Path $BackendStaticDir -Recurse -Force
}
New-Item -ItemType Directory -Path $BackendStaticDir -Force | Out-Null
Copy-Item -Path (Join-Path $FrontendDir "dist\*") -Destination $BackendStaticDir -Recurse -Force

Write-Host "[3/3] 融合完成！现在 backend 已包含最新前端页面，访问 8080 端口即可直接打开完整应用。" -ForegroundColor Green
