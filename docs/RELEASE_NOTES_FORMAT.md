# Release notes format

## English

Every release of veridger has one release note. This file defines its format; the English and the Korean text of the format are in this one file, and so are the two languages of every release note.

### Rules

- One file per version, `docs/release-notes/<version>.md`, named with the version in Semantic Versioning form (`2.0.0`). Tags are written with a leading `v` (`v2.0.0`); the file name has none.
- The file starts with the title `# veridger <version>`.
- The English part follows under the heading `## English`. The Korean part follows under a heading of the same level that is the name of the Korean language written in Korean. The two parts are in the same file; they are not linked to each other and neither is a translation file.
- Each part has the nine sections of the table below, as headings of level three, in this order. A section that has nothing to report says so in one sentence; it is never omitted and never left empty.
- Both parts state the same facts. Code (tool names, commands, setting keys, error tokens, values) is written in code spans or code blocks and is identical in both parts. Formal wording is used; no colloquial expressions.
- Add each new release note to the English and Korean guides. The project READMEs link to the release notes directory.
- Links to other documents of the repository are written as relative paths from the note, for example `../installation.md#verifying-a-release`, so that they work in the repository. The text of the GitHub Release is not the file as it is, because a relative path on the page of a release does not name a version of the document. `python3 .github/scripts/release_notes_links.py docs/release-notes/<version>.md <tag>` writes the text of the release: every relative path becomes `https://github.com/jaeseongs95/veridger/blob/<tag>/<path>` (`tree` for a folder), so each link names the document of that release. The release workflow runs it before it drafts the release, and the same command on a PC makes the text for a release that is already published (`-o <file>`, then `gh release edit <tag> --notes-file <file>`). A link to a heading of the same note (`#heading`) and an address with a scheme (`https://`, `mailto:`) stay as written, and a link that leaves the repository stops the command. Do not write a link to a branch (`blob/main/...`) in a note.
- A major version is required when a contract of the clients changes: a tool name or an input key, the keys of a result, the form of `_hostAttestation`, or a setting that a deployment must change. The section Breaking changes lists each such change.

### Sections

| Section | Content |
|---|---|
| Summary | what the release is, in a few sentences, and why the version number changed as it did |
| Breaking changes | every change that makes an existing client, setting or data stop working as before: the old behavior, the new behavior and what to do |
| Migration | the ordered steps from the previous version, with the exact commands, how to check each step, and how to go back |
| New | what was added |
| Changed | what behaves differently without breaking a contract |
| Removed | what no longer exists, and what replaces it |
| Security | defects and weaknesses fixed, and changes of the trust boundary |
| Requirements | what a host, a client and a database must provide for this version |
| Known limitations | what this version does not do, or does not yet do, that a user could expect |

### Checks

The documentation tests of `ledger-cli` (DOC-023 to DOC-029 in `docs/testing/TEST_CASES.md`) require that this file holds both languages and the nine sections, and that every release note follows them and states the same code in both parts.

## 한국어

veridger의 모든 릴리스에는 릴리스 노트가 하나 있습니다. 이 파일은 그 형식을 정의합니다. 형식의 영어 본문과 한국어 본문은 이 파일 하나에 있으며, 모든 릴리스 노트의 두 언어도 한 파일에 함께 둡니다.

### 규칙

- 버전마다 파일 하나, `docs/release-notes/<version>.md`이며 파일 이름은 유의적 버전(Semantic Versioning) 형태의 버전입니다(`2.0.0`). 태그는 앞에 `v`를 붙이지만(`v2.0.0`) 파일 이름에는 붙이지 않습니다.
- 파일은 제목 `# veridger <version>`으로 시작합니다.
- 영어 부분은 제목 `## English` 아래에 오고, 한국어 부분은 `## 한국어` 아래에 옵니다. 두 부분은 같은 파일에 있으며 서로 링크하지 않고, 어느 쪽도 별도의 번역 파일이 아닙니다.
- 각 부분은 아래 표의 아홉 개 섹션을 3단계 제목으로 이 순서대로 가집니다. 보고할 내용이 없는 섹션은 한 문장으로 그렇게 적으며, 생략하거나 비워 두지 않습니다.
- 두 부분은 같은 사실을 적습니다. 코드(도구 이름, 명령, 설정 키, 오류 토큰, 값)는 코드 스팬이나 코드 블록으로 쓰며 두 부분에서 동일합니다. 공식적인 표현을 쓰고 구어체 표현은 쓰지 않습니다.
- 새 릴리스 노트는 영문과 국문 가이드에 링크합니다. 프로젝트 README는 릴리스 노트 디렉터리를 가리킵니다.
- 저장소의 다른 문서로 가는 링크는 노트에서 본 상대 경로로 씁니다. 예를 들어 `../installation.md#verifying-a-release`이며, 이렇게 해야 저장소 안에서 동작합니다. GitHub Release 본문은 이 파일을 그대로 쓰지 않습니다. 릴리스 페이지에서 상대 경로는 문서의 버전을 가리키지 못하기 때문입니다. `python3 .github/scripts/release_notes_links.py docs/release-notes/<version>.md <tag>`가 릴리스 본문을 만들며, 모든 상대 경로를 `https://github.com/jaeseongs95/veridger/blob/<tag>/<path>`(폴더는 `tree`)로 바꾸어 각 링크가 그 릴리스의 문서를 가리키게 합니다. 릴리스 워크플로우가 릴리스 초안을 만들기 전에 이 명령을 실행하고, 이미 발행한 릴리스의 본문은 PC에서 같은 명령(`-o <file>`)으로 만든 뒤 `gh release edit <tag> --notes-file <file>`로 고칩니다. 같은 노트의 제목으로 가는 링크(`#heading`)와 스킴이 있는 주소(`https://`, `mailto:`)는 그대로 두고, 저장소 밖으로 나가는 링크는 명령을 중단시킵니다. 노트에 브랜치로 가는 링크(`blob/main/...`)를 쓰지 않습니다.
- 클라이언트의 계약이 바뀌면 주 버전을 올려야 합니다. 도구 이름이나 입력 키, 결과의 키, `_hostAttestation`의 형식, 배포에서 바꿔야 하는 설정이 해당합니다. 호환되지 않는 변경 섹션에 그러한 변경을 각각 적습니다.

### 섹션

| 섹션 | 내용 |
|---|---|
| 요약 | 릴리스가 무엇인지 몇 문장으로 적고, 버전 번호가 그렇게 바뀐 이유를 적습니다 |
| 호환되지 않는 변경 | 기존 클라이언트, 설정, 데이터가 이전처럼 동작하지 않게 되는 모든 변경: 이전 동작, 새 동작, 해야 할 일 |
| 이전 절차 | 이전 버전에서 올라오는 순서 있는 절차, 정확한 명령, 단계별 확인 방법, 되돌리는 방법 |
| 추가 | 새로 추가한 것 |
| 변경 | 계약을 깨지 않으면서 다르게 동작하는 것 |
| 제거 | 더 이상 존재하지 않는 것과 그 대체물 |
| 보안 | 수정한 결함과 약점, 신뢰 경계의 변경 |
| 요구 사항 | 이 버전을 쓰기 위해 호스트, 클라이언트, 데이터베이스가 갖추어야 할 것 |
| 알려진 제한 | 사용자가 기대할 수 있으나 이 버전이 하지 않거나 아직 하지 않는 것 |

### 확인

`ledger-cli`의 문서 시험(`docs/testing/TEST_CASES.md`의 DOC-023부터 DOC-029까지)은 이 파일이 두 언어와 아홉 개 섹션을 담고 있는지, 모든 릴리스 노트가 이를 따르며 두 부분에서 같은 코드를 적는지 확인합니다.
