# 기여 정책 (Contributing)

[English](CONTRIBUTING.md) | **한국어**

## 외부 코드 기여 미수령

`veridger`는 단독 저작권(`Copyright (C) 2026 Jaeseong Song`) 하에 개발·유지됩니다. 이 저작권 구조는 공개 저장소를 `AGPL-3.0-or-later`로 계속 제공하는 동시에, 저작권자가 별도의 상용 라이선스를 제공할 수 있는 권리를 유지하기 위한 것입니다([ADDITIONAL-TERMS.ko.md](ADDITIONAL-TERMS.ko.md#상용-라이선스) 참조).

이에 따라 **외부 Pull Request 및 제3자 코드 기여는 수령하지 않으며, 본 저장소는 기여자 라이선스 동의서(CLA)를 운영하지 않습니다.** 사전 협의 없이 제출된 Pull Request는 병합하지 않고 종료합니다.

## 참여할 수 있는 방법

- **버그 제보 및 문서 개선 의견:** 재현 절차, 실행 환경(운영체제, Java 런타임, PostgreSQL 버전, 클라이언트 호스트), 기대 동작과 실제 동작을 적어 GitHub Issue(`https://github.com/jaeseongs95/veridger/issues`)로 등록해 주세요. 수정은 최신 부 버전 릴리스에만 나오므로 먼저 그 릴리스에서 확인해 주세요. 지원 플랫폼과 버전은 [호환성 정책](docs/compatibility.ko.md)에 있습니다.
- **사용 의견 및 기능 제안:** 실제 작업 흐름에서 겪은 요구사항을 GitHub Issue로 공유해 주세요. 다만 이 공개 저장소는 개인판과 핵심 장부 도메인에 집중하며, 멀티테넌트·조직·관리형 엔터프라이즈 기능은 범위 밖입니다.
- **보안 취약점 제보:** **보안 취약점은 절대 공개 GitHub Issue, Pull Request 또는 Discussion에 등록하지 마십시오.** [SECURITY.ko.md](SECURITY.ko.md)의 안내에 따라 GitHub 비공개 취약점 제보(Private Vulnerability Reporting)를 이용해 주세요.

## 포크(Fork) 및 파생 수정

누구나 [LICENSE](LICENSE)(`AGPL-3.0-or-later`)와 [ADDITIONAL-TERMS.ko.md](ADDITIONAL-TERMS.ko.md)의 조건에 따라 `veridger`를 포크·열람·수정·실행할 수 있습니다. `veridger`를 수정해 네트워크 서비스로 이용자에게 제공하는 경우, `AGPL-3.0-or-later` 제13조에 따라 수정판의 완전한 해당 소스 코드(Corresponding Source)를 `AGPL-3.0-or-later` 조건으로 제공해야 합니다.
