# SKUad ERP Infra

Skuad ERP의 Gateway와 통합 실행 환경

## 실행 준비

- Docker Desktop 또는 Docker Engine (Linux 컨테이너 실행 환경)
- 명령 실행 위치: 이 레포의 최상위 폴더
- 이미지 자동 갱신: PowerShell 5.1 이상, GitHub CLI(`gh`)

## GHCR 이미지 조회 인증

| 항목 | 조건 |
| --- | --- |
| GitHub 계정 | 실행할 서비스의 GHCR 패키지 읽기 권한 보유 |
| 인증 토큰 | `read:packages` 권한의 Personal access token (classic) |

`YOUR_GITHUB_USERNAME`을 본인 GitHub 아이디로 교체 후 실행, Password 입력란에 토큰 입력

```shell
docker login ghcr.io --username YOUR_GITHUB_USERNAME
```

## Compose 실행

### 환경설정

`.env.example`을 `.env`로 복사 후 아래 값 설정

| 환경변수 | 내용 |
| --- | --- |
| `GATEWAY_PORT` | 로컬 PC의 Gateway 접속 포트, 기본 `18080` |
| `CORS_ALLOWED_ORIGINS` | 교차 출처 호출을 허용할 웹 Origin 목록, 빈 값이면 Gateway CORS 미적용 |
| `{서비스}_DB_NAME` | 서비스별 DB 이름, `skuad_user`, `skuad_item`, `skuad_inventory`, `skuad_procurement`, `skuad_sales` |
| `{서비스}_DB_USERNAME` | 서비스별 Compose 전용 DB 계정 (`USER_AUTH`, `ITEM`, `INVENTORY`, `PROCUREMENT`, `SALES`) |
| `{서비스}_DB_PASSWORD` | 서비스별 Compose 전용 DB 비밀번호 |
| `SEED_USER_ENABLED` | 초기 사용자 계정 자동 생성 여부, 기본 `true` |
| `SEED_USER_PASSWORD` | 신규 초기 계정의 공통 비밀번호, 조건은 `.env.example` 참고 |
| `INVENTORY_SEED_DEMOENABLED` | Inventory 시연 재고와 초기 이동 이력 적재 여부, Compose 기본값 `false` |
| `PROCUREMENT_PROFILES`, `SALES_PROFILES` | Procurement와 Sales 실행 프로파일, Compose 기본값 `postgres,service-auth`. `dev`를 추가하면 시연 구매 주문과 지점 발주 적재 |
| `AUTH_ISSUER_URI` | JWT 발급자 (iss), 토큰 발급과 검증 서비스에 같은 값 적용, Compose 기본값 `http://user-auth:8080` |
| `AUTH_JWKS_URI` | 사용자 Access 토큰 검증에 사용할 공개키 조회 주소, Compose 기본값 `http://user-auth:8080/oauth2/jwks` |
| `AUTH_TOKEN_URI` | 내부 API 호출에 사용할 백엔드 서비스 토큰 발급 주소, Compose 기본값 `http://user-auth:8080/internal/oauth2/token` |
| `AUTH_PRIVATE_KEY` | User/Auth의 JWT 서명용 RSA 개인키, 준비 방법은 [User/Auth README](https://github.com/Skuad-erp/Skuad-erp-B-User-auth#실행-준비) 참고 |
| `*_CLIENT_SECRET` | 서비스 토큰을 요청한 호출 서비스를 인증하는 데 사용할 비밀값 5개, 모두 필수 |

- 초기 사용자: ADMIN 포함 8명, 재실행 시 기존 계정 유지와 누락 계정만 생성
- DB 계정과 비밀번호: 빈 DB의 최초 초기화 시 적용, 기존 DB는 `.env` 변경만으로 변경되지 않음
- 시연 데이터: 시연용 DB 볼륨을 재사용할 때는 기존 시드 설정과 프로파일 유지
- 시연 데이터 없이 검증할 때는 별도 Compose 프로젝트(`-p`)와 Gateway 포트(`GATEWAY_PORT`) 사용
- 기존 `.env` 사용 시: `.env.example`에 추가된 서비스별 DB와 시연 데이터 항목 추가
- 연결: 기본 Compose에서 Gateway만 `127.0.0.1`에 공개. 백엔드 서비스와 DB는 Compose 내부 네트워크 사용. 개발용 User/Auth 접속은 IDE 절 참고
- 기존 Access 토큰 검증을 위해 재기동과 이미지 갱신 시 동일한 개인키 유지
- client 비밀값: 각 호출 서비스와 User/Auth에 같은 값 설정 (로컬 개발용, 공통 EC2 등 다른 환경에서는 값 분리)

### 스크립트로 실행

- 실행 순서: 이미지 SHA 선택 → Compose 구성 검증 → 이미지 다운로드 → 컨테이너 갱신과 헬스 체크
- 최초 실행과 이후 갱신에 같은 스크립트 사용, 정상 기동 확인은 최대 180초 대기
- `.env` 유지, 성공한 이미지 SHA는 `.env.images`에 자동 기록

#### 최신 이미지로 실행

서비스별 main의 빌드, 테스트 및 이미지 발행까지 성공한 최신 SHA 자동 선택

GitHub CI 조회용 최초 인증 (Docker 로그인과 별도)

```shell
gh auth login
```

```powershell
.\scripts\update-images.ps1
```

#### 특정 이미지 버전으로 실행

`GATEWAY_SHA`, `USER_AUTH_SHA`를 실행할 이미지의 40자리 커밋 SHA로 교체

```powershell
.\scripts\update-images.ps1 -GatewayVersion GATEWAY_SHA -UserAuthVersion USER_AUTH_SHA
```

- 지정할 수 있는 매개변수: `-GatewayVersion`, `-UserAuthVersion`, `-ItemVersion`, `-InventoryVersion`, `-ProcurementVersion`, `-SalesVersion`
- 지정한 SHA를 우선 사용하고, 지정하지 않은 서비스만 최신 발행 성공 SHA 조회

### Compose 직접 실행

- `.env.images`가 없으면 `.env.images.example`을 복사하고 서비스별 이미지 SHA 입력
- 현재 터미널의 환경변수가 파일보다 우선 적용되므로 실행 전 확인

```shell
docker compose --env-file .env --env-file .env.images up -d --wait --wait-timeout 180
```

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

- 발급자 설정은 Access 토큰의 `iss`와 같은 값 유지
- client ID와 허용 scope는 [User/Auth의 서비스 인증 가이드](https://github.com/Skuad-erp/Skuad-erp-B-User-auth/blob/main/docs/service-auth-guide.md) 참고
- 개발용 구성에서만 User/Auth 포트를 열며 해당 PC에서만 접근 가능, DB는 Compose 내부 네트워크 사용
- `update-images.ps1`로 이미지 갱신 후 개발용 접근이 필요하면 위 실행 명령 다시 실행

### 상태 확인과 종료

```shell
docker compose --env-file .env --env-file .env.images ps
docker compose --env-file .env --env-file .env.images logs --tail 100 user-auth
```

- 기동 확인: [Gateway 헬스 체크](http://localhost:18080/actuator/health)의 HTTP 200과 `status: "UP"`
- `GATEWAY_PORT` 변경 시 접속 주소의 포트도 변경

일반 종료: 컨테이너와 네트워크 제거, DB 볼륨과 데이터 유지

```shell
docker compose --env-file .env --env-file .env.images down
```

데이터 초기화: **DB 볼륨과 저장 데이터 삭제**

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

원인 수정 후 갱신 명령 재실행. 이전 버전 복구는 DB 스키마와 이전 이미지의 호환성 확인 후 위의 특정 SHA 지정 명령 사용

## Gateway 단독 실행

- `ISSUER_URI`는 User/Auth의 발급자 설정값, `JWKS_URI`는 Gateway 컨테이너에서 접근할 수 있는 공개키 조회 주소로 교체
- `USER_AUTH_URI`는 Gateway 컨테이너에서 접근할 수 있는 User/Auth 주소로 교체. Gateway는 이 주소로 로그인 세션 확인 API 호출
- `TOKEN_URI`는 User/Auth의 `/internal/oauth2/token` 주소로 교체. Gateway는 이 주소에서 세션 확인에 사용할 서비스 토큰 요청
- `GATEWAY_CLIENT_SECRET`은 User/Auth에 설정한 Gateway client 비밀값으로 교체, `GATEWAY_CLIENT_ID`는 `gateway` 고정

### 로컬 이미지 빌드와 실행

```shell
docker build -t skuad-gateway:local .
docker run --rm -p 127.0.0.1:18080:8080 -e AUTH_ISSUER_URI=ISSUER_URI -e AUTH_JWKS_URI=JWKS_URI -e USER_AUTH_URI=USER_AUTH_URI -e AUTH_TOKEN_URI=TOKEN_URI -e GATEWAY_CLIENT_ID=gateway -e GATEWAY_CLIENT_SECRET=GATEWAY_CLIENT_SECRET skuad-gateway:local
```

### GHCR 이미지 실행

- `MAIN_COMMIT_SHA`: **main의 GHCR 발행 작업이 성공한 40자리 커밋 SHA**로 교체

```shell
docker run --rm -p 127.0.0.1:18080:8080 -e AUTH_ISSUER_URI=ISSUER_URI -e AUTH_JWKS_URI=JWKS_URI -e USER_AUTH_URI=USER_AUTH_URI -e AUTH_TOKEN_URI=TOKEN_URI -e GATEWAY_CLIENT_ID=gateway -e GATEWAY_CLIENT_SECRET=GATEWAY_CLIENT_SECRET ghcr.io/skuad-erp/gateway:MAIN_COMMIT_SHA
```

- 실행 전 같은 호스트 포트의 Compose Gateway 또는 단독 컨테이너 종료 필요
- 포트 연결: 로컬 PC의 `18080` → 컨테이너 내부의 `8080`, 충돌 시 호스트 포트만 변경
- 이미지가 로컬에 없으면 실행 시 자동 다운로드
- 종료: `Ctrl+C`, 종료 후 컨테이너 자동 제거

## CI와 이미지 발행

| 실행 조건 | 처리 |
| --- | --- |
| `main` 대상 PR | 이미지 갱신 스크립트 검증과 Gradle 빌드 및 테스트 성공 후 이미지 빌드 검증, 발행 없음 |
| `main` push | 이미지 갱신 스크립트 검증과 Gradle 빌드 및 테스트 성공 후 SHA 이미지의 GHCR 발행 |

## 로컬 빌드와 테스트

실행 환경: JDK 17, PowerShell

```powershell
.\scripts\update-images.Tests.ps1
.\gradlew.bat build --no-daemon
```

스크립트 검증에는 실제 GitHub 조회와 Docker 실행 불필요
