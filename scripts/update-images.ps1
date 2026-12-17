# 스크립트: 검증된 이미지 SHA 선택과 로컬 Compose 갱신

#requires -Version 5.1
[CmdletBinding()] # PowerShell 고급 매개변수 바인딩 및 공통 매개변수 사용 활성화(어노테이션처럼 동작 및 규칙 부여)

# 외부에서 전달받을 서비스별 이미지 SHA 정의
param(
    [ValidatePattern('^[0-9a-fA-F]{40}$')]  # 숫자와 영문 a~f로 구성된 40자리인지 검사
    [string]$GatewayVersion,                # Gateway 이미지 버전을 저장할 변수

    [ValidatePattern('^[0-9a-fA-F]{40}$')]  # 숫자와 영문 a~f로 구성된 40자리인지 검사
    [string]$UserAuthVersion,               # User/Auth 이미지 버전을 저장할 변수

    [ValidatePattern('^[0-9a-fA-F]{40}$')]  # 숫자와 영문 a~f로 구성된 40자리인지 검사
    [string]$ItemVersion,                   # Item 이미지 버전을 저장할 변수

    [ValidatePattern('^[0-9a-fA-F]{40}$')]  # 숫자와 영문 a~f로 구성된 40자리인지 검사
    [string]$InventoryVersion,              # Inventory 이미지 버전을 저장할 변수

    [ValidatePattern('^[0-9a-fA-F]{40}$')]  # 숫자와 영문 a~f로 구성된 40자리인지 검사
    [string]$ProcurementVersion,            # Procurement 이미지 버전을 저장할 변수

    [ValidatePattern('^[0-9a-fA-F]{40}$')]  # 숫자와 영문 a~f로 구성된 40자리인지 검사
    [string]$SalesVersion,                  # Sales 이미지 버전을 저장할 변수

    [ValidatePattern('^[0-9a-fA-F]{40}$')]  # 숫자와 영문 a~f로 구성된 40자리인지 검사
    [string]$WebVersion                     # Web 이미지 버전을 저장할 변수
)

# 잘못된 변수나 속성 참조 등을 엄격하게 검사하도록 설정
Set-StrictMode -Version Latest
# 비종료 오류도 종료 오류로 처리하여 실행 중단
$ErrorActionPreference = 'Stop'



# === 외부 명령 실행과 실패 시 후속 작업 중단 ===
function Invoke-CheckedCommand {
    # 실행할 Command(외부 프로그램)과 Arguments(전달할 명령어 인자) 정의
    param([string]$Command, [string[]]$Arguments)

    # 호출 연산자로 외부 명령을 실행하고 인자 배열을 전달한 뒤 표준 출력 저장
    $output = & $Command @Arguments

    # 외부 프로그램의 종료 코드가 0이 아니면 예외 발생
    if ($LASTEXITCODE -ne 0) {
        throw "$Command 명령 실패 (종료 코드: $LASTEXITCODE)"
    }
    return $output
}



# === main push의 빌드 및 테스트와 GHCR 발행이 모두 성공한 최신 SHA 조회 ===
function Get-PublishedVersion {
    # Repository(조회할 GitHub 레포)와 RequiredJobs(이미지 선택에 필요한 CI Job 표시 이름) 정의
    param([string]$Repository, [string[]]$RequiredJobs)

    # main push로 실행된 CI 성공 이력을 최대 100건 조회
    # 실행 ID와 커밋 SHA를 JSON으로 반환받아 PowerShell 객체로 변환
    $runs = Invoke-CheckedCommand 'gh' @(
        'run', 'list', '--repo', $Repository, '--workflow', 'ci.yaml',
        '--branch', 'main', '--event', 'push', '--status', 'success',
        '--limit', '100', '--json', 'databaseId,headSha'
    ) | ConvertFrom-Json

    # 조회한 CI 실행 이력을 순차적으로 검사
    foreach ($run in $runs) {
        # 실행 ID를 기준으로 각 CI의 커밋 SHA와 Job 상세 정보 조회
        $details = Invoke-CheckedCommand 'gh' @(
            'run', 'view', [string]$run.databaseId, '--repo', $Repository,
            '--json', 'headSha,jobs'
        ) | ConvertFrom-Json

        # 실행이 완료되고 성공한 Job만 필터링하여 이름을 배열로 저장
        $successfulJobs = @($details.jobs | Where-Object {
            $_.status -eq 'completed' -and $_.conclusion -eq 'success'
        } | ForEach-Object { $_.name })

        # 서비스에 필요한 Job 중 성공 목록에 없는 이름 수집 (실패하거나 생략된 Job 포함)
        $missingJobs = @($RequiredJobs | Where-Object { $_ -notin $successfulJobs })

        # 필요한 Job이 모두 성공한 첫 실행 선택 (이미지 발행이 생략된 최신 CI는 건너뜀)
        if ($missingJobs.Count -eq 0) {
            # GitHub CLI에서 조회한 SHA의 형식과, 목록 및 상세 조회 간 일치 여부 검증
            if ($details.headSha -notmatch '^[0-9a-fA-F]{40}$' -or $details.headSha -ne $run.headSha) {
                throw "$Repository CI의 커밋 SHA 확인 실패"
            }
            # 조건을 충족한 SHA를 소문자로 변환하여 반환
            return $details.headSha.ToLowerInvariant()
        }
    }

    # 조회 범위 내 이미지 발행 성공 이력이 없으면 예외 발생
    throw "$Repository 최근 성공 CI 100건에서 빌드와 이미지 발행 성공 이력을 찾지 못했습니다."
}



# === 서비스별 이미지 정보 정의 ===
# CI 실행 결과에 표시되는 Job 이름 (Procurement와 Sales는 별도 표시 이름을 지정하지 않아 Job ID로 조회)
$koreanJobs = @('빌드 및 테스트', 'GHCR 이미지 발행')
$jobIds = @('build-and-test', 'publish-image')
# 웹은 Java 서비스와 구분되는 린트 및 빌드 Job 이름 사용
$webJobs = @('린트와 빌드', 'GHCR 이미지 발행')

# Name(콘솔 출력용 서비스 이름), Variable(Compose와 버전 기록 파일에 쓰는 환경변수 이름)
# Repository(이미지를 발행하는 GitHub 레포), RequiredJobs(모두 성공해야 하는 CI Job 표시 이름)
# Version(직접 지정한 SHA 또는 자동 조회 결과), 목록 순서는 버전 기록 파일 순서에 사용
$services = @(
    [pscustomobject]@{
        Name = 'Gateway'
        Variable = 'GATEWAY_VERSION'
        Repository = 'Skuad-erp/Skuad-erp-B-Infra'
        RequiredJobs = $koreanJobs
        Version = $GatewayVersion
    }
    [pscustomobject]@{
        Name = 'User/Auth'
        Variable = 'USER_AUTH_VERSION'
        Repository = 'Skuad-erp/Skuad-erp-B-User-auth'
        RequiredJobs = $koreanJobs
        Version = $UserAuthVersion
    }
    [pscustomobject]@{
        Name = 'Item'
        Variable = 'ITEM_VERSION'
        Repository = 'Skuad-erp/Skuad-erp-B-Item'
        RequiredJobs = $koreanJobs
        Version = $ItemVersion
    }
    [pscustomobject]@{
        Name = 'Inventory'
        Variable = 'INVENTORY_VERSION'
        Repository = 'Skuad-erp/Skuad-erp-B-Inventory'
        RequiredJobs = $koreanJobs
        Version = $InventoryVersion
    }
    [pscustomobject]@{
        Name = 'Procurement'
        Variable = 'PROCUREMENT_VERSION'
        Repository = 'Skuad-erp/Skuad-erp-B-Procurement'
        RequiredJobs = $jobIds
        Version = $ProcurementVersion
    }
    [pscustomobject]@{
        Name = 'Sales'
        Variable = 'SALES_VERSION'
        Repository = 'Skuad-erp/Skuad-erp-B-Sales'
        RequiredJobs = $jobIds
        Version = $SalesVersion
    }
    [pscustomobject]@{
        Name = 'Web'
        Variable = 'WEB_VERSION'
        Repository = 'Skuad-erp/Skuad-erp-web'
        RequiredJobs = $webJobs
        Version = $WebVersion
    }
)



# === 레포 및 환경설정 파일 경로 정의 ===

# 스크립트 위치를 기준으로 Infra 레포 경로 확인
$repoPath = Split-Path -Parent $PSScriptRoot
# DB 접속 정보 등 실행 환경설정 파일
$envPath = Join-Path $repoPath '.env'
# 마지막으로 정상 기동한 이미지 SHA 기록 파일
$versionsPath = Join-Path $repoPath '.env.images'
# 갱신 전 기존 이미지 SHA 백업 파일
$previousPath = Join-Path $repoPath '.env.images.previous'
# 이번 갱신에서 적용을 시도할 이미지 SHA 기록 파일
$attemptPath = Join-Path $repoPath '.env.images.attempt'



# === 필수 실행 조건 검증 ===

# 실행 환경설정에 필요한 .env 파일 존재 여부 검사
if (-not (Test-Path -LiteralPath $envPath -PathType Leaf)) {
    throw '.env.example을 참고해 Infra의 .env를 먼저 작성해 주세요.'
}
# 현재 실행 환경에서 Docker CLI 호출 가능 여부 검사
if (-not (Get-Command docker -ErrorAction SilentlyContinue)) {
    throw 'Docker CLI 설치와 PATH 설정을 확인해 주세요.'
}
# SHA를 지정하지 않은 서비스가 있을 때만 gh 설치 확인 (모두 지정하면 원격 조회 생략)
if (@($services | Where-Object { -not $_.Version }).Count -gt 0 -and -not (Get-Command gh -ErrorAction SilentlyContinue)) {
    throw '최신 SHA 조회에는 GitHub CLI 설치와 gh auth login이 필요합니다.'
}

# === 기존 프로세스 환경설정 보존 ===

# 기존 프로세스의 이미지 버전 보관 (환경변수 이름을 키로 사용하고, 미설정값도 보관)
$originalVersions = @{}
foreach ($service in $services) {
    $originalVersions[$service.Variable] = [Environment]::GetEnvironmentVariable($service.Variable, 'Process')
}

# 기존 콘솔 출력 인코딩 저장
$originalOutputEncoding = [Console]::OutputEncoding

# === 이미지 선택 및 Compose 갱신 (종료 시 기존 환경설정 복원) ===
try {

    # GitHub CLI의 한글 Job 이름 처리를 위해 콘솔 출력 인코딩을 UTF-8로 설정
    [Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)

    # 서비스마다 이번 갱신에 사용할 SHA를 확정하고 Compose 실행에 적용
    foreach ($service in $services) {
        # SHA가 빠진 서비스만 해당 레포의 CI 성공 조건으로 최신 발행 버전 조회
        if (-not $service.Version) {
            $service.Version = Get-PublishedVersion $service.Repository $service.RequiredJobs
        }

        # 직접 지정한 대문자 SHA도 이미지 태그와 기록 파일에서 소문자로 통일
        $service.Version = $service.Version.ToLowerInvariant()

        # 터미널에 남아 있던 값보다 이번에 선택한 SHA를 Compose가 사용하도록 임시 적용
        [Environment]::SetEnvironmentVariable($service.Variable, $service.Version, 'Process')
    }

    # 선택한 모든 SHA를 Compose 입력용 .env.images.attempt에 서비스 순서대로 기록 (BOM 없는 UTF-8)
    [IO.File]::WriteAllLines($attemptPath, [string[]]@(
        $services | ForEach-Object { "$($_.Variable)=$($_.Version)" }
    ), [Text.UTF8Encoding]::new($false))

    # Compose 명령에서 공통으로 사용할 프로젝트 경로, 환경설정 파일 및 YAML 파일 인자 정의
    $composeArguments = @(
        'compose', '--progress', 'plain', '--project-directory', $repoPath,
        '--env-file', $envPath, '--env-file', $attemptPath,
        '-f', (Join-Path $repoPath 'compose.yaml')
    )

    # 이번 갱신에서 사용할 서비스별 이미지 SHA 출력
    foreach ($service in $services) {
        Write-Host "$($service.Name): $($service.Version)"
    }

    # Compose 구성의 유효성 검증 (--quiet로 출력값 생략, 성공 여부만 확인)
    $null = Invoke-CheckedCommand 'docker' ($composeArguments + @('config', '--quiet'))

    # Compose에 정의된 모든 이미지 다운로드 (실패 시 컨테이너 갱신 중단)
    Invoke-CheckedCommand 'docker' ($composeArguments + @('pull')) | Out-Host

    # 기존에 정상 기동한 SHA 기록이 있으면 갱신 전 백업
    if (Test-Path -LiteralPath $versionsPath) {
        Copy-Item -LiteralPath $versionsPath -Destination $previousPath -Force
    }

    try {
        # 다운로드한 이미지로 Compose 갱신 및 정상 기동 확인 (최대 180초 대기)
        Invoke-CheckedCommand 'docker' ($composeArguments + @(
            'up', '-d', '--wait', '--wait-timeout', '180', '--pull', 'never'
        )) | Out-Host

    } catch {
        # catch: 기동 실패 처리

        # 기동 실패 시 자동 롤백 없이 오류 보고, 기존 성공 및 갱신 시도 SHA 보존
        Write-Warning 'Compose 갱신 후 기동 실패. 일부 서비스는 변경된 상태일 수 있습니다.'
        Write-Warning 'DB 볼륨은 유지됩니다. 로그와 DB 호환성 확인 후 재시도하거나 이전 SHA를 지정해 주세요.'
        Write-Warning '시도한 SHA: .env.images.attempt, 직전 성공 SHA: .env.images (최초 실행 시 없을 수 있음)'
        throw
    }

    # 정상 기동 확인 후 시도 SHA 파일을 적용 버전 기록 파일로 이동
    Move-Item -LiteralPath $attemptPath -Destination $versionsPath -Force

    # 이미지 갱신 및 버전 기록 완료 안내
    Write-Host 'Compose 갱신과 헬스 체크 완료. 적용 SHA를 .env.images에 기록했습니다.'

} finally {
    # finally: 기존 환경설정 복원

    # 스크립트 실행 전 콘솔 출력 인코딩 복원
    [Console]::OutputEncoding = $originalOutputEncoding

    # 성공 여부와 관계없이 기존 이미지 환경변수 복원 (미설정이던 변수는 제거)
    foreach ($service in $services) {
        [Environment]::SetEnvironmentVariable($service.Variable, $originalVersions[$service.Variable], 'Process')
    }
}
