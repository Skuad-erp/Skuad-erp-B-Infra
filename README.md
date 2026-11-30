# SKUad ERP Infra

Gateway Docker 실행 환경과 이미지 빌드, GHCR 업로드 구성

## 실행 준비

- Docker Desktop의 Linux 컨테이너 환경 또는 Docker Engine
- 명령 실행 위치: 이 레포의 최상위 폴더

## 로컬 이미지 빌드와 실행

```shell
docker build -t skuad-gateway:local .
docker run --rm -p 127.0.0.1:18080:8080 skuad-gateway:local
```

- 포트 연결: 로컬 PC의 `18080` → 컨테이너 내부의 `8080`
- 포트 충돌 시 호스트 포트 `18080`만 변경, 컨테이너 내부 포트 `8080` 유지

기동 확인: 브라우저에서 [헬스 체크](http://localhost:18080/actuator/health) 접속 후 HTTP 200과 응답의 `status: "UP"` 확인

- 로그 확인: 실행 터미널
- 종료: `Ctrl+C`, 종료 후 컨테이너 자동 제거

## CI와 이미지 업로드

| 실행 조건 | 처리 |
| --- | --- |
| `main` 대상 PR | Gradle 빌드와 테스트 성공 후 Docker 이미지 빌드 검증, 업로드 없음 |
| `main` push | Gradle 빌드와 테스트 성공 후 커밋 SHA 태그의 이미지를 GHCR에 업로드 |

- 이미지 주소: `ghcr.io/skuad-erp/gateway:{40자리 커밋 SHA}`
- 실행 제어: 같은 PR의 이전 CI 취소, `main` push마다 독립 실행
- 업로드 인증: `GITHUB_TOKEN` 사용, 업로드 작업에만 `packages: write` 부여
- 결과 확인: 레포의 Actions 탭

## GHCR 이미지 내려받기와 실행

### 비공개 이미지 조회 인증

| 항목 | 조건 |
| --- | --- |
| GitHub 계정 | 해당 패키지의 읽기 권한 보유 |
| 인증 토큰 | `read:packages` 권한의 Personal access token (classic) |

`YOUR_GITHUB_USERNAME`을 본인 GitHub 아이디로 교체 후 실행, Password 입력란에 토큰 입력

```shell
docker login ghcr.io --username YOUR_GITHUB_USERNAME
```

인증 기준: [GitHub Container registry 공식 문서](https://docs.github.com/en/packages/working-with-a-github-packages-registry/working-with-the-container-registry#authenticating-with-a-personal-access-token-classic)

### SHA 이미지 실행

- `MAIN_COMMIT_SHA`: **main의 GHCR 업로드 작업이 성공한 40자리 커밋 SHA**로 교체
- 로컬 예시 실행 중이면 `Ctrl+C`로 종료 후 실행

```shell
docker run --rm -p 127.0.0.1:18080:8080 ghcr.io/skuad-erp/gateway:MAIN_COMMIT_SHA
```

기동 확인: [헬스 체크](http://localhost:18080/actuator/health)의 HTTP 200과 응답의 `status: "UP"` 확인

- 로컬에 이미지가 없으면 실행 시 자동 내려받기
- 로그 확인: 실행 터미널
- 종료: `Ctrl+C`, 종료 후 컨테이너 자동 제거

## 로컬 빌드와 테스트

실행 환경: JDK 17, PowerShell

```powershell
./gradlew.bat build --no-daemon
```

