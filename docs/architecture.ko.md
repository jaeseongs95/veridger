# 아키텍처

[English](architecture.md) · [가이드 목차](guide.ko.md)

Veridger는 MCP 인터페이스와 관리자 콘솔을 별도 서비스로 실행하고, 두 서비스는 애플리케이션과 데이터베이스 계층을 공유합니다.
MCP 인터페이스는 세션 권한으로 에이전트의 읽기와 쓰기를 확인하고, 관리자 콘솔은 소유자 인증으로 관리 작업을 보호합니다.
애플리케이션은 변경과 행위자·증거를 함께 기록하고, 독립 검토로 최종 판단을 남깁니다.
PostgreSQL에는 장부와 추가 전용 이력이 저장되며, CLI가 스키마와 권한을 적용합니다.

## 모듈

빌드는 Gradle 다중 모듈 프로젝트입니다.

| 모듈 | 내용 |
|---|---|
| `ledger-domain` | 집합체, 값 타입, 상태 규칙, 오류 코드와 도구 이름 목록인 `ToolContract` |
| `ledger-attestation` | 서명한 `_hostAttestation` 토큰(`ala5`), 훅·`ledger-cli`·서버가 비교하는 릴리스 버전(`ProductVersion`), 호스트 키 블록, 인자의 RFC 8785 정규형 JSON digest입니다. 훅과 서버가 함께 쓰며, OAuth 액세스 토큰의 `Ed25519` JWS 서명과 검증도 담습니다(JDK만 사용) |
| `ledger-files` | 소유자 전용 POSIX/ACL 파일·폴더 보호와 `NOFOLLOW_LINKS` 검사입니다. 서버, CLI, 훅이 함께 씁니다(JDK 기본 기능과 Windows 기본 제공 계정 SID 조회용 격리 JNA 경계) |
| `ledger-web` | MCP 서버와 관리 웹이 함께 쓰는 요청 본문 크기 제한 서블릿 필터입니다. 한도를 넘는 본문(길이를 밝히지 않고 청크로 보낸 본문 포함)을 거부하고, 한도 안의 본문은 메모리에서 다시 읽을 수 있게 넘기며 폼 본문의 매개변수도 함께 넘깁니다. 한도 설정의 허용 범위(`RequestBodyLimit`)도 담습니다(Spring Web MVC와 서블릿 API) |
| `ledger-database` | Spring Data JDBC 저장소, 스키마 파일 `V{n}__*.sql`과 그 적용기, 등록된 JDBC 드라이버의 적재기 |
| `ledger-application` | 응용 서비스: 쓰기 관문, 영수증, 이력, 쓰기와 읽기 연산, 세션 권한 부여 |
| `ledger-mcp-server` | Spring Boot MCP 서버(`ledger-mcp-server.jar`) |
| `ledger-admin-web` | 소유자용 Spring Boot 관리 웹(`ledger-admin-web.jar`) |
| `ledger-cli` | 소유자용 명령줄 도구(`ledger-cli.jar`) |
| `ledger-seed` | 새 설치의 시드 번들 읽기 코드. `ledger-cli.jar`가 클래스패스 리소스로 담은 텍스트 파일 두 개에서 기본 이슈 분류와 설치 기본값을 읽고 모든 줄을 검사합니다. `ledger-cli`만 사용합니다 |
| `ledger-hook-client` | 훅의 가벼운 클라이언트(`ledger-client-hook.jar`, `java.base`만 사용), 통신 형식, 상태 폴더, 주소 파일 |
| `ledger-client-hook` | 훅의 상주 프로그램(`ledger-hook-resident.jar`, Spring Boot 애플리케이션) |
| `ledger-migrate-1x` | 1.x 설치를 2.0으로 옮기는 별도의 도구(`ledger-migrate-1x.jar`, 1.x에서 업그레이드 참조). `ledger-domain`, `ledger-database`, `ledger-application`, `ledger-seed`(인스턴스 이름 같은 설치 기본값)를 사용하고, 명령줄 기반과 비밀 저장소를 위해 `ledger-cli`의 클래스(plain jar이며 그 모듈의 라이브러리는 가져오지 않습니다)도 사용하므로 비밀 저장소는 서비스의 것과 같습니다. 다른 모듈은 이 모듈을 사용하지 않습니다 |
| `ledger-test-adapter` | Veridger 테스트 매니페스트 v2와 결과 NDJSON 파일을 쓰는 파일 전용 JUnit 5 / JUnit Platform 테스트 클라이언트 어댑터(`ledger-test-adapter.jar`, Java 25, 런타임 의존성 없음) |
| `ledger-system-test` | 시험 코드만 있는 모듈: 빌드한 jar를 그 컴퓨터의 PostgreSQL에 대해 실행하는, 패키지된 제품의 시스템 시험 |
| `ledger-arch-checks` | 시험 코드만 있는 모듈: 모듈 간 아키텍처, 빌드 스크립트, SQL·트랜잭션 경계 및 의존성 규칙 검증 |

## 도메인 모델

- 프로젝트는 마일스톤과 장부 항목을 관리합니다. 항목 하나는 같은 프로젝트의 여러 마일스톤에 연결할 수 있습니다.
- 명세는 기대 결과를 정하고, 작업은 진행을 추적합니다. 이슈는 관찰과 관련 증거를 기록합니다. 마일스톤은 Go/No-Go 판단에 필요한 출시 기준을 묶습니다.
- 산출물과 첨부는 완료 보고와 검수의 근거가 됩니다. 세션 권한, 작업 영수증, 추가 전용 이력에 권한과 행위자, 변경 내용, 사유를 남깁니다.

## 트랜잭션과 신뢰 경계

상태 변경은 예상 행 버전을 검사합니다. 변경, 이력, 작업 영수증은 한 트랜잭션에서 반영하고, 일괄 요청의 작성 작업도 한꺼번에 반영합니다. 같은 작업 키와 본문으로 재시도하면 필요한 세션 권한을 유지한 경우 저장된 결과를 반환합니다.

에이전트가 읽거나 쓰려면 작성자 증명과 유효한 프로젝트 권한(읽기 도구·리소스·프롬프트에는 `read`, 변경에는 쓰기·검수 권한)이 필요합니다. 훅 세션은 소유자가 등록한 호스트 키로 서명한 호스트 증명으로 PC를 증명하고, OAuth로 연결한 원격 클라이언트는 소유자 승인 뒤 서버가 발급한 액세스 토큰으로 `oauth:` 작성자를 증명하며 호스트 증명을 싣지 않습니다. 증명을 먼저 검사하고, 세션이 무엇을 할 수 있는지는 권한이 정합니다. 프로젝트 권한 없이 호출할 수 있는 도구는 `ledger_whoami`뿐입니다. 독립 검수에서는 검수 세션이 해당 기록에 기여했는지 확인합니다. 관리자 콘솔에는 소유자 인증을 적용합니다. PostgreSQL 스키마는 스키마 소유자가 변경하며 서비스를 실행할 때는 애플리케이션 계정으로 접속합니다. [관리자 가이드](administration.ko.md) · [운영 절차](operations.ko.md)
