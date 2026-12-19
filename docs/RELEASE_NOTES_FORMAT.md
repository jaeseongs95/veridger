# Release notes format

## English

Every release of veridger has one release note. This file defines its format; the English and the Korean text of the format are in this one file, and so are the two languages of every release note. One form holds for every note, from the first release on.

### Rules

- One file per version, `docs/release-notes/<version>.md`, named with the version in Semantic Versioning form (`2.0.0`). Tags are written with a leading `v` (`v2.0.0`); the file name has none.
- The file starts with the title `# <product> <version> (<YYYY-MM-DD>)`: the name of the product as it was when the version was published (`pg-ledger-mcp` up to 2.1.1, `agent-ledger-mcp` for 3.0.0, `veridger` from 4.0.0), the version of the file name and the date of the release in ISO 8601 form (the UTC date on which the release is published). The dates of the notes never go back from one version to the next.
- A line `Schema-Version: V<n>` may follow the title, after one blank line, to tell the reader that the release needs the database schema `V<n>`. It is the second line of the note, and nothing names a schema version before it. The line is for the reader only: the update page of the admin web never reads the text of the GitHub Release, which is not signed. It reads the schema version from the second line `# veridger-required-schema V<n>` of the signed `SHA256SUMS`, which the release workflow writes from the schema files of the tag, and it refuses a one-click update whose `SHA256SUMS` has no such line.
- The English part follows under the heading `## English`. The Korean part follows under a heading of the same level that is the name of the Korean language written in Korean. The two parts are in the same file; they are not linked to each other and neither is a translation file.
- Each part starts with a summary paragraph of one to three sentences: what the release is and whether to upgrade. The sections follow as headings of level three, in the order of the table below. A section that has nothing to report is left out: there is no sentence that says that there is nothing, and no empty section. The first section (`Highlights`) and the last one (`Compatibility & Full Changelog`) are always there. Both parts have the same sections in the same order.
- Both parts state the same facts. Code (tool names, commands, setting keys, error tokens, values, schema numbers such as `V28`) is written in code spans or code blocks and is identical in both parts. Formal wording is used; no colloquial expressions. The notes are written for the user: they are selected and summarized, and are not a list of commits.
- What a note does not tell (the rule of disclosure). A published note is read by the users of the versions that are not yet fixed. So a note about a security change says what boundary is checked or isolated more strictly and recommends the upgrade; it never tells how the former behavior could be used. A note never contains:
  - an attack path, the steps to reproduce a weakness, or an input that gets around a check;
  - how a former concurrency defect came about (an order of locks, a deadlock, a race): a fix of such a defect states the symptom that is gone, at the level of what a user does;
  - the name of a file, a line, a class, a method or a variable of the code that had the weakness, or the missing check;
  - an internal tracking id (an id of the ledger: `I`, `S`, `T`, `D` or `C`, a hyphen and four digits; a test case id such as `<AREA>-<NNN>`; an audit mark: `SEC` or `W<n>` with a number) and a raw severity such as `CRITICAL`;
  - a rule or a suppression of the tools of the build: `SonarQube`, `@SuppressWarnings` and `java:S<number>`.

  What the user sees stays in the note: the names of tools, input keys, error tokens, setting keys, commands and options, and the schema number. They are the contract of the product, not internal ids. A CVE or GHSA identifier is written, with the link to its advisory, only after it has been issued.
- Add each new release note to the English and Korean guides. The project README files link to the release notes directory.
- Links to other documents of the repository are written as relative paths from the note, for example `../installation.md#verifying-a-release`, so that they work in the repository. The Korean part links the Korean document (`../installation.ko.md`) when the document has one. The text of the GitHub Release is not the file as it is, because a relative path on the page of a release does not name a version of the document. `python3 .github/scripts/release_notes_links.py docs/release-notes/<version>.md <tag>` writes the text of the release: every relative path becomes `https://github.com/jaeseongs95/veridger/blob/<tag>/<path>` (`tree` for a folder), so each link names the document of that release. The release workflow runs it before it drafts the release, and the same command on a PC makes the text for a release that is already published (`-o <file>`, then `gh release edit <tag> --notes-file <file>`). A link to a heading of the same note (`#heading`) and an address with a scheme (`https://`, `mailto:`) stay as written, and a link that leaves the repository stops the command. Do not write a link to a branch (`blob/main/...`) in a note.
- A major version is required when a contract of the clients changes: a tool name or an input key, the keys of a result, the form of `_hostAttestation`, or a setting that a deployment must change. The section `Upgrading & Breaking Changes` lists each such change.
- Deprecation (see [the compatibility policy](compatibility.md#deprecation)). A part of the contract that is to go (a tool, an argument, a command, an option, a setting) is deprecated in a minor release and removed in the next major version. It is added to the list of deprecations of the code (`Deprecations`), which marks it everywhere at once: the description of the tool or argument starts with `DEPRECATED`, `ledger-cli` warns when the command or option is used, and the services log a deprecated setting that is set. The `Deprecated` section of the note of that release names it in a code span together with its replacement and the major version that removes it, and the `Removed` section of the note of the next major version names it again. A documentation test checks the note of every entry of the list.

### Sections

| Section | Present | Content |
|---|---|---|
| Highlights | always | two to four points that a user cares about most: what is new, what is safer, what to do |
| Upgrading & Breaking Changes | when a contract changes or the upgrade has steps | each change that makes an existing client, setting or data stop working as before (the old behavior, the new behavior, what to do), then the ordered steps from the previous version with the exact commands and how to check each step, then how to go back |
| Security | when the release hardens a boundary | what is checked or isolated more strictly, at the level of a boundary, and the advice to upgrade; first among the sections that list changes |
| Added | when something is new | what was added |
| Changed | when behavior differs without breaking a contract | what behaves differently |
| Deprecated | when something will go | each deprecated part in a code span, what replaces it, and the major version that removes it (the next major version) |
| Removed | when something is gone | what no longer exists and what replaces it |
| Fixed | when a defect is fixed | the symptom that a user saw and that it is gone |
| Compatibility & Full Changelog | always | what a host, a client and a database must provide for this version, the known limitations (what the version does not do, or does not yet do, that a user could expect) as a list under `Known limitations`, and the link `Full Changelog` |

The link `Full Changelog` is `https://github.com/jaeseongs95/veridger/compare/v<previous>...v<version>`, with the tag of the version published before this one. The first release names the list of its commits, `https://github.com/jaeseongs95/veridger/commits/v<version>`.

### Checks

The documentation tests of `ledger-cli` (`DocsTest` and `ReleaseNotesFormTest`) require that this file holds both languages and the sections above, and that every release note follows them: the title and the date, the sections and their order in both parts, the same code in both parts, the comparison link, the rule of disclosure, the links of the Korean part and the backticks.

## 한국어

veridger의 모든 릴리스에는 릴리스 노트가 하나 있습니다. 이 파일은 그 형식을 정의합니다. 형식의 영어 본문과 한국어 본문은 이 파일 하나에 있으며, 모든 릴리스 노트의 두 언어도 한 파일에 함께 둡니다. 첫 릴리스부터 모든 노트에 같은 하나의 형식을 적용합니다.

### 규칙

- 버전마다 파일 하나, `docs/release-notes/<version>.md`이며 파일 이름은 유의적 버전(Semantic Versioning) 형태의 버전입니다(`2.0.0`). 태그는 앞에 `v`를 붙이지만(`v2.0.0`) 파일 이름에는 붙이지 않습니다.
- 파일은 제목 `# <product> <version> (<YYYY-MM-DD>)`으로 시작합니다. 발행 당시의 제품 이름(2.1.1까지 `pg-ledger-mcp`, 3.0.0은 `agent-ledger-mcp`, 4.0.0부터 `veridger`), 파일 이름의 버전과 릴리스 날짜(ISO 8601 형식, 릴리스를 발행한 날의 UTC 날짜)를 적습니다. 노트의 날짜는 버전이 올라갈 때 거꾸로 가지 않습니다.
- 릴리스에 데이터베이스 스키마 `V<n>`이 필요하다는 것을 독자에게 알리려면 제목 다음에 빈 줄 하나를 두고 `Schema-Version: V<n>` 줄을 적을 수 있습니다. 이 줄은 노트의 둘째 줄이며 그 앞에는 스키마 버전을 말하는 곳이 없어야 합니다. 이 줄은 독자를 위한 것일 뿐입니다. 관리 웹의 업데이트 화면은 서명되지 않은 GitHub Release 본문을 읽지 않습니다. 업데이트 화면은 릴리스 워크플로가 태그의 스키마 파일로부터 적는, 서명된 `SHA256SUMS`의 둘째 줄 `# veridger-required-schema V<n>`에서 스키마 버전을 읽으며, 이 줄이 없는 `SHA256SUMS`의 한 번 클릭 업데이트는 거절합니다.
- 영어 부분은 제목 `## English` 아래에 오고, 한국어 부분은 `## 한국어` 아래에 옵니다. 두 부분은 같은 파일에 있으며 서로 링크하지 않고, 어느 쪽도 별도의 번역 파일이 아닙니다.
- 각 부분은 한 문장에서 세 문장의 요약 문단으로 시작합니다. 릴리스가 무엇인지, 업그레이드할지를 적습니다. 이어서 아래 표의 순서대로 섹션을 3단계 제목으로 둡니다. 보고할 내용이 없는 섹션은 뺍니다. 없다고 적는 문장도, 빈 섹션도 두지 않습니다. 첫 섹션(`핵심 변경사항`)과 마지막 섹션(`호환성 및 전체 변경 이력`)은 항상 있습니다. 두 부분은 같은 섹션을 같은 순서로 가집니다.
- 두 부분은 같은 사실을 적습니다. 코드(도구 이름, 명령, 설정 키, 오류 토큰, 값, `V28` 같은 스키마 번호)는 코드 스팬이나 코드 블록으로 쓰며 두 부분에서 동일합니다. 공식적인 표현을 쓰고 구어체 표현은 쓰지 않습니다. 노트는 사용자를 위해 쓰며, 커밋 목록이 아니라 고르고 요약한 글입니다.
- 노트에 적지 않는 것(공개 범위 규칙). 공개한 노트는 아직 고치지 않은 버전의 사용자도 읽습니다. 그래서 보안 변경의 노트는 어떤 경계를 더 엄격히 검증하거나 격리했는지를 적고 업그레이드를 권하며, 이전 동작을 어떻게 악용할 수 있었는지는 적지 않습니다. 노트에는 다음을 쓰지 않습니다.
  - 공격 경로, 약점을 재현하는 절차, 검사를 우회하는 입력
  - 예전 동시성 결함이 생긴 경위(잠금 순서, 교착, 경합). 그런 결함의 수정은 사라진 증상을 사용자가 하는 작업 수준으로 적습니다.
  - 약점이 있던 코드의 파일, 줄, 클래스, 메서드, 변수의 이름과 빠져 있던 검사
  - 내부 추적 ID(`I`, `S`, `T`, `D`, `C` 뒤에 하이픈과 네 자리 숫자가 붙는 장부 ID, `<AREA>-<NNN>` 같은 시험 사례 ID, `SEC`나 `W<n>` 뒤에 번호가 붙는 감사 표기)와 `CRITICAL` 같은 원시 심각도
  - 빌드 도구의 규칙과 억제: `SonarQube`, `@SuppressWarnings`, `java:S<number>`

  사용자가 보는 것은 노트에 남깁니다. 도구 이름, 입력 키, 오류 토큰, 설정 키, 명령과 옵션, 스키마 번호는 제품의 계약이며 내부 ID가 아닙니다. CVE나 GHSA 식별자는 발급된 뒤에만 권고문 링크와 함께 적습니다.
- 새 릴리스 노트는 영문과 국문 가이드에 링크합니다. 프로젝트 README는 릴리스 노트 디렉터리를 가리킵니다.
- 저장소의 다른 문서로 가는 링크는 노트에서 본 상대 경로로 씁니다. 예를 들어 `../installation.md#verifying-a-release`이며, 이렇게 해야 저장소 안에서 동작합니다. 한국어 부분은 한국어 문서가 있으면 그 문서(`../installation.ko.md#릴리스-검증`)로 링크합니다. GitHub Release 본문은 이 파일을 그대로 쓰지 않습니다. 릴리스 페이지에서 상대 경로는 문서의 버전을 가리키지 못하기 때문입니다. `python3 .github/scripts/release_notes_links.py docs/release-notes/<version>.md <tag>`가 릴리스 본문을 만들며, 모든 상대 경로를 `https://github.com/jaeseongs95/veridger/blob/<tag>/<path>`(폴더는 `tree`)로 바꾸어 각 링크가 그 릴리스의 문서를 가리키게 합니다. 릴리스 워크플로우가 릴리스 초안을 만들기 전에 이 명령을 실행하고, 이미 발행한 릴리스의 본문은 PC에서 같은 명령(`-o <file>`)으로 만든 뒤 `gh release edit <tag> --notes-file <file>`로 고칩니다. 같은 노트의 제목으로 가는 링크(`#heading`)와 스킴이 있는 주소(`https://`, `mailto:`)는 그대로 두고, 저장소 밖으로 나가는 링크는 명령을 중단시킵니다. 노트에 브랜치로 가는 링크(`blob/main/...`)를 쓰지 않습니다.
- 클라이언트의 계약이 바뀌면 주 버전을 올려야 합니다. 도구 이름이나 입력 키, 결과의 키, `_hostAttestation`의 형식, 배포에서 바꿔야 하는 설정이 해당합니다. `업그레이드 안내 및 호환성 변경` 섹션에 그러한 변경을 각각 적습니다.
- 지원 중단([호환성 정책](compatibility.ko.md#지원-중단) 참조). 없앨 계약(도구, 인자, 명령, 옵션, 설정)은 부 버전에서 지원 중단 예정으로 표시하고 다음 주 버전에서 제거합니다. 코드의 지원 중단 목록(`Deprecations`)에 추가하면 모든 곳에 한꺼번에 표시됩니다. 도구나 인자의 설명이 `DEPRECATED`로 시작하고, 명령이나 옵션을 쓰면 `ledger-cli`가 경고하며, 지원 중단 예정인 설정이 설정되어 있으면 서비스가 로그에 남깁니다. 그 릴리스 노트의 `지원 중단 예정` 섹션은 그것을 코드 스팬으로 적고 대체물과 제거하는 주 버전을 함께 적으며, 다음 주 버전 노트의 `제거` 섹션이 다시 적습니다. 문서 시험이 목록의 모든 항목에 대해 노트를 확인합니다.

### 섹션

| 섹션 | 있는 경우 | 내용 |
|---|---|---|
| 핵심 변경사항 | 항상 | 사용자가 가장 중요하게 보는 두 개에서 네 개의 요점: 무엇이 새롭고, 무엇이 더 안전해지고, 무엇을 해야 하는지 |
| 업그레이드 안내 및 호환성 변경 | 계약이 바뀌거나 업그레이드에 절차가 있을 때 | 기존 클라이언트, 설정, 데이터가 이전처럼 동작하지 않게 되는 모든 변경(이전 동작, 새 동작, 해야 할 일), 이어서 이전 버전에서 올라오는 순서 있는 절차와 정확한 명령, 단계별 확인 방법, 되돌리는 방법 |
| 보안 강화 | 릴리스가 경계를 강화했을 때 | 무엇을 더 엄격히 검증하거나 격리했는지를 경계 단위로, 그리고 업그레이드 권고. 변경을 나열하는 섹션 중 맨 앞 |
| 신규 기능 | 새로 추가한 것이 있을 때 | 새로 추가한 것 |
| 개선 및 변경 | 계약을 깨지 않으면서 동작이 다를 때 | 다르게 동작하는 것 |
| 지원 중단 예정 | 앞으로 없어질 것이 있을 때 | 지원 중단 예정인 것(코드 스팬), 그 대체물, 제거하는 주 버전(다음 주 버전) |
| 제거 | 없어진 것이 있을 때 | 더 이상 존재하지 않는 것과 그 대체물 |
| 버그 수정 | 결함을 고쳤을 때 | 사용자가 겪은 증상과 그것이 사라졌다는 것 |
| 호환성 및 전체 변경 이력 | 항상 | 이 버전을 쓰기 위해 호스트, 클라이언트, 데이터베이스가 갖추어야 할 것, 사용자가 기대할 수 있으나 이 버전이 하지 않거나 아직 하지 않는 것을 `알려진 제한` 아래 목록으로, 그리고 `전체 변경 비교` 링크 |

링크 `전체 변경 비교`는 `https://github.com/jaeseongs95/veridger/compare/v<previous>...v<version>`이며, 이 버전 직전에 발행한 버전의 태그를 씁니다. 첫 릴리스는 커밋 목록 `https://github.com/jaeseongs95/veridger/commits/v<version>`을 적습니다.

### 확인

`ledger-cli`의 문서 시험(`DocsTest`, `ReleaseNotesFormTest`)은 이 파일이 두 언어와 위의 섹션을 담고 있는지, 모든 릴리스 노트가 이를 따르는지 확인합니다. 제목과 날짜, 두 부분의 섹션과 순서, 두 부분의 같은 코드, 비교 링크, 공개 범위 규칙, 한국어 부분의 링크, 백틱을 검사합니다.
