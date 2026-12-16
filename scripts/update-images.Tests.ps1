# 테스트 스크립트: 임시 파일과 테스트용 CLI 함수로 이미지 갱신 및 실패 처리 검증 (실제 조회, 변경 없음)

#requires -Version 5.1

# === 검증 환경과 초기 데이터 정의 ===

# 초기화되지 않은 변수나 존재하지 않는 속성 참조 검사
Set-StrictMode -Version Latest
# 비종료 오류도 종료 오류로 처리하여 검증 중단
$ErrorActionPreference = 'Stop'

# 테스트 전용 폴더: 시스템 임시 경로에 하이픈 없는 GUID를 붙여 파일 충돌 방지
$testRoot = Join-Path ([IO.Path]::GetTempPath()) ('skuad-images-tests-' + [guid]::NewGuid().ToString('N'))
# 테스트 대상: 실제 스크립트를 복사해 실행할 임시 경로
$scriptPath = Join-Path $testRoot 'scripts/update-images.ps1'

# 마지막 정상 기동에 성공한 이미지 SHA 기록 파일
$versionsPath = Join-Path $testRoot '.env.images'
# 이번 갱신에서 적용을 시도할 이미지 SHA 기록 파일
$attemptPath = Join-Path $testRoot '.env.images.attempt'
# 갱신 전 기존 이미지 SHA 백업 파일
$previousPath = Join-Path $testRoot '.env.images.previous'
# 갱신 스크립트와 같은 순서의 이미지 버전 환경변수 목록 (적용값과 기록 파일 검증에 공통 사용)
$versionVariables = @(
    'GATEWAY_VERSION', 'USER_AUTH_VERSION',
    'ITEM_VERSION', 'INVENTORY_VERSION', 'PROCUREMENT_VERSION', 'SALES_VERSION',
    'WEB_VERSION'
)
# 서비스 순번에 해당하는 숫자를 40회 반복해 기존 성공 기록 구성 (백업과 실패 후 원본 보존 검증)
$oldVersions = -join (0..($versionVariables.Count - 1) | ForEach-Object {
    "$($versionVariables[$_])=$([string]($_ + 1) * 40)`n"
})

# 실행 설정: 실제 접속 정보 대신 사용할 테스트용 .env 내용 (DB 연결 없음)
$envContent = "USER_AUTH_DB_NAME=skuad_test`nUSER_AUTH_DB_USERNAME=test`nUSER_AUTH_DB_PASSWORD=test-only`n"

# 검증에 성공한 테스트 시나리오 수 (반복문 안의 각 실패 상황도 개별 집계)
$passed = 0

# 테스트에서 임시 값을 덮어쓰기 전에 실제 터미널의 서비스별 이미지 환경변수 보관
$originalVersions = @{}
foreach ($variable in $versionVariables) {
    $originalVersions[$variable] = [Environment]::GetEnvironmentVariable($variable, 'Process')
}



# === 검증 조건이 false이면 지정된 메시지로 예외를 발생시켜 테스트 실패 처리 ===
function Assert-True {
    # Condition(참인지 검사할 조건)과 Message(검증 실패 시 표시할 오류 메시지) 정의
    param([bool]$Condition, [string]$Message)
    if (-not $Condition) { throw $Message }
}



# === GitHub CLI 대역 ===
# 대역(Test Double: 실제 외부 프로그램의 동작을 대신하는 테스트용 함수)
# 실제 원격 조회 없이 테스트 상황에 따른 가상의 조회 결과 반환
function gh {
    # CLI 호출 시 전달되는 모든 명령어 인자를 문자열 배열로 수집
    param(
        # 개별 매개변수에 할당되지 않은 인자만 수집 (함수에 별도 매개변수가 없으므로 모두 수집)
        [Parameter(ValueFromRemainingArguments = $true)]

        # CommandArguments(GitHub CLI 호출 시 전달된 명령어 인자) 정의
        [string[]]$CommandArguments
    )

    # 인자 배열을 공백으로 연결하여 명령 호출 기록에 추가
    # 전역 변수를 사용하여 테스트 함수와 대상 스크립트 간 상태 공유
    $global:ImageUpdateTestState.Commands.Add('gh ' + ($CommandArguments -join ' '))

    # 실제 외부 프로그램 대신 검사될 정상 종료 코드 설정
    $global:LASTEXITCODE = 0

    # GitHub 조회 실패 시 비정상 종료 코드를 설정하고 함수 종료
    if ($global:ImageUpdateTestState.Mode -eq 'query-failure') {
        $global:LASTEXITCODE = 1
        return
    }

    # 레포 이름의 위치를 확인하기 위해 --repo(레포 지정 옵션)의 인덱스 조회
    $repoIndex = [Array]::IndexOf($CommandArguments, '--repo')

    # --repo 다음 인자의 레포 이름 확인 후 테스트용 가상 SHA 생성
    # Infra: a 40개
    # 그 외: b 40개
    $sha = if ($CommandArguments[$repoIndex + 1] -like '*-Infra') { 'a' * 40 } else { 'b' * 40 }

    # 명령어 인자 배열의 두 번째 요소를 확인하여 CI 실행 목록 조회(gh run list)인지 검사
    if ($CommandArguments[1] -eq 'list') {
        # gh run list 응답: 실행 이력이 없거나 최신 CI의 발행이 생략된 상황 구성

        # 성공한 CI 실행 이력이 없는 경우 빈 JSON 배열 반환
        if ($global:ImageUpdateTestState.Mode -eq 'no-runs') { return '[]' }

        # 현재 테스트 모드가 최신 CI의 이미지 발행이 생략된 상황(skip-latest)인지 확인
        if ($global:ImageUpdateTestState.Mode -in @('skip-latest', 'web-build-failure')) {
            # 최신 CI를 건너뛰고 이전 CI를 선택하는지 검증하기 위해 실행 이력 2건 구성
            # 각 실행 이력을 해시 테이블로 정의하고 실제 GitHub CLI의 응답 형식(JSON)으로 변환하여 반환
            return ConvertTo-Json @(
                @{ databaseId = 2; headSha = 'c' * 40 }
                @{ databaseId = 1; headSha = $sha }
            )
        }
        # 일반적인 CI 실행 목록 조회 상황에서는 실행 이력 1건 구성
        # 실행 ID와 커밋 SHA를 해시 테이블로 정의하고 실제 GitHub CLI의 응답 형식(JSON)으로 변환하여 반환
        return ConvertTo-Json @(@{ databaseId = 1; headSha = $sha })
    }

    # 현재 테스트 모드가 최신 CI의 이미지 발행이 생략된 상황(skip-latest)인지 확인하고 상세 조회 대상의 실행 ID 검사
    # 두 조건을 모두 충족하면 이미지 발행 결과를 skipped로 설정하고 그 외에는 success로 설정
    $conclusion = if ($global:ImageUpdateTestState.Mode -eq 'skip-latest' -and $CommandArguments[2] -eq '2') {
        'skipped'
    } else {
        'success'
    }
    # 상세 조회 대상의 실행 ID가 2이면 목록 조회에서 반환한 SHA와 동일하게 설정
    if ($CommandArguments[2] -eq '2') { $sha = 'c' * 40 }

    # 현재 테스트 모드가 SHA 형식 오류 검증 모드(bad-sha)라면 40자리 16진수 형식을 만족하지 않는 SHA 설정
    if ($global:ImageUpdateTestState.Mode -eq 'bad-sha') { $sha = 'invalid' }

    # 현재 테스트 모드가 SHA 불일치 검증 모드(mismatched-sha)라면 정상 형식이지만 목록 조회 결과와 다른 SHA 설정
    if ($global:ImageUpdateTestState.Mode -eq 'mismatched-sha') { $sha = 'e' * 40 }

    # 실제 GitHub 조회 결과에 맞춰 레포별 CI Job 표시 이름 선택
    # korean-jobs-only 모드에서는 일부러 한글 이름만 반환해 잘못된 성공 경로 재현
    $jobNames = if ($CommandArguments[$repoIndex + 1] -eq 'Skuad-erp/Skuad-erp-web') {
        @('린트와 빌드', 'GHCR 이미지 발행')
    } elseif (
        $global:ImageUpdateTestState.Mode -ne 'korean-jobs-only' -and
        $CommandArguments[$repoIndex + 1] -match '-(Procurement|Sales)$'
    ) {
        # Procurement와 Sales는 GitHub가 Job ID를 표시 이름으로 반환
        @('build-and-test', 'publish-image')
    } else {
        # 나머지 레포의 정상 응답과 레포별 조건 실패 테스트에 사용할 한글 표시 이름
        @('빌드 및 테스트', 'GHCR 이미지 발행')
    }

    # 중첩된 Job 정보도 JSON에 포함하도록 변환 깊이를 4로 지정
    return ConvertTo-Json -Depth 4 @{
        # headSha(상세 조회 대상 CI의 커밋 SHA)
        headSha = $sha

        # name(Job 표시 이름), status(실행 상태), conclusion(성공 또는 생략 등의 최종 결과)
        jobs = @(
            @{
                name = $jobNames[0]
                status = 'completed'
                conclusion = if (
                    $global:ImageUpdateTestState.Mode -eq 'web-build-failure' -and
                    $CommandArguments[$repoIndex + 1] -eq 'Skuad-erp/Skuad-erp-web' -and
                    $CommandArguments[2] -eq '2'
                ) { 'failure' } else { 'success' }
            }
            @{
                name = $jobNames[1]
                status = 'completed'
                conclusion = $conclusion
            }
        )
    }
}



# === Docker CLI 대역 ===
# 실제 Docker를 실행하지 않고 명령 호출 기록 및 종료 코드 설정
function docker {
    # CLI 호출 시 전달되는 모든 명령어 인자를 문자열 배열로 수집
    param(
        # 개별 매개변수에 할당되지 않은 인자만 수집 (함수에 별도 매개변수가 없으므로 모두 수집)
        [Parameter(ValueFromRemainingArguments = $true)]

        # CommandArguments(Docker CLI 호출 시 전달된 명령어 인자) 정의
        [string[]]$CommandArguments
    )

    # 인자 배열을 공백으로 연결하여 Docker 명령 호출 기록에 추가
    $global:ImageUpdateTestState.Commands.Add('docker ' + ($CommandArguments -join ' '))

    # 실제 외부 프로그램 대신 검사될 정상 종료 코드 설정
    $global:LASTEXITCODE = 0

    # 현재 테스트 모드와 명령어 인자 배열을 확인하여 실패를 재현할 Compose 명령인지 검사
    if (
        # config-failure: 인자 배열에 config가 포함된 경우
        ($global:ImageUpdateTestState.Mode -eq 'config-failure' -and 'config' -in $CommandArguments) -or
        # pull-failure: 인자 배열에 pull이 포함된 경우
        ($global:ImageUpdateTestState.Mode -eq 'pull-failure' -and 'pull' -in $CommandArguments) -or
        # up-failure: 인자 배열에 up이 포함된 경우
        ($global:ImageUpdateTestState.Mode -eq 'up-failure' -and 'up' -in $CommandArguments)
    ) {
        # 현재 테스트 모드에서 실패해야 하는 명령이 호출되면 비정상 종료 코드를 1로 설정
        $global:LASTEXITCODE = 1
    }

    # 명령어 인자 배열에 up이 포함되어 있는지 확인하여 Compose 갱신 명령인지 검사
    if ('up' -in $CommandArguments) {
        # Compose up 명령 대역이 호출된 시점의 프로세스 환경변수를 저장 (선택한 SHA가 Compose에 전달되는지 검증)
        foreach ($variable in $versionVariables) {
            $global:ImageUpdateTestState.Applied[$variable] = [Environment]::GetEnvironmentVariable($variable, 'Process')
        }
    }
}



# === 시나리오별 초기화 ===
function Reset-Scenario {
    # Mode(재현할 테스트 상황) 정의 (별도 지정이 없으면 정상 실행 모드 사용)
    param([string]$Mode = 'normal')

    # 테스트 함수와 CLI 대역 함수가 공유할 상태를 해시 테이블로 구성
    # 각 시나리오에서 이전 테스트의 영향을 받지 않도록 전역 테스트 상태 초기화
    $global:ImageUpdateTestState = @{
        # Mode(현재 재현할 테스트 상황)
        Mode = $Mode

        # Commands(실행 순서대로 저장할 명령 호출 기록)
        # 명령 호출 횟수가 정해져 있지 않으므로 요소를 추가할 수 있는 문자열 리스트 생성
        Commands = [Collections.Generic.List[string]]::new()

        # Applied(Compose up 호출 시점의 서비스별 SHA, 환경변수 이름이 키)를 빈 해시 테이블로 초기화
        Applied = @{}
    }

    # 테스트용 .env 파일과 기존 성공 버전 기록 파일의 내용을 초기값으로 덮어쓰기
    [IO.File]::WriteAllText((Join-Path $testRoot '.env'), $envContent)
    [IO.File]::WriteAllText($versionsPath, $oldVersions)

    # 갱신 시도 파일과 이전 성공 버전 백업 파일의 경로 순회
    foreach ($path in @($attemptPath, $previousPath)) {
        # 이전 테스트에서 생성한 파일이 존재하면 삭제
        if (Test-Path -LiteralPath $path) { Remove-Item -LiteralPath $path -Force }
    }

    # 터미널에 기존 값이 남은 상황을 재현 (갱신 중 선택한 SHA 적용과 종료 후 원래 값 복원 검증)
    foreach ($variable in $versionVariables) {
        [Environment]::SetEnvironmentVariable($variable, "original-$variable", 'Process')
    }
}



# === 서비스별 프로세스 환경변수가 갱신 실행 이전의 기준값으로 복원됐는지 확인 ===
function Test-VersionsRestored {
    # 초기화할 때 넣은 original-<환경변수 이름>과 다른 값이 하나도 없으면 복원 성공
    @($versionVariables | Where-Object {
        [Environment]::GetEnvironmentVariable($_, 'Process') -cne "original-$_"
    }).Count -eq 0
}



# === 예상한 실패 원인과 기존 상태 보존 검증 ===
function Assert-UpdateFailure {
    param(
        # ExpectedMessage(실제 예외 메시지에 포함되어야 하는 예상 오류 문구)
        [string]$ExpectedMessage,

        # ExpectedLastCommand(실패 직전 호출된 명령을 검사할 정규표현식 패턴, 미지정 시 검사 생략)
        [string]$ExpectedLastCommand,

        # Parameters(테스트 대상 스크립트에 전달할 매개변수, 기본값은 빈 해시 테이블)
        [hashtable]$Parameters = @{}
    )

    # 테스트 대상 스크립트에서 발생한 오류 객체를 저장할 변수를 null로 초기화
    $failure = $null

    try {
        # 호출 연산자(&)로 테스트 대상 스크립트 실행
        # 해시 테이블 Splatting(@Parameters)으로 매개변수 이름과 값 전달
        & $scriptPath @Parameters
    } catch {
        # 예외가 발생하면 현재 처리 중인 오류 객체($_)를 저장하여 실패 원인 검증에 사용
        $failure = $_
    }

    # 오류 객체가 저장되었는지 확인하여 테스트 대상 스크립트의 예외 발생 여부 검증
    Assert-True ($null -ne $failure) '실패해야 하는 갱신이 성공했습니다.'

    # 발생한 예외의 메시지에 예상 오류 문구가 포함되어 있는지 검사하여 실패 원인 검증
    Assert-True ($failure.Exception.Message.Contains($ExpectedMessage)) '예상한 오류 원인과 다르게 실패했습니다.'

    # 실패 직전 호출된 명령의 예상 패턴이 지정되어 있는지 확인
    # 동일한 오류 메시지가 발생하는 경우에도 마지막 명령을 비교하여 실패 단계 구분
    if ($ExpectedLastCommand) {
        # 명령 호출 기록의 요소 수가 0보다 큰지 확인하여 명령 호출 여부 검증
        Assert-True ($global:ImageUpdateTestState.Commands.Count -gt 0) '실패해야 하는 명령이 호출되지 않았습니다.'

        # 인덱스 -1로 마지막 명령 호출 기록을 조회하고 예상 정규표현식 패턴과 일치하는지 검증
        Assert-True (
            $global:ImageUpdateTestState.Commands[-1] -match $ExpectedLastCommand
        ) '예상한 명령 단계와 다르게 실패했습니다.'
    }

    # 성공 버전 파일의 전체 내용을 읽고 기존 기록과 대소문자를 구분하여 비교
    # 갱신 실패 이후 기존 성공 버전 기록이 변경되지 않았는지 검증
    Assert-True ([IO.File]::ReadAllText($versionsPath) -ceq $oldVersions) '기존 적용 버전이 변경됐습니다.'

    # 서비스별 프로세스 환경변수가 갱신 실행 이전의 기준값과 정확히 일치하는지 검증
    Assert-True (Test-VersionsRestored) '실패 후 서비스별 이미지 환경변수 복원 실패'
}



# === 테스트 환경 생성 및 시나리오 검증 ===
try {
    # 실제 레포와 분리된 임시 테스트 디렉터리 생성 (생성 결과는 $null에 할당하여 출력 생략)
    $null = New-Item -ItemType Directory -Path (Join-Path $testRoot 'scripts')

    # 실제 갱신 스크립트를 임시 디렉터리에 복사하여 테스트 중 실제 레포의 설정 파일 변경 방지
    Copy-Item -LiteralPath (Join-Path $PSScriptRoot 'update-images.ps1') -Destination $scriptPath



    # === 테스트 1: 최신 CI의 이미지 발행이 생략된 경우 이전 발행 성공 SHA 선택 검증 ===

    # 최신 CI의 이미지 발행이 생략된 테스트 모드(skip-latest)로 초기화
    Reset-Scenario 'skip-latest'

    # 이미지 SHA를 직접 지정하지 않고 테스트 대상 스크립트를 실행하여 자동 조회 수행
    & $scriptPath

    # Compose up 호출 시점에 기록된 Gateway SHA가 이전 이미지 발행 성공 SHA(a 40개)와 일치하는지 검증
    Assert-True ($global:ImageUpdateTestState.Applied['GATEWAY_VERSION'] -ceq ('a' * 40)) 'Gateway 발행 성공 SHA 선택 실패'

    # 최신 CI에서 발행이 생략된 경우 나머지 서비스도 이전 발행 성공 SHA(b 40개)를 적용하는지 확인
    foreach ($variable in $versionVariables | Where-Object { $_ -ne 'GATEWAY_VERSION' }) {
        Assert-True ($global:ImageUpdateTestState.Applied[$variable] -ceq ('b' * 40)) "$variable 발행 성공 SHA 선택 실패"
    }

    # 명령 호출 기록에서 main 브랜치의 push 이벤트로 실행된 성공 CI 목록 조회 명령만 필터링
    # 필터링 결과의 요소 수가 서비스 수와 같은지 확인하여 서비스별 CI 목록 조회 조건 검증
    Assert-True (
        @(
            $global:ImageUpdateTestState.Commands | Where-Object {
                $_ -like 'gh run list*--branch main --event push --status success*'
            }
        ).Count -eq $versionVariables.Count
    ) 'main push 성공 CI 조회 조건 누락'

    # 이전 버전 백업 파일의 전체 내용을 읽고 갱신 전 성공 버전 기록과 일치하는지 검증
    Assert-True ([IO.File]::ReadAllText($previousPath) -ceq $oldVersions) '이전 적용 버전 보존 실패'

    # 정상 기동 이후 갱신 시도 파일이 남아 있지 않은지 검증
    Assert-True (-not (Test-Path -LiteralPath $attemptPath)) '성공 후 시도 파일이 남았습니다.'

    # 전체 명령 호출 기록에서 docker로 시작하는 명령만 필터링하여 호출 순서대로 배열에 저장
    $dockerCommands = @($global:ImageUpdateTestState.Commands | Where-Object { $_ -like 'docker *' })

    # config, pull, up 세 단계만 호출했는지 검증
    Assert-True ($dockerCommands.Count -eq 3) '예상하지 않은 Docker 명령 호출 발생'

    # 첫 번째 명령이 config --quiet로 끝나는지 검사하여 Compose 구성 검증이 먼저 수행됐는지 확인
    Assert-True ($dockerCommands[0] -match ' config --quiet$') '첫 단계의 Compose 구성 검증 누락'

    # 두 번째 명령이 pull로 끝나는지 검사하여 구성 검증 이후 이미지 다운로드가 수행됐는지 확인
    Assert-True ($dockerCommands[1] -match ' pull$') '갱신 전 이미지 다운로드 누락'

    # 세 번째 명령에 up이 포함되어 있는지 검사하여 이미지 다운로드 이후 컨테이너 갱신이 호출됐는지 확인
    Assert-True ($dockerCommands[2] -match ' up ') '이미지 다운로드 후 컨테이너 갱신 누락'

    # 모든 검증 조건을 충족하면 성공한 테스트 시나리오 수를 1 증가
    $passed++



    # === 테스트 2: 모든 서비스의 SHA 직접 지정 및 기존 환경설정 보존 검증 ===

    # 정상 실행 모드(normal)로 테스트 환경 초기화
    Reset-Scenario

    # SHA 소문자 변환 여부를 검증하기 위해 모든 서비스의 SHA를 대문자로 직접 지정하여 실행
    # Gateway C, User/Auth D, Item E, Inventory F, Procurement와 Sales A, Web B 40개
    & $scriptPath -GatewayVersion ('C' * 40) -UserAuthVersion ('D' * 40) -ItemVersion ('E' * 40) `
        -InventoryVersion ('F' * 40) -ProcurementVersion ('A' * 40) -SalesVersion ('A' * 40) -WebVersion ('B' * 40)

    # 명령 호출 기록에서 gh로 시작하는 명령만 필터링
    # 모든 서비스의 SHA가 지정된 경우 GitHub 조회 명령의 호출 횟수가 0인지 검증
    Assert-True (
        @(
            $global:ImageUpdateTestState.Commands | Where-Object {
                $_ -like 'gh *'
            }
        ).Count -eq 0
    ) '고정 SHA에서 GitHub 조회 발생'

    # 서비스별로 기대하는 소문자 SHA (환경변수 이름이 키)
    $expectedVersions = @{
        GATEWAY_VERSION = 'c' * 40
        USER_AUTH_VERSION = 'd' * 40
        ITEM_VERSION = 'e' * 40
        INVENTORY_VERSION = 'f' * 40
        PROCUREMENT_VERSION = 'a' * 40
        SALES_VERSION = 'a' * 40
        WEB_VERSION = 'b' * 40
    }

    # Compose up 호출 시점에 기록된 서비스별 SHA를 소문자로 구성된 예상값과 비교
    # 대소문자를 구분하여 직접 지정한 대문자 SHA가 소문자로 변환됐는지 검증
    foreach ($variable in $versionVariables) {
        Assert-True (
            $global:ImageUpdateTestState.Applied[$variable] -ceq $expectedVersions[$variable]
        ) "$variable 지정 SHA의 소문자 변환 및 적용 실패"
    }

    # 갱신 완료 후 서비스별 프로세스 환경변수가 갱신 이전의 기준값으로 복원됐는지 검증
    Assert-True (Test-VersionsRestored) '터미널 환경변수 복원 실패'

    # 테스트용 .env 파일의 전체 내용을 읽고 갱신 전 내용과 비교하여 변경 여부 검증
    Assert-True ([IO.File]::ReadAllText((Join-Path $testRoot '.env')) -ceq $envContent) '.env 내용 변경 발생'

    # 정상 기동 이후 생성된 성공 버전 파일의 내용을 줄 단위로 읽어 배열에 저장
    $savedVersions = @(Get-Content -LiteralPath $versionsPath)

    # 성공 버전 파일의 줄 수가 서비스 수와 같은지 확인하여 예상하지 않은 항목이 기록됐는지 검증
    Assert-True ($savedVersions.Count -eq $versionVariables.Count) '성공 SHA 파일의 항목 수 불일치'

    # 각 줄에 서비스 정의 순서대로 환경변수 이름과 소문자로 변환된 SHA가 정확히 기록됐는지 검증
    for ($index = 0; $index -lt $versionVariables.Count; $index++) {
        $variable = $versionVariables[$index]
        Assert-True (
            $savedVersions[$index] -ceq "$variable=$($expectedVersions[$variable])"
        ) "$variable 성공 SHA 기록 실패"
    }

    $passed++



    # === 테스트 3: 한 서비스의 SHA만 직접 지정한 경우 나머지 서비스의 최신 SHA 조회 검증 ===

    # 정상 실행 모드로 테스트 환경 초기화
    Reset-Scenario

    # Gateway SHA만 직접 지정하여 테스트 대상 스크립트 실행
    & $scriptPath -GatewayVersion ('c' * 40)

    # Gateway에는 GitHub 조회 없이 직접 지정한 SHA(c 40개)가 적용되는지 검증
    Assert-True ($global:ImageUpdateTestState.Applied['GATEWAY_VERSION'] -ceq ('c' * 40)) 'Gateway 지정 SHA 적용 실패'

    # 직접 지정하지 않은 서비스에는 각 레포에서 자동 조회한 SHA(b 40개)가 적용되는지 검증
    foreach ($variable in $versionVariables | Where-Object { $_ -ne 'GATEWAY_VERSION' }) {
        Assert-True ($global:ImageUpdateTestState.Applied[$variable] -ceq ('b' * 40)) "$variable 자동 조회 SHA 적용 실패"
    }

    # 명령 호출 기록에서 Infra 레포에 대한 GitHub 조회 명령만 필터링
    # SHA를 직접 지정한 서비스의 조회 명령 호출 횟수가 0인지 검증
    Assert-True (
        @(
            $global:ImageUpdateTestState.Commands | Where-Object {
                $_ -like 'gh *Skuad-erp-B-Infra*'
            }
        ).Count -eq 0
    ) '고정한 서비스 조회 발생'

    $passed++



    # === 테스트 4: 최초 실행 성공을 모방한 경우 SHA 기록 검증 ===

    # 정상 실행 모드로 테스트 환경 초기화
    Reset-Scenario

    # 초기화 과정에서 생성된 기존 성공 버전 파일을 삭제하여 최초 실행 상황 재현
    Remove-Item -LiteralPath $versionsPath -Force

    # 모든 서비스의 SHA를 직접 지정하여 테스트 대상 스크립트 실행
    & $scriptPath -GatewayVersion ('a' * 40) -UserAuthVersion ('b' * 40) -ItemVersion ('b' * 40) `
        -InventoryVersion ('b' * 40) -ProcurementVersion ('b' * 40) -SalesVersion ('b' * 40) -WebVersion ('b' * 40)

    # 최초 실행 성공을 모방한 뒤 버전 기록 파일이 생성됐는지 검증
    Assert-True (Test-Path -LiteralPath $versionsPath) '최초 실행의 적용 SHA 기록 누락'

    # 백업할 기존 성공 버전이 없으므로 이전 버전 백업 파일이 생성되지 않았는지 검증
    Assert-True (-not (Test-Path -LiteralPath $previousPath)) '최초 실행에 잘못된 이전 버전 기록 생성'

    $passed++



    # === 테스트 5~8: GitHub 조회 및 SHA 검증 실패 처리 ===

    # GitHub 조회 실패, 성공 이력 없음, SHA 형식 오류 및 SHA 불일치 상황을 해시 테이블 배열로 구성
    # Mode(재현할 테스트 상황), Message(예외의 예상 문구), Command(실패 직전 명령의 정규표현식 패턴)
    $queryFailures = @(
        # GitHub CLI의 목록 조회 명령 자체가 실패한 상황
        @{
            Mode = 'query-failure'
            Message = 'gh 명령 실패'
            Command = '^gh run list '
        }

        # GitHub CLI의 목록 조회는 성공했으나 CI 성공 이력이 없는 상황
        @{
            Mode = 'no-runs'
            Message = '이미지 발행 성공 이력을 찾지 못했습니다.'
            Command = '^gh run list '
        }

        # CI 상세 조회에서 반환된 SHA가 40자리 16진수 형식을 만족하지 않는 상황
        @{
            Mode = 'bad-sha'
            Message = 'CI의 커밋 SHA 확인 실패'
            Command = '^gh run view '
        }

        # CI 상세 조회에서 반환된 SHA의 형식은 정상이나 목록 조회 결과와 일치하지 않는 상황
        @{
            Mode = 'mismatched-sha'
            Message = 'CI의 커밋 SHA 확인 실패'
            Command = '^gh run view '
        }
    )

    # 해시 테이블 배열에 정의된 네 가지 실패 시나리오를 순차적으로 검증
    foreach ($scenario in $queryFailures) {
        # 현재 시나리오에 정의된 테스트 모드로 초기화
        Reset-Scenario $scenario.Mode

        # 예상 오류 문구와 실패 직전 명령 패턴을 전달하여 지정한 원인으로 갱신이 실패했는지 검증
        # 기존 성공 버전 기록 및 프로세스 환경변수 보존 여부도 함께 검증
        Assert-UpdateFailure -ExpectedMessage $scenario.Message -ExpectedLastCommand $scenario.Command

        # 명령 호출 기록에서 Docker 명령만 필터링
        # 유효한 SHA를 선택하지 못한 경우 Docker 명령 호출 횟수가 0인지 검증
        Assert-True (
            @(
                $global:ImageUpdateTestState.Commands | Where-Object {
                    $_ -like 'docker *'
                }
            ).Count -eq 0
        ) "$($scenario.Mode) 이후 Docker 호출 발생"

        # 현재 실패 시나리오의 모든 검증 조건을 충족하면 성공 횟수를 1 증가
        $passed++
    }



    # === 테스트 9: 잘못된 SHA 입력 시 매개변수 검증 실패 처리 ===

    # 정상 실행 모드로 테스트 환경 초기화
    Reset-Scenario

    # GatewayVersion 매개변수에 40자리 16진수 형식을 만족하지 않는 값을 전달
    # 매개변수 검증 오류가 발생하고 예외 메시지에 GatewayVersion이 포함되어 있는지 검증
    Assert-UpdateFailure -ExpectedMessage 'GatewayVersion' -Parameters @{ GatewayVersion = 'not-a-sha' }

    # 매개변수 검증 단계에서 실행이 중단되어 GitHub 및 Docker 명령이 호출되지 않았는지 검증
    Assert-True ($global:ImageUpdateTestState.Commands.Count -eq 0) '잘못된 SHA 입력 후 명령 실행 발생'

    $passed++



    # === 테스트 10: 필수 실행 환경설정 파일 누락 시 실패 처리 ===

    # 정상 실행 모드로 테스트 환경 초기화
    Reset-Scenario

    # 테스트용 .env 파일을 삭제하여 필수 실행 환경설정이 누락된 상황 재현
    Remove-Item -LiteralPath (Join-Path $testRoot '.env') -Force

    # 필수 실행 환경설정 파일 검사에서 예상한 오류 메시지가 발생하는지 검증
    Assert-UpdateFailure -ExpectedMessage '.env를 먼저 작성해 주세요.'

    # 필수 파일 검사 단계에서 실행이 중단되어 GitHub 및 Docker 명령이 호출되지 않았는지 검증
    Assert-True ($global:ImageUpdateTestState.Commands.Count -eq 0) '.env 누락 후 명령 실행 발생'

    $passed++



    # === 테스트 11~12: Compose 구성 검증 및 이미지 다운로드 실패 처리 ===

    # Compose 구성 검증 실패와 이미지 다운로드 실패 상황을 순차적으로 검증
    foreach ($mode in @('config-failure', 'pull-failure')) {
        # 현재 반복에서 재현할 실패 상황으로 테스트 환경 초기화
        Reset-Scenario $mode

        # 구성 검증 실패 모드이면 config --quiet로 끝나는 명령 패턴 설정
        # 이미지 다운로드 실패 모드이면 pull로 끝나는 명령 패턴 설정
        $lastCommand = if ($mode -eq 'config-failure') { ' config --quiet$' } else { ' pull$' }

        # Docker 명령 실패에 해당하는 오류 메시지가 발생하고 마지막 호출 명령이 예상 패턴과 일치하는지 검증
        # 기존 성공 버전 기록 및 프로세스 환경변수 보존 여부도 함께 검증
        Assert-UpdateFailure -ExpectedMessage 'docker 명령 실패' -ExpectedLastCommand $lastCommand

        # 명령 호출 기록에서 up이 포함된 명령만 필터링
        # 구성 검증 또는 이미지 다운로드 실패 이후 컨테이너 갱신 명령의 호출 횟수가 0인지 검증
        Assert-True (
            @(
                $global:ImageUpdateTestState.Commands | Where-Object {
                    $_ -match ' up '
                }
            ).Count -eq 0
        ) "$mode 이후 컨테이너 갱신 발생"

        # 현재 실패 시나리오의 검증 성공 횟수 증가
        $passed++
    }



    # === 테스트 13: Compose 기동 실패 시 기존 성공 버전 보존 및 자동 롤백 미실행 검증 ===

    # Compose 기동 실패 모드(up-failure)로 테스트 환경 초기화
    Reset-Scenario 'up-failure'

    # Compose up 명령에서 오류가 발생하고 기존 성공 버전 기록과 환경변수가 보존되는지 검증
    Assert-UpdateFailure -ExpectedMessage 'docker 명령 실패' -ExpectedLastCommand ' up '

    # 기동 실패 이후 갱신 시도 SHA 기록 파일이 남아 있는지 검증
    Assert-True (Test-Path -LiteralPath $attemptPath) '기동 실패의 시도 SHA 기록 누락'

    # 이전 버전 백업 파일의 전체 내용이 갱신 전 성공 버전 기록과 일치하는지 검증
    Assert-True ([IO.File]::ReadAllText($previousPath) -ceq $oldVersions) '기동 실패의 이전 버전 기록 누락'

    # 명령 호출 기록에서 up이 포함된 명령만 필터링
    # 기동에 실패한 up 호출이 1회뿐인지 확인하여 이전 버전으로 재실행하지 않았는지 검증
    Assert-True (
        @(
            $global:ImageUpdateTestState.Commands | Where-Object {
                $_ -match ' up '
            }
        ).Count -eq 1
    ) '실패 후 자동 롤백 발생'

    # 명령 호출 기록에서 down, --volumes, volume rm 중 하나라도 포함된 명령을 필터링
    # 해당 명령의 호출 횟수가 0인지 확인하여 Compose 종료 및 볼륨 삭제 관련 명령의 미호출 검증
    Assert-True (
        @(
            $global:ImageUpdateTestState.Commands | Where-Object {
                $_ -match ' down |--volumes|volume rm'
            }
        ).Count -eq 0
    ) 'DB 볼륨 삭제 명령 발생'

    $passed++



    # === 테스트 14: 레포별 CI Job 이름 조건 적용 검증 ===

    # 모든 레포의 CI가 한글 Job 이름만 반환하는 테스트 모드(korean-jobs-only)로 초기화
    Reset-Scenario 'korean-jobs-only'

    # Procurement에서 필요한 build-and-test와 publish-image를 찾지 못해 SHA 선택이 실패하는지 검증
    Assert-UpdateFailure -ExpectedMessage 'Skuad-erp-B-Procurement 최근 성공 CI 100건에서 빌드와 이미지 발행 성공 이력을 찾지 못했습니다.'

    # 유효한 SHA를 선택하지 못했으므로 Docker 명령이 호출되지 않았는지 검증
    Assert-True (
        @(
            $global:ImageUpdateTestState.Commands | Where-Object {
                $_ -like 'docker *'
            }
        ).Count -eq 0
    ) '레포별 Job 조건 실패 이후 Docker 호출 발생'

    $passed++



    # === 웹 SHA 지정과 린트 및 빌드 실패 후보 제외 검증 ===

    # 웹 SHA만 직접 지정하면 웹 원격 조회 없이 나머지 서비스 자동 선택
    Reset-Scenario
    & $scriptPath -WebVersion ('D' * 40)
    Assert-True ($global:ImageUpdateTestState.Applied['WEB_VERSION'] -ceq ('d' * 40)) '웹 지정 SHA 적용 실패'
    Assert-True (
        @($global:ImageUpdateTestState.Commands | Where-Object {
            $_ -like 'gh *Skuad-erp-web*'
        }).Count -eq 0
    ) '웹 지정 SHA에서 원격 조회 발생'
    Assert-True ((Get-Content -LiteralPath $versionsPath) -contains ('WEB_VERSION=' + ('d' * 40))) '웹 성공 기록 누락'
    Assert-True (Test-VersionsRestored) '웹 지정 후 환경변수 복원 실패'
    $passed++

    # 목록에 포함된 후보라도 웹 린트 및 빌드 Job이 실패했으면 이전 성공 SHA 선택
    Reset-Scenario 'web-build-failure'
    & $scriptPath
    Assert-True ($global:ImageUpdateTestState.Applied['WEB_VERSION'] -ceq ('b' * 40)) '웹 빌드 실패 후보가 선택됐습니다.'
    Assert-True (
        @($global:ImageUpdateTestState.Commands | Where-Object {
            $_ -like 'gh run view 1 --repo Skuad-erp/Skuad-erp-web*'
        }).Count -eq 1
    ) '이전 웹 성공 실행 조회 누락'
    $passed++

    # 웹 버전도 입력 형식 위반 시 외부 명령 실행 전에 거부
    Reset-Scenario
    Assert-UpdateFailure -ExpectedMessage 'WebVersion' -Parameters @{ WebVersion = 'not-a-sha' }
    Assert-True ($global:ImageUpdateTestState.Commands.Count -eq 0) '잘못된 웹 SHA 입력 후 명령 실행 발생'
    $passed++

    # === 전체 검증 결과 출력 ===

    # 검증에 성공한 전체 테스트 시나리오 수 출력
    # ${passed}로 문자열 내 변수 이름과 뒤에 이어지는 한글 구분
    Write-Host "이미지 갱신 스크립트 ${passed}개 검증 성공"

    # 모든 검증에 성공한 경우 명령 대역에서 사용한 종료 코드를 정상 종료 코드인 0으로 설정
    $global:LASTEXITCODE = 0

} finally {
    # === 테스트 종료 후 환경 복원 및 임시 파일 정리 ===

    # 테스트 성공 여부와 관계없이 전역 테스트 상태 제거 (변수가 없으면 오류 표시 생략)
    Remove-Variable -Name ImageUpdateTestState -Scope Global -ErrorAction SilentlyContinue

    # 테스트용 original- 값을 제거하고 전체 테스트 실행 전에 보관한 실제 터미널 값 복원
    foreach ($variable in $versionVariables) {
        [Environment]::SetEnvironmentVariable($variable, $originalVersions[$variable], 'Process')
    }

    # 삭제 대상인 테스트 디렉터리 경로를 절대 경로로 변환
    $resolvedRoot = [IO.Path]::GetFullPath($testRoot)

    # 시스템 임시 디렉터리 경로를 절대 경로로 변환하여 삭제 대상 경로의 비교 기준으로 사용
    $tempRoot = [IO.Path]::GetFullPath([IO.Path]::GetTempPath())

    # 의도하지 않은 디렉터리 삭제를 방지하기 위해 삭제 대상 경로와 폴더명 검사
    # OrdinalIgnoreCase로 문화권과 대소문자에 관계없이 시스템 임시 경로로 시작하는지 비교
    # 삭제 대상 경로의 마지막 요소(폴더명)가 skuad-images-tests-로 시작하는지 검사
    if (
        $resolvedRoot.StartsWith($tempRoot, [StringComparison]::OrdinalIgnoreCase) -and
        (Split-Path -Leaf $resolvedRoot).StartsWith('skuad-images-tests-')
    ) {
        # 두 조건을 모두 충족하면 테스트 디렉터리와 하위 파일을 재귀적으로 삭제 (숨김 및 읽기 전용 항목 포함)
        Remove-Item -LiteralPath $resolvedRoot -Recurse -Force
    }
}
