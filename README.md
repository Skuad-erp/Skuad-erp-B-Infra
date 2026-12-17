# SKUad ERP Infra

Skuad ERP의 로컬 개발 및 통합 검증용 실행 환경

Gateway, 백엔드 서비스(User/Auth, Item, Inventory, Procurement, Sales), 서비스별 PostgreSQL 17 DB와 웹 구성

## 실행 준비

- 실행 환경: Docker Desktop 또는 Docker Engine (Linux 컨테이너)
- 필요 도구: PowerShell 5.1 이상 (이미지 갱신 스크립트), GitHub CLI `gh` (SHA 자동 조회)
- macOS: PowerShell 스크립트 실행 시 PowerShell 7(`pwsh`) 필요
- 명령 실행 위치: 레포 최상위 폴더

GHCR 인증: 실행할 패키지의 읽기 권한과 `read:packages` 권한의 Personal access token (classic) 준비

`YOUR_GITHUB_USERNAME`을 본인의 GitHub 사용자명으로 교체. 실행 후 `Password` 입력란에 준비한 토큰 입력

```shell
docker login ghcr.io --username YOUR_GITHUB_USERNAME
```

## 환경설정

`.env.example`을 참고해 `.env` 작성. 기존 파일이 있으면 추가된 설정만 반영

**접속 포트**

| 환경변수 | 내용 |
| --- | --- |
| `GATEWAY_PORT` | 로컬 PC의 Gateway 접속 포트, 기본 `18080` |
| `WEB_PORT` | 로컬 PC의 웹 접속 포트, 기본 `18000`. 변경 시 `adb reverse`의 PC 쪽 포트도 같은 값으로 변경 |
| `CORS_ALLOWED_ORIGINS` | 기본 구성에서는 빈 값 유지. 다른 출처의 웹 개발 서버에서 호출할 때 허용할 Origin 목록 설정 |

**DB와 인증**

| 환경변수 | 내용                                                                                                                 |
| --- |--------------------------------------------------------------------------------------------------------------------|
| `{서비스}_DB_NAME` | 서비스별 DB 이름, `skuad_user`, `skuad_item`, `skuad_inventory`, `skuad_procurement`, `skuad_sales`                      |
| `{서비스}_DB_USERNAME` | 서비스별 Compose 전용 DB 계정 (`USER_AUTH`, `ITEM`, `INVENTORY`, `PROCUREMENT`, `SALES`)                                   |
| `{서비스}_DB_PASSWORD` | 서비스별 Compose 전용 DB 비밀번호                                                                                            |
| `AUTH_ISSUER_URI` | JWT 발급자 (iss), 토큰 발급과 검증 서비스에 같은 값 적용 (Compose 기본값 `http://user-auth:8080`)                                        |
| `AUTH_JWKS_URI` | 사용자 Access 토큰 검증에 사용할 공개키 조회 주소 (Compose 기본값 `http://user-auth:8080/oauth2/jwks`)                                  |
| `AUTH_TOKEN_URI` | 내부 API 호출에 사용할 백엔드 서비스 토큰 발급 주소 (Compose 기본값 `http://user-auth:8080/internal/oauth2/token`)                        |
| `AUTH_PRIVATE_KEY` | User/Auth의 JWT 서명용 RSA 개인키, 준비 방법은 [User/Auth README](https://github.com/Skuad-erp/Skuad-erp-B-User-auth#실행-준비) 참고 |
| `*_CLIENT_SECRET` | 서비스 토큰을 요청한 호출 서비스를 인증하는 데 사용할 비밀값 5개, 모두 필수                                                                       |

- DB 초기화: DB 계정과 비밀번호는 빈 DB를 처음 초기화할 때만 적용
- 서명 키: 재기동과 이미지 갱신 시 기존 Access 토큰 검증에 사용하는 개인키 유지
- client 비밀값: 각 호출 서비스와 User/Auth에 같은 값 설정 (로컬과 공통 EC2 등 환경별로 분리)

**초기 계정과 시연 데이터**

| 환경변수 | 내용 |
| --- | --- |
| `SEED_USER_ENABLED` | 초기 사용자 계정 자동 생성 여부, 기본 `true` |
| `SEED_USER_PASSWORD` | 신규 초기 계정의 공통 비밀번호, 조건은 `.env.example` 참고 |
| `INVENTORY_SEED_DEMOENABLED` | Inventory 시연 재고와 초기 이동 이력 적재 여부, Compose 기본값 `false` |
| `PROCUREMENT_PROFILES`, `SALES_PROFILES` | Procurement와 Sales 실행 프로파일, Compose 기본값 `postgres,service-auth`. `dev`를 추가하면 시연 구매 주문과 지점 발주 적재 |

- 초기 사용자: ADMIN 포함 8명 (재실행 시 기존 계정 유지, 누락 계정만 생성)
- 시연 데이터: `.env.example`은 시연 재고, 구매 주문과 지점 발주를 적재하는 값으로 제공. 기존 DB 볼륨을 사용할 때는 시드 설정과 프로파일 유지
- 시연 데이터 제외: 빈 DB의 별도 프로젝트(`-p`)와 별도 웹 및 Gateway 포트 사용. `INVENTORY_SEED_DEMOENABLED=false`, `PROCUREMENT_PROFILES=postgres,service-auth`, `SALES_PROFILES=postgres,service-auth`로 설정

## 실행과 상태 확인

실행 시 `-p` 또는 개발용 `-f`를 지정했다면 상태 확인과 종료에도 같은 프로젝트와 파일 지정

### 스크립트로 실행

최초 실행과 이미지 갱신에 같은 스크립트 사용. 서비스별 main push의 필수 검사와 이미지 발행이 성공한 최신 SHA를 선택하고, 다운로드 후 정상 기동을 최대 180초 대기

`.env`는 유지하고 성공한 SHA는 `.env.images`에 기록

GitHub 인증: CI 조회용 최초 인증 (Docker 로그인과 별도)

```shell
gh auth login
```

**Windows PowerShell**
```powershell
.\scripts\update-images.ps1
```

**macOS**
```shell
pwsh -File ./scripts/update-images.ps1
```

**특정 SHA 지정**

- `GATEWAY_SHA`: 실행할 Gateway 이미지의 40자리 커밋 SHA로 교체
- `USER_AUTH_SHA`: 실행할 User/Auth 이미지의 40자리 커밋 SHA로 교체

**Windows PowerShell**
```powershell
.\scripts\update-images.ps1 -GatewayVersion GATEWAY_SHA -UserAuthVersion USER_AUTH_SHA
```

**macOS**
```shell
pwsh -File ./scripts/update-images.ps1 -GatewayVersion GATEWAY_SHA -UserAuthVersion USER_AUTH_SHA
```

- 지정할 수 있는 매개변수: `-GatewayVersion`, `-UserAuthVersion`, `-ItemVersion`, `-InventoryVersion`, `-ProcurementVersion`, `-SalesVersion`, `-WebVersion`
- 선택 기준: 지정한 SHA를 우선 사용하고, 지정하지 않은 서비스만 최신 발행 성공 SHA 조회

### Compose 직접 실행

- 이미지 버전: `.env.images.example`을 참고해 `.env.images`에 서비스별 40자리 이미지 SHA 설정 (갱신 스크립트가 생성한 파일이 있으면 그대로 사용)
- 적용 우선순위: 같은 이름의 터미널 환경변수가 파일의 값보다 우선

```shell
docker compose --env-file .env --env-file .env.images config --quiet
docker compose --env-file .env --env-file .env.images up -d --wait --wait-timeout 180
```

### 상태 확인

```shell
docker compose --env-file .env --env-file .env.images ps
docker compose --env-file .env --env-file .env.images logs --tail 100 user-auth
```

전체 12개 컨테이너의 healthy 상태 확인. 웹과 Gateway의 헬스 체크 주소는 아래 접속 안내 참고

## 접속 방법

### 웹 접속

| 대상 | 기본 주소                                                                                                            |
| --- |------------------------------------------------------------------------------------------------------------------|
| 웹 | [http://localhost:18000](http://localhost:18000)                                                                 |
| 웹 헬스 체크 | [http://localhost:18000/healthz](http://localhost:18000/healthz)                                                 |
| Gateway 헬스 체크 | [http://localhost:18080/actuator/health](http://localhost:18080/actuator/health) (정상 시 HTTP 200, `status: "UP"`) |

- 접근 범위: 기본 구성에서는 웹과 Gateway만 `127.0.0.1`에 공개하며, 백엔드 서비스와 DB는 내부 네트워크 사용
- 포트 변경: `WEB_PORT`, `GATEWAY_PORT` 변경 시 해당 접속 주소의 포트도 변경
- API 요청: nginx가 `/api/` 요청을 Gateway로 전달 (브라우저는 같은 출처로 호출)
- 로컬 웹 인증: Refresh 토큰 쿠키의 Secure 조건을 고려해 `http://localhost:{WEB_PORT}` 기준 사용. `{WEB_PORT}`는 `.env`의 `WEB_PORT` 값으로 교체 (기본 `18000`). 외부 접속과 HTTPS는 별도 배포 환경에서 설정
- 시연 발주 조회: 목록이 비어 있으면 조회 기간에 시연 데이터 날짜가 포함되는지 확인 (기간 시작일 예: 2026-04-01)

### 앱 접속

앱 debug 기본 주소는 `http://localhost:3001/` 유지. 기본 주소에 `/api`를 추가하지 않음

1. 에뮬레이터를 실행하거나 USB 디버깅 또는 Android Studio의 무선 디버깅으로 실기기 연결
2. `adb devices`에서 대상 기기가 `device` 상태인지 확인
3. 기기의 3001 포트를 PC의 웹 포트로 연결

```shell
adb devices
adb reverse tcp:3001 tcp:18000
adb reverse --list
```

- 포트 변경: `tcp:18000`의 `18000`을 `.env`의 `WEB_PORT` 값으로 교체 (앱의 기기 포트 `3001`은 유지)
- 여러 기기 연결: `adb -s DEVICE_SERIAL reverse tcp:3001 tcp:18000`으로 대상 지정. `DEVICE_SERIAL`은 `adb devices`에 표시된 대상 기기의 식별자로 교체
- 연결 복구: 재연결 또는 ADB 재시작 후 `adb reverse --list`로 확인하고 필요하면 다시 설정

### IDE 개발용 User/Auth 접근

IDE에서 User/Auth 접속 시 기본 Compose 파일에 개발용 설정 함께 적용

```shell
docker compose --env-file .env --env-file .env.images -f compose.yaml -f compose.dev.yaml up -d --wait --wait-timeout 180
```

| 항목 | IDE 설정값 |
| --- | --- |
| User/Auth 기본 주소 | `http://127.0.0.1:18081` |
| `AUTH_ISSUER_URI` | `http://user-auth:8080` |
| `AUTH_JWKS_URI` | `http://127.0.0.1:18081/oauth2/jwks` |
| `AUTH_TOKEN_URI` | `http://127.0.0.1:18081/internal/oauth2/token` |
| `{서비스}_CLIENT_SECRET` | Infra `.env`의 해당 서비스 값과 동일 |

- 발급자: Access 토큰의 `iss`와 같은 값 유지
- 서비스 인증: client ID와 허용 scope는 [User/Auth의 서비스 인증 가이드](https://github.com/Skuad-erp/Skuad-erp-B-User-auth/blob/main/docs/service-auth-guide.md) 참고
- 접근 범위: 개발용 구성에서만 User/Auth 포트를 열며 해당 PC에서만 접근 가능 (DB는 Compose 내부 네트워크 사용)
- 이미지 갱신 후: 개발용 접근이 필요하면 위 실행 명령 다시 실행

## 종료와 문제 확인

일반 종료: 컨테이너와 네트워크 제거, DB 볼륨과 데이터 유지

```shell
docker compose --env-file .env --env-file .env.images down
```

데이터 초기화: **DB 볼륨과 저장 데이터 삭제**. 데이터를 비워도 되는 별도 검증 환경에서만 실행

```shell
docker compose --env-file .env --env-file .env.images down --volumes
```

### 갱신 실패 확인

| 기록 파일 | 내용 |
| --- | --- |
| `.env.images` | 마지막으로 정상 기동한 SHA |
| `.env.images.previous` | 컨테이너 갱신 직전에 백업한 기존 `.env.images` (기존 파일이 있을 때만 생성) |
| `.env.images.attempt` | 진행 중이거나 실패한 갱신의 시도 SHA |

- 조회, 구성 검증과 이미지 다운로드 실패: 컨테이너 갱신 중단
- 갱신 후 기동 실패: 일부 컨테이너가 변경됐을 수 있으며 자동 롤백 없이 DB 볼륨 유지
- 실패 상태 확인: 아래 명령 사용 (`.env.images.attempt`가 생성된 경우)

```shell
docker compose --env-file .env --env-file .env.images.attempt ps -a
docker compose --env-file .env --env-file .env.images.attempt logs --tail 100
```

원인 수정 후 갱신 명령 재실행. 이전 버전으로 복구하려면 아래 구성에 맞는 절차 사용

**현재 Compose 구성에서 이미지 복구**

DB 스키마와 복구할 이미지의 호환성 확인 후, 정상 조합의 SHA를 아래 7개 매개변수에 모두 지정 (생략한 서비스는 최신 SHA 자동 선택)

교체값: `GATEWAY_SHA`, `USER_AUTH_SHA`, `ITEM_SHA`, `INVENTORY_SHA`, `PROCUREMENT_SHA`, `SALES_SHA`, `WEB_SHA`를 `.env.images`의 해당 서비스 SHA로 교체

원하는 정상 조합이 기록돼 있지 않다면 별도로 보관한 정상 SHA 사용

**Windows PowerShell**
```powershell
.\scripts\update-images.ps1 `
  -GatewayVersion GATEWAY_SHA `
  -UserAuthVersion USER_AUTH_SHA `
  -ItemVersion ITEM_SHA `
  -InventoryVersion INVENTORY_SHA `
  -ProcurementVersion PROCUREMENT_SHA `
  -SalesVersion SALES_SHA `
  -WebVersion WEB_SHA
```

**macOS**
```shell
pwsh -File ./scripts/update-images.ps1 \
  -GatewayVersion GATEWAY_SHA \
  -UserAuthVersion USER_AUTH_SHA \
  -ItemVersion ITEM_SHA \
  -InventoryVersion INVENTORY_SHA \
  -ProcurementVersion PROCUREMENT_SHA \
  -SalesVersion SALES_SHA \
  -WebVersion WEB_SHA
```

**서비스 구성이 다른 이전 Infra 버전으로 복구**

1. 버전 전환: 같은 폴더에서 복구할 커밋으로 전환
2. 환경설정: 해당 버전 README에 따라 필수 환경변수 준비, DB 스키마와 복구할 이미지의 호환성 확인
3. 프로젝트 이름: 최초 실행 시 `-p`를 사용했다면 아래 명령으로 설정. `PROJECT_NAME`은 당시 `-p`에 지정한 프로젝트 이름으로 교체

   **Windows PowerShell**
   ```powershell
   $env:COMPOSE_PROJECT_NAME = 'PROJECT_NAME'
   ```

   **macOS**
   ```shell
   export COMPOSE_PROJECT_NAME=PROJECT_NAME
   ```

4. 이미지 복구: 해당 버전의 갱신 스크립트에 모든 서비스의 복구 대상 SHA를 지정해 실행
5. 컨테이너 정리: 복구 성공 후 아래 순서로 실행 (해당 Compose에 없는 컨테이너 제거)

이미지 버전 변수 해제: 터미널에 아래 `*_VERSION` 변수가 설정돼 있다면 `.env.images`보다 우선 적용되므로 정리 전에 해제 (`COMPOSE_PROJECT_NAME`은 유지)

**Windows PowerShell**

```powershell
Remove-Item Env:GATEWAY_VERSION, Env:USER_AUTH_VERSION, Env:ITEM_VERSION, `
  Env:INVENTORY_VERSION, Env:PROCUREMENT_VERSION, Env:SALES_VERSION, `
  Env:WEB_VERSION -ErrorAction SilentlyContinue
```

**macOS**

```shell
unset GATEWAY_VERSION USER_AUTH_VERSION ITEM_VERSION \
  INVENTORY_VERSION PROCUREMENT_VERSION SALES_VERSION WEB_VERSION
```

같은 터미널에서 정리 명령 실행. 개발용 `-f`를 사용했다면 해당 버전의 같은 파일 조합 적용

```shell
docker compose --env-file .env --env-file .env.images up -d --remove-orphans
```

## Gateway 개발과 검증

### 단독 실행

아래 `docker run` 명령의 마지막 `IMAGE`를 다음 이미지 이름 중 하나로 교체

- 로컬 빌드: `skuad-gateway:local`
- GHCR: `ghcr.io/skuad-erp/gateway:MAIN_COMMIT_SHA`. `MAIN_COMMIT_SHA`는 main의 GHCR 발행이 성공한 40자리 SHA로 교체

로컬 이미지를 사용할 때 먼저 빌드

```shell
docker build -t skuad-gateway:local .
```

아래 명령의 `=` 오른쪽 자리표시자를 다음 값으로 교체. `=` 왼쪽 환경변수 이름은 유지

| 교체할 문자열 (`=` 오른쪽) | 넣을 값 |
| --- | --- |
| `ISSUER_URI` | User/Auth의 발급자 설정값 |
| `JWKS_URI` | Gateway에서 접근할 수 있는 User/Auth 공개키 조회 주소 |
| `USER_AUTH_URI` | Gateway에서 접근할 수 있는 User/Auth 기본 주소 (로그인 세션 확인에 사용) |
| `TOKEN_URI` | Gateway에서 접근할 수 있는 User/Auth의 `/internal/oauth2/token` 주소 |
| `GATEWAY_CLIENT_SECRET` | User/Auth에 설정한 Gateway client 비밀값 |

**Windows PowerShell**
```powershell
docker run --rm -p 127.0.0.1:18080:8080 `
  -e AUTH_ISSUER_URI=ISSUER_URI `
  -e AUTH_JWKS_URI=JWKS_URI `
  -e USER_AUTH_URI=USER_AUTH_URI `
  -e AUTH_TOKEN_URI=TOKEN_URI `
  -e GATEWAY_CLIENT_ID=gateway `
  -e GATEWAY_CLIENT_SECRET=GATEWAY_CLIENT_SECRET `
  IMAGE
```

**macOS**
```shell
docker run --rm -p 127.0.0.1:18080:8080 \
  -e AUTH_ISSUER_URI=ISSUER_URI \
  -e AUTH_JWKS_URI=JWKS_URI \
  -e USER_AUTH_URI=USER_AUTH_URI \
  -e AUTH_TOKEN_URI=TOKEN_URI \
  -e GATEWAY_CLIENT_ID=gateway \
  -e GATEWAY_CLIENT_SECRET=GATEWAY_CLIENT_SECRET \
  IMAGE
```

같은 호스트 포트를 사용하는 Compose Gateway가 있으면 먼저 종료하거나 호스트 포트 `18080`을 변경. `Ctrl+C`로 종료하면 컨테이너 자동 제거

### 로컬 빌드와 테스트

실행 환경: JDK 17, PowerShell

**Windows PowerShell**
```powershell
.\scripts\update-images.Tests.ps1
.\gradlew.bat build --no-daemon
```

**macOS**
```shell
pwsh -File ./scripts/update-images.Tests.ps1
./gradlew build --no-daemon
```

스크립트 검증에는 실제 GitHub 조회와 Docker 실행 불필요

### CI와 이미지 발행

| 실행 조건 | 처리 |
| --- | --- |
| `main` 대상 PR | 이미지 갱신 스크립트 검증과 Gradle 빌드 및 테스트 성공 후 이미지 빌드 검증, 발행 없음 |
| `main` push | 이미지 갱신 스크립트 검증과 Gradle 빌드 및 테스트 성공 후 SHA 이미지의 GHCR 발행 |
