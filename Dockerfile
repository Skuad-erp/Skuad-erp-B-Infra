# Java 17로 소스 빌드와 실행 jar 생성
FROM eclipse-temurin:17-jdk AS builder
WORKDIR /app

COPY gradlew build.gradle settings.gradle ./
COPY gradle/wrapper/ gradle/wrapper/
COPY src/main/ src/main/

# 전체 테스트는 로컬과 CI에서 수행하며 이미지는 실행에 필요한 jar만 생성
# bootJar는 일반 jar를 생성하지 않으므로 실행 jar 한 개만 선택
RUN chmod +x gradlew \
    && ./gradlew bootJar --no-daemon \
    && cp build/libs/*.jar /app/app.jar

# 빌드 도구와 소스를 제외한 Java 17 실행 환경
FROM eclipse-temurin:17-jre
WORKDIR /app

# 애플리케이션의 실행 권한을 제한하는 일반 사용자
RUN useradd --create-home --shell /usr/sbin/nologin spring
COPY --from=builder --chown=spring:spring /app/app.jar app.jar
USER spring

# 호스트 포트 공개와 별개인 컨테이너 내부 포트
EXPOSE 8080

ENTRYPOINT ["java", "-jar", "/app/app.jar"]
