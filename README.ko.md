# Veridger

![품질 게이트](docs/badges/quality-gate.svg)
![보안 등급](docs/badges/security.svg)
![신뢰성 등급](docs/badges/reliability.svg)
![유지관리성 등급](docs/badges/maintainability.svg)
![커버리지](docs/badges/coverage.svg)
![중복 줄](docs/badges/duplicated-lines.svg)
![코드 줄 수](docs/badges/lines-of-code.svg)

[English](README.md)

Veridger는 AI 에이전트와 운영자가 함께 쓰는 작업 장부입니다. 에이전트는 MCP로 이슈, 명세, 작업, 출시 기준, 산출물, 아키텍처 결정, 작업을 검증한 방법을 기록합니다. 운영자는 관리자 화면에서 프로젝트와 세션 권한을 관리하고 변경 이력을 확인합니다.

## 관리자 화면

가상 데이터로 구성한 데모 프로젝트입니다.

### 프로젝트 개요

마일스톤별 이슈·명세·작업과 출시 준비 현황을 확인하고, 조치가 필요한 항목으로 바로 이동합니다.

![마일스톤별 진행률과 조치 목록을 보여주는 프로젝트 개요](docs/screenshots/project-overview.png)

### 이슈 상세

증상과 원인, 검증 결과, 산출물, 관찰 사례, 마일스톤과 변경 이력을 한 화면에서 확인합니다.

![검증 결과, 산출물, 관찰 사례와 변경 이력을 보여주는 이슈 상세](docs/screenshots/issue-detail.png)

### 출시 기준

마일스톤마다 Go/No-Go 기준을 살핍니다. 마일스톤의 진행률, 기준별 상태와 연결된 작업을 확인하며, 기준의 충족 여부는 독립 검토자가 판정합니다.

![마일스톤 진행률과 검증 상태를 보여주는 출시 기준](docs/screenshots/release-criteria.png)

### 모바일 화면

관리자 화면은 하단 탭 바·서랍 메뉴·적응형 행 카드·전체 화면 시트를 갖춘 모바일(390px)부터 데스크톱(1440px 이상)까지 뷰포트 크기에 맞춰 동작합니다.

| 프로젝트 개요 (모바일 390px) | 이슈 상세 (모바일 390px) |
| --- | --- |
| ![390px 모바일 화면의 프로젝트 개요](docs/screenshots/project-overview-mobile.png) | ![390px 모바일 화면의 이슈 상세](docs/screenshots/issue-detail-mobile.png) |

## 시작하기

1. [최신 릴리스](https://github.com/jaeseongs95/veridger/releases/latest)를 내려받고 Java 25, PostgreSQL, JDBC 드라이버를 준비합니다. Windows에서는 WinSW 2.12.0도 필요하며, 설치기는 관리자만 바꿀 수 있는 폴더(예: `C:\Program Files` 아래)에 설치한 Java를 실행합니다. 이 저장소의 CI는 PostgreSQL 18에서 검증하며, 제품은 실행 시 최소 버전을 검사하지 않고 그보다 낮은 버전은 시험하지 않았습니다.
2. 운영체제에 맞는 설치기를 실행합니다. [Linux 설치](docs/installation.ko.md#linux-서버) · [Windows 설치](docs/installation.ko.md#windows-개인-pc-또는-서버)
3. 관리자 화면에서 프로젝트를 만들고 에이전트를 `/mcp`에 연결합니다. 클라이언트 훅을 설치하고 `host-key-register`로 PC의 호스트 키를 등록한 뒤 해당 세션에 필요한 권한을 부여합니다. [클라이언트 설정](docs/client-hooks.ko.md)
4. 1.x에서 오셨나요? [마이그레이션 가이드](docs/migration.ko.md)를 따릅니다. `import-1x`는 옛 1.x 스키마를 그대로 두며, 2.0을 받아들인 뒤 `retire-1x`로 제거합니다. 되돌릴 수 없으므로 먼저 1.x 데이터베이스를 `pg_dump`로 백업하고 그 복원을 시험합니다. `import-1x`는 한 번만 실행하며, 다시 가져오려면 `migrate`와 `setup`만 마친 스키마에서 시작합니다(마이그레이션 가이드의 "다시 가져오기").
5. 16.x에서 올리시나요? 17.x는 16.1.0(스키마 버전 `V55`)에서 바로 업그레이드합니다. 16.0.x 이하 설치는 먼저 16.1.0을 설치하고 그 `migrate`를 한 번 실행합니다. `V56`은 되돌릴 수 없는 테스트케이스 기본 키 재채번을 수행하므로 이주 전에 데이터베이스를 백업합니다. 클라이언트(훅과 `ledger-cli`)는 서버와 주 버전이 같아야 합니다. [호환성과 지원](docs/compatibility.ko.md)을 참조합니다.

## 문서

- [사용자 가이드](docs/user-guide.ko.md) · [관리자 가이드](docs/administration.ko.md) · [에이전트 연동](docs/client-hooks.ko.md)
- [실전 활용 가이드](docs/workflows.ko.md) · [MCP 레퍼런스](docs/mcp.ko.md) · [아키텍처](docs/architecture.ko.md)
- [운영 및 장애 대응](docs/operations.ko.md) · [호환성과 지원](docs/compatibility.ko.md) · [문서 목차](docs/guide.ko.md#목차) · [릴리스 노트](docs/release-notes/)

## 라이선스

[AGPL-3.0-or-later](LICENSE) · [추가 조건](ADDITIONAL-TERMS.ko.md) · [서드파티 고지](THIRD_PARTY_NOTICES.md) · [보안 정책](SECURITY.ko.md) · [기여 정책](CONTRIBUTING.ko.md)

저작권자를 통해 별도의 상용 라이선스를 문의할 수 있습니다([추가 조건](ADDITIONAL-TERMS.ko.md#상용-라이선스)). 외부 Pull Request는 수령하지 않습니다([기여 정책](CONTRIBUTING.ko.md)).
