param(
    [string]$OutputDirectory,
    [switch]$SkipBuild
)

$ErrorActionPreference = 'Stop'
$projectDirectory = Split-Path -Parent $PSScriptRoot
if (-not $OutputDirectory) {
    $OutputDirectory = Join-Path $projectDirectory 'dist\windows-portable'
    if (Test-Path -LiteralPath $OutputDirectory) {
        $OutputDirectory += '-' + (Get-Date -Format 'yyyyMMdd-HHmmss')
    }
}
$OutputDirectory = [System.IO.Path]::GetFullPath($OutputDirectory)
if (Test-Path -LiteralPath $OutputDirectory) {
    throw "Output already exists: $OutputDirectory"
}
$runtimeDirectory = Join-Path $projectDirectory 'jre'
$configurationFile = Join-Path $projectDirectory 'config\app-config.json'
$iconFile = Join-Path $projectDirectory 'src\main\resources\delete_Icon.ico'
foreach ($requiredFile in @((Join-Path $runtimeDirectory 'bin\java.exe'), $configurationFile, $iconFile)) {
    if (-not (Test-Path -LiteralPath $requiredFile)) { throw "Required file missing: $requiredFile" }
}
$jpackageCommand = Get-Command jpackage.exe -ErrorAction Stop
Push-Location $projectDirectory
try {
    if (-not $SkipBuild) {
        $testJava = Join-Path $runtimeDirectory 'bin\java.exe'
        & mvn -B "-Djvm=$testJava" package
        if ($LASTEXITCODE -ne 0) { throw 'Maven build/tests failed; packaging cancelled.' }
    }
    $inputDirectory = Join-Path $projectDirectory ('target\windows-package-input-' + [guid]::NewGuid().ToString('N'))
    New-Item -ItemType Directory -Path $inputDirectory | Out-Null
    $jarName = 'DeleteLogsFinalVersion-1.0-SNAPSHOT.jar'
    Copy-Item -LiteralPath (Join-Path $projectDirectory ('target\' + $jarName)) -Destination $inputDirectory
    # jpackage expands APPDIR to the app/ folder. Keep the original relative config
    # reader/writer at the portable root even when the EXE is launched from elsewhere.
    & $jpackageCommand.Source --type app-image --name DeleteLogsFinalVersion `
        --app-version 1.0 --input $inputDirectory --main-jar $jarName `
        --main-class com.yungotec.DeleteLogsApp --runtime-image $runtimeDirectory `
        --icon $iconFile --dest $OutputDirectory --java-options '-Duser.dir=$APPDIR/..'
    if ($LASTEXITCODE -ne 0) { throw 'jpackage failed.' }
    $portableDirectory = Join-Path $OutputDirectory 'DeleteLogsFinalVersion'
    $portableConfigDirectory = Join-Path $portableDirectory 'config'
    New-Item -ItemType Directory -Path $portableConfigDirectory | Out-Null
    Copy-Item -LiteralPath $configurationFile -Destination $portableConfigDirectory
    $instructions = @'
DeleteLogsFinalVersion Windows 便携版

双击 DeleteLogsFinalVersion.exe 启动，无需安装 Java。
请保留整个程序目录，包括 app、runtime 和 config 文件夹。
配置文件位于 config\app-config.json，格式和软件内保存方式保持不变。
程序使用随包提供的 Java 17 与原软件图标。
测试仅使用本机模拟 FTP 服务；未连接真实装置。
实际 A35/980 装置业务验证请由使用者执行。
'@
    Set-Content -LiteralPath (Join-Path $portableDirectory '使用说明.txt') -Value $instructions -Encoding UTF8
    $testReports = Join-Path $projectDirectory 'target\surefire-reports'
    if (Test-Path -LiteralPath $testReports) {
        $reportDirectory = Join-Path $portableDirectory 'test-results'
        New-Item -ItemType Directory -Path $reportDirectory | Out-Null
        Get-ChildItem -LiteralPath $testReports -File -Filter '*.txt' |
            Copy-Item -Destination $reportDirectory
    }
    $zipFile = Join-Path $OutputDirectory 'DeleteLogsFinalVersion-portable.zip'
    Compress-Archive -LiteralPath $portableDirectory -DestinationPath $zipFile -CompressionLevel Optimal
    Write-Output ('EXE: ' + (Join-Path $portableDirectory 'DeleteLogsFinalVersion.exe'))
    Write-Output ('ZIP: ' + $zipFile)
} finally {
    Pop-Location
}
