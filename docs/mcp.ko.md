# MCP 레퍼런스

[English](mcp.md) · [가이드 목차](guide.ko.md)

## MCP 도구

서버는 `/mcp`(기본 `127.0.0.1:8765`)에서 Streamable HTTP로 MCP를 제공하고 `/healthz`에 응답합니다. 호출자는 `ledger.mcp.token`을 제시합니다.
모든 도구는 `ApiResult.v1` 봉투(`schemaVersion` `"1.0.0"`, `ok`, 성공 시 `data`, 실패 시 `error`)로 응답합니다. 응답은 토큰 절감을 위해 `null` 필드와 빈 보조 필드(`not_found`, `details`, `issues`, `allowed`, `expiring`)를 생략하며, 상세 배열과 0 카운트는 명시적으로 유지합니다. 모든 도구 입력은 닫혀 있고 평탄하여(원시 SQL 질의 인자나 비정형 맵 없음), 알 수 없는 인자는 거절됩니다. 객체나 배열 인자는 그 JSON 값으로 보내야 하며, 텍스트 `null`은 인자가 없다는 뜻이 아니라 하나의 텍스트입니다. 선택 필드의 JSON `null`은 생략한 것으로 보며, 선택 텍스트 필드는 빈 문자열로 지웁니다.

쓰기 도구(인증된 작성자와 유효한 부여가 필요합니다). `ledger_whoami`와 `ledger_rule_drafts`를 뺀 모든 쓰기 도구는 필수 인자 `operationKey`를 받습니다.

| 도구 | 채널 | 내용 |
|---|---|---|
| `ledger_whoami` | author | 호출자 신원을 확인하고 프로젝트별로 묶은 유효한 `grants`(`project`, `scopes`, 선택 `expiring`)를 조회합니다(읽기 전용). 소유자가 [검수 지침](#검수-지침)을 정해 두면 한 프로젝트에서 `read`와 `verify` 권한이 함께 유효한 세션에는 `review_notice`도 줍니다 |
| `ledger_issue_save` | author | 명시적 파라미터(`project_id`, `title`, `category`, `severity`, `symptom`, `root_cause`, `owner_actor_id`, 생성 시 `milestone` 또는 `milestone_id`, `id`, `expected_version`, `reason`)로 이슈를 만들거나 수정합니다 |
| `ledger_spec_save` | author | 명세를 만들거나 수정합니다(`project_id`, `parent_id`, `title`, `summary`, `acceptance_criteria`, `priority`, `owner_actor_id`, `origin_ref`, `origin_quote`, 생성 시 `milestone` 또는 `milestone_id`, `id`, `expected_version`, `reason`) |
| `ledger_task_save` | author | 작업을 만들거나 수정합니다(`project_id`, `title`, `purpose`, `success_condition`, `owner_actor_id`, `origin_ref`, `origin_quote`, 생성 시 `milestone` 또는 `milestone_id`, `id`, `expected_version`, `reason`); 작업을 만들 때는 `project_id`, `title`, `purpose`, `success_condition`이 필요하며 뒤의 둘은 빈 문자열도 됩니다 |
| `ledger_transition` | author | 작성자 채널 상태를 바꿉니다(`OPEN`, `ACTIVE`, `RESOLVED`, `NOT_AN_ISSUE`, `DISPUTED`, `MERGED`, `DRAFT`, `PLANNED`, `BLOCKED`, `COMPLETED`, `CANCELLED`, `UNKNOWN`) |
| `ledger_record_deliverable` | author | `issue`, `spec`, `task`에 새 산출물을 등록하며 선택으로 해결·완료를 보고하거나(`mark_done`), 기존 산출물의 점검 정보를 바꿉니다. 점검 정보를 바꾸거나 `mark_done=true`를 줄 때는 대상의 `expected_version`이 필요하고, 산출물을 더하기만 할 때는 필요 없습니다 |
| `ledger_record_case` | author | 이슈 아래에 관찰된 사례를 추가합니다(`MERGED` 이슈는 거절되며 병합 대상을 알려 줍니다) |
| `ledger_record_verification` | author | 이슈·명세·작업을 어떻게 점검했는지 기록합니다: 방법, 번호 매긴 점검 항목, 결과, 환경, 증빙 첨부([검증 기록](#검증-기록) 참고) |
| `ledger_link` | author | 이슈, 명세, 작업, 테스트 케이스와 그 마일스톤·명세를 연결(`issue_task`, `issue_spec`, `spec_task`, `test_case_milestone`, `issue_rule` 또는 이슈 `RELATION_KIND` 코드)하거나 연결을 제거합니다 |
| `ledger_correct` | author | 이력 행이 잘못되었음을 표시합니다. 검증 기록의 `CREATE` 행에 쓰면 그 기록을 철회합니다 |
| `ledger_batch` | author | 마일스톤 변경(`op=milestone`)과 테스트 케이스 단건 생성·수정(`op=test_case_save`), 테스트케이스와 그것이 확인하는 기록의 연결(`op=test_link`: 이슈, 작업, 명세, 결정 기록, 작업 규칙, 목적, 발생 사례이며, 연결마다 확인하는 본문 항목을 `item`으로 지정할 수 있음), 제품의 목적(`op=purpose`의 `propose`, `propose_retire`. 확인은 소유자가 관리 웹에서 함), 프로젝트의 태그(`op=test_tag`, `create`, `rename`, `retire`, `restore`)를 포함한 작성자 작업을 한 트랜잭션에서 개수 제한 없이 처리합니다. 배치에 `operationKey` 하나를 주며 공통 `status`·`author`·`login`은 최상위에 한 번만 반환합니다 |
| `ledger_review` | reviewer | 확정된 `attachment_id`와 함께 독립 판정, 재작업 반려, 기존 판정 철회를 기록합니다. |
| `ledger_review_correct` | reviewer | 검수 행이 잘못되었음을 표시합니다 |
| `ledger_adr_save` | author | 아키텍처 결정 기록을 만들거나 바꿉니다(`project_id`, `title`, `context`, `decision`, `alternatives`, `consequences`, `owner_actor_id`, `origin_ref`, `status`, `supersedes`, `superseded_by`, `links`, `id`, `expected_version`, `reason`). [아키텍처 결정 기록](#아키텍처-결정-기록)을 참고하세요 |
| `ledger_test_case_save` | author | 프로젝트의 테스트 케이스 하나를 만들거나 수정합니다(`project_id`, `TEST_CASE_KIND`의 `kind`, `title`, `purpose`, 선택 `summary`, `preconditions`, `inputs`, `steps`, `expected_result`, `postconditions`, `environment`, `priority`, `tags`, 수정 시 `state`, 생성 시 `milestone_ids` 또는 `milestones`, `id`, `expected_version`, `reason`). 서버가 번호 `<PROJECT_CODE>-TC-<KIND>-<NNNN>`을 주며, 이 번호를 케이스를 확인하는 테스트에 적고 결과를 보낼 때도 이 번호로 케이스를 가리킵니다 |
| `ledger_test_sync` | author | 어느 테스트가 어느 케이스를 확인하는지 묶음(suite) 단위로 서버에 알립니다(`project_id`, 선택 `milestone_id`, `milestone`, `milestone_ids`, `milestones`, `source_ref`, `reason`). 동기화는 그 묶음에 대해 알던 테스트를 모두 바꾸고, 테스트에 적힌 번호의 케이스에 연결하며, 케이스를 만들거나 고치거나 폐기하지 않습니다. 테스트는 셋 중 하나로 줍니다: `suite`와 인라인 `tests`(`name`, `case_kind`, `case_ids`, 선택 `framework`, `path`, `disabled`), `ledger-cli tests-sync send`가 뒤이어 보낼 v3 매니페스트 파일의 `size`와 `sha256`을 담은 `upload`, 또는 그 파일의 `ingest_id`입니다. `ingest_id`와 함께 `background: true`를 주면 서버가 작업을 따로 합니다([백그라운드 작업](#백그라운드-작업)) |
| `ledger_test_results` | author | 마일스톤에 연결된 케이스에 대한 테스트 실행 하나를 기록합니다(`project_id`, `milestone_id` 또는 `milestone`, 선택 `run_key`와 `environment`, `reason`). 방법은 셋 중 하나입니다. `case_id`, `outcome`, `flaky`, `attempts`, `duration_ms`, `message`, `parts`를 가진 `results`를 직접 쓰거나, `upload`(`ledger-cli tests-upload`가 HTTP로 보낼 파일의 `size`, `sha256`, `format`; 답에 `ingest_id`와 서명된 `ticket`이 옵니다)를 주거나, 파일이 도착한 뒤 `ingest_id`를 주면 파일을 읽고 실행을 발행합니다. 같은 `run_key`에 같은 결과나 파일이면 그 실행을 다시 답하고(`replayed`), 다르면 거부합니다(`TEST_RUN_KEY_REUSED`). `ingest_id`와 함께 `background: true`를 주면 서버가 작업을 따로 합니다([백그라운드 작업](#백그라운드-작업)) |
| `ledger_rule_propose` | author | 프로젝트에 새 작업 규칙 추가·기존 규칙 수정·폐기를 제안합니다(`project_id`, `set_code`, `action` `ADD`/`CHANGE`/`RETIRE`, `target_rule_id`, `title`, `body`, `level`, `phases`, `role`, `kind`, `adr_ref`, `source_quote`, `overrides_rule_id`, `reason`). `rule_propose` 권한이 필요하며 직접 게시하지 않습니다 |
| `ledger_rules_ack` | author | 프로젝트의 현재 게시된 작업 규칙을 이 세션이 확인했음을 기록합니다(`project_id`, `rules_rev`, `rules_sha256`). 프로젝트의 유효한 권한 아무거나 있으면 됩니다(별도 권한 없음) |
| `ledger_rule_drafts` | reviewer | 프로젝트 자체 규칙 세트의 초안, 열린 제안, 차이 미리보기, 현재 `draft_rev`와, 호출한 세션이 낸 제안의 상태와 결정 사유(`own_proposals`)를 서명 조회합니다(`project_id`, `operationKey` 없음). `rule_publish` 권한이 필요하고 `own_proposals`만 볼 때는 `rule_propose`로 충분하며 규칙 본문과 제안에 `untrusted_content=true`를 표시합니다 |
| `ledger_rule_decide` | reviewer | 프로젝트 자체 규칙 세트의 작업 규칙 제안을 수락(초안 반영)하거나 반려합니다(`project_id`, `proposal_id`, `decision` `ACCEPT`/`REJECT`, `expected_version`, `reason`). `rule_publish` 권한이 필요하며 자기 제안 결정(`SAME_SESSION`), 소유자 전용 재정의 제안, 게시 대기 초안이 이미 있는 규칙의 제안 수락(`DRAFT_EXISTS`, 소유자가 쓴 초안이면 `SESSION_NOT_GRANTED`)은 거부합니다 |
| `ledger_rules_publish` | reviewer | 프로젝트 자체 규칙 세트의 초안을 게시합니다(`project_id`, `expected_draft_rev`, `reason`). `rule_publish` 권한이 필요하며 `expected_draft_rev`를 읽은 뒤 초안이 바뀌었거나 게시된 경우(`VERSION_CONFLICT`)와 같은 세션이 제안한 초안이 포함된 게시(`SAME_SESSION`)를 거부하고 공유·전체 프로젝트 세트는 다루지 않습니다 |

첨부 도구. 업로드(`artifact_begin`, `artifact_chunk`, `artifact_finish`)에는 활성 쓰기 또는 검수 권한이 필요합니다(읽기 전용 세션은 거부됨). 연결된 첨부를 조회하거나 내려받으려면(`artifact_status`, `artifact_read`) 원래 업로더를 포함해 연결된 프로젝트에 활성 `read` 권한이 필요하며, 아직 어느 프로젝트에도 연결되지 않은 봉인 번들은 업로더가 읽을 수 있습니다. 파일 바이트는 MCP를 거치지 않습니다. `artifact_begin`과 `artifact_read`가 서명된 티켓을 주고, `attachments-upload`와 `attachments-download` CLI 명령이 그 티켓으로 파일을 HTTP로 전송하며 파일별 `uploadId`로 이어서 보냅니다.

| 도구 | 내용 |
|---|---|
| `artifact_begin` | 순서가 있는 파일 목록(`files`, 필수 `operationKey`, 선택 `purpose` = `evidence`) 업로드를 시작합니다. `text`를 준 파일은 이 호출로 저장되고, 글만 있는 번들은 봉인됩니다(`sealed`). `attachments-upload send`나 보통의 `PUT`에 쓸 파일마다 서명된 `uploadTicket`을 돌려주고, 서버 소유자가 설정했다면 그 전송에 쓸 서버 주소를 `transferUrl`로 돌려줍니다 |
| `artifact_chunk` | MCP 전용 클라이언트를 위해 다음 청크(최대 262144바이트, base64)를 `chunkSha256`과 함께 보냅니다. `uploadId`, `sequence`, `chunkSha256`으로 멱등입니다(`operationKey` 없음). **기본값은 꺼짐입니다.** 서버 소유자가 `ledger.attachments.transfer.mcp-chunks`를 `true`로 설정하지 않으면 `ARTIFACT_MCP_CHUNK_DISABLED`로 거절하고 아무것도 저장하지 않습니다 |
| `artifact_finish` | 선언한 파일 크기와 SHA-256을 모두 대조하고 첨부 번들을 봉인합니다. `attachmentId`로 멱등입니다(`operationKey` 없음) |
| `artifact_status` | `uploadId`나 `attachmentId`의 상태, 크기, SHA-256, 만료, 진행률을 조회합니다(경로나 저장 키는 노출하지 않음) |
| `artifact_read` | 확정 첨부의 파일 `seq`를 로컬로 내려받을 수 있게 준비하고, `attachments-download`용 5분짜리 `downloadTicket`과 서버의 `transferUrl`(`artifact_begin`과 같음)을 돌려줍니다 |
| `artifact_download_chunk` | MCP 전용 클라이언트를 위해 `artifact_read`가 준 `downloadTicket`으로 파일의 한 페이지(최대 262144바이트, base64 `data`)를 읽습니다. 티켓으로 인가하므로 클라이언트 훅이 서명하지 않습니다(`operationKey` 없음) |

PC의 [상주 프로그램을 거쳐 연결](client-hooks.ko.md#상주-프로그램을-거쳐-연결)한 에이전트에는 `artifact_upload`와 `artifact_download`도 보입니다. 서버가 아니라 그 프로그램의 도구이며, 각각 전송의 모든 단계를 호출 한 번으로 처리합니다.

읽기 도구(서명된 `_hostAttestation` 또는 OAuth 세션으로 확인한 호출자 신원과 접근 대상 프로젝트의 활성 `read` 권한이 필요합니다. 1.x의 원시 SQL 도구를 대체하는 정형 조회이며, 광범위 조회는 권한 없는 프로젝트를 제외하고, 단건·일괄 ID 조회는 권한 없는 ID를 `NOT_FOUND` 또는 `not_found`로 숨기며, 권한 없는 프로젝트로의 교차 링크도 생략합니다).

| 도구 | 내용 |
|---|---|
| `ledger_get` | 여러 ID의 상태와 행 버전을 개수 제한 없이 한 번에 조회합니다. `include_details=true`를 지정하면 그 ID들의 이슈·명세·작업·ADR 상세(ADR 상세는 `adr_details`)도 받습니다 |
| `ledger_issue` | 이슈 하나와 산출물, 작업, 명세, 사례(병합된 이슈 포함), 관계, `owner_actor_id`(지정된 담당자만), 최근 이력을 보여 줍니다 |
| `ledger_spec` | 명세 하나와 요약, 수용 기준, 상위·하위 명세, 산출물, 작업, 이슈, 최근 이력을 보여 줍니다 |
| `ledger_task` | 작업 하나의 목적, 성공 조건, 출처, 담당, 산출물과 연결 항목을 조회합니다. 변경 이력은 `ledger_history`를 사용합니다. `ledger_issue`, `ledger_spec`, `ledger_task`는 그 항목의 검증 상태 `verification`도 함께 줍니다 |
| `ledger_history` | 추가 전용 이력과 영수증을 ID, ID 범위, 대상, 프로젝트, 마일스톤(`project`와 함께. 기록 당시 항목에 연결돼 있던 마일스톤으로 찾으며 그 마일스톤의 `test_run`, `test_case`, `test_scope` 이력 포함), 연산, 작성자, 기간으로 오래된 것부터 조회합니다. `at_from`이 없으면 ID 범위를 주어도 `at_to`(없으면 현재)까지 7일을 조회하고 적용한 `at_from`과 `at_to`를 응답에 돌려줍니다. `ids`와 `entity_id` 조회만 전체 이력을 읽습니다. `include_before`를 주면 `before_data`를 더합니다. 산출물·사례·연결 이력은 자체 `entity_id` 키를 가지므로(사례는 `<issue ID>\|<number>`) `project`나 `entity`로 찾습니다. 이력은 저장된 프로젝트에 속합니다. 이전 릴리스의 이력 중 업그레이드에서 프로젝트를 확실히 정할 수 없던 것은 어느 프로젝트에도 속하지 않으므로, 언제나 읽기 허용된 프로젝트로 제한되는 `ledger_history`에는 나열되지 않습니다. 이력은 자기 프로젝트에서 언제나 보이지만, 읽을 수 없는 프로젝트의 항목 ID(연결의 반대쪽, 병합된 이슈가 가리키는 이슈, 옮긴 명세가 그곳에서 가졌던 상위 명세)와 읽을 수 없는 프로젝트의 ID·마일스톤 이름은 `entity_id`, `changes`, `before_data`에서 모두 `(hidden)`으로 나옵니다. 사람이 쓴 글은 바꾸지 않습니다. 그런 ID가 든 키를 `entity_id`로 조회하면 없는 키와 똑같이 빈 목록이 나옵니다 |
| `ledger_search` | 키워드 또는 `project`와 `milestone`으로 여러 유형의 항목 ID를 찾습니다. 키워드 조건은 `ANY`(기본) 또는 `ALL`입니다 |
| `ledger_issues` | 프로젝트의 이슈를 상태, 심각도, 분류, 주의 종류, 담당, 마일스톤(`milestone`)으로 거릅니다. `status=OPEN`은 착수한(`ACTIVE`) 이슈를 빼고, `attention=OPEN_NO_OWNER`는 둘 다 보여 줍니다 |
| `ledger_specs` | 명세를 상태, 상위 ID, 우선순위, 담당, 주의 종류, `milestone`으로 거릅니다 |
| `ledger_tasks` | 작업을 상태, 담당, 주의 종류, `milestone`으로 거릅니다 |
| `ledger_attention` | 조치가 필요한 항목입니다(`project`와 `milestone` 필터 선택): `OPEN_WITH_DELIVERABLE`, `RESOLVED_WITHOUT_DELIVERABLE`, `OPEN_NO_OWNER`, `SPEC_COMPLETED_NOT_VERIFIED`, `TASK_UNKNOWN`, `DONE_NOT_VERIFIED`. 테스트 케이스를 쓰면 `RESOLVED_TESTS_WAIVED`·`DONE_TESTS_WAIVED`(충족된 케이스가 아니라 사유로 완료했고 아직 검증되거나 다시 전이되지 않음)와 `RESOLVED_THEN_FAILED`·`DONE_THEN_FAILED`(완료 뒤 게시된 결과에서 범위의 케이스가 실패하거나 오류)도 있습니다 |
| `ledger_stats` | 한 프로젝트(선택 `milestone` 필터) 또는 전체의 상태별·심각도별 건수이며, `milestone`을 주면 마일스톤 `readiness` 요약을 함께 반환합니다. `bucket`을 `day`로 주면 UTC 일별 신규 건수를 더합니다. `project`가 없으면 `projects_by_kind`에 주 구분별 프로젝트 수를 한 번씩 세고, 구분이 없으면 `unspecified`로 셉니다 |
| `ledger_projects` | 고정 `project` ID 또는 `display_name`에 포함된 문구로 프로젝트를 찾습니다. 응답의 `id`는 고정 ID, `code`는 항목 ID 접두사, `display_name`은 현재 표시명, `title`은 설명(`display_name`과 같으면 생략)입니다. `include_milestones=true`로 마일스톤 준비 현황 요약을 조회합니다(`include_inactive=true`로 `CLOSED`·`ARCHIVED` 포함). 프로젝트마다 `attributes`(속성 이름별 값, `kind`는 첫 코드가 주 구분), `tests_enabled`, `test_gate`가 있고, `include_attribute_defs=true`이면 정의 목록(`attribute_defs`)을 더합니다. 속성을 쓰는 MCP 도구는 없습니다 |
| `ledger_codes` | 공통코드 전체 한·영 정의를 조회합니다(도구 스키마에는 간결한 코드 라벨과 관계 방향만 표시). 폐기한 코드는 `include_inactive`를 주면 포함됩니다. 코드에는 값이 있는 속성 열(`attributes`)과 그룹이 정한 열 이름(`attribute_labels`)이 있습니다. `states`는 이슈·명세·작업·결정 기록·마일스톤·테스트 케이스의 상태를 두 언어 이름과 뜻, `closed`, 전이 규칙이 있으면 `next`와 함께 나열합니다. 상태는 공통코드가 아니라 제품이 고정한 값이며 첫 페이지에 함께 오고 `group`(예: `ISSUE_STATUS`)으로 거릅니다 |
| `ledger_adr` | 아키텍처 결정 기록 1건의 본문, 상태, `decided_at`, `supersedes`/`superseded_by`, 대체 `chain`(앞뒤로 각각 최대 50건이며 더 있으면 `chain_truncated`. 현재 유효한 결정 `current` 포함), 연결, 마일스톤(`milestone_id`와 `name`), 최근 5건 변경을 조회합니다 |
| `ledger_adrs` | 프로젝트의 아키텍처 결정 기록을 번호 내림차순으로 조회합니다. `status`는 `valid`(기본: `PROPOSED`와 `ACCEPTED`), `all` 또는 상태 하나이며, `query`는 ID·제목과 일치합니다 |
| `ledger_verifications` | 한 프로젝트(또는 전체 프로젝트)의 검증 기록과 생략 사유가 있는 완료를 최신 순으로 나열하고 종류별 건수를 셉니다. 대상, 대상 종류, `show`(`PASS`, `FAIL`, `RETRACTED`, `WAIVED`), 기록자, 기록 시각으로 거르며, `latest_only`는 대상마다 완료를 정하는 기록만 남깁니다 |
| `ledger_verification` | 검증 기록 하나의 대상, 번호 매긴 점검 항목, 증빙, 철회를 조회합니다 |
| `ledger_tests` | 프로젝트의 테스트 케이스를 조회합니다(`project`, `view`): `catalog`(`kind`, `state`, `priority`, `milestone`, `spec_id`, `tag`, `without_test`, `contains` 필터와 선택 마일스톤 `tally`), `case`(`id`로 케이스 하나의 모든 본문, 마일스톤과 명세, 그것을 확인하는 테스트 조회), `runs`, `run`(실행 하나의 결과, `unmet_only`), `gaps`(마일스톤 연결 케이스 중 미충족 케이스), `links`(기록 하나의 연결과, 이슈·작업이면 테스트 범위 안 케이스별 상태), `purposes`(확인된 목적과 각각을 확인하는 끝까지 도는 케이스), `coverage`(기록마다 얼마나 확인되었는지: `milestone`을 주면 그 이슈·명세·작업, 주지 않으면 결정 기록·작업 규칙·목적·발생 사례. `catalog`의 `unlinked=true`는 어느 기록에도 연결되지 않은 케이스를 나열), `tags`(프로젝트의 태그를 코드순으로, 각각의 이름·상태·버전과 함께) |
| `ledger_review_guidelines` | 한 프로젝트에서 `read`와 `verify` 권한이 함께 유효한 세션이 소유자의 검수 지침을 읽습니다(`part`, 1부터). `version`, `saved_at`, `part`, `parts`, `text`를 돌려주며, 한 부분은 최대 10,000자이고 쓴 그대로입니다. 지침이 없으면 `parts`가 0입니다 |
| `ledger_rules` | 프로젝트에 적용 중인 게시된 작업 규칙을 조회합니다(`project`, `format` `json` 또는 `markdown`, `lang` `ko` 또는 `en`, 선택 `since_rev`, `phase`, `role`, `include_text`). 현재 `rules_rev`, 정규 `rules_sha256`, `rules_enforce`와 정렬된 규칙 목록을 돌려줍니다 |

목록형 읽기 도구는 `max_rows`(1 이상, 기본 50)와 `cursor`를 받으며, 응답에 `truncated`와 `next_cursor`가 붙습니다. `ledger_search`의 `created_from`, `created_to`는 이슈, 명세, 작업에 적용됩니다.
연산, ID, 테스트, 결과처럼 호출 하나가 담는 항목의 수에는 제한이 없습니다. 요청 본문은
`ledger.mcp.max-request-size` 바이트까지이며([설정](installation.ko.md)), 더 큰 테스트나 결과 묶음은 파일로 보냅니다.

1.x의 `execute_sql_reader`와 `search_objects_reader` 도구는 제거되었으므로 위의 읽기 도구를 사용합니다.

모든 MCP 도구에서 `fields`로 `data` 안의 필요한 경로만 지정할 수 있습니다. 일괄 변경 전에
`ledger_get`에 `["items.id","items.state","items.version","not_found"]`를 지정하는 식입니다.
경로는 배열의 각 항목에 적용됩니다. `truncated`, `next_cursor`, `at_from`, `at_to`, `not_found`가 응답에 있으면 언제나 함께
반환되고, `chain_truncated`는 `chain`과 함께 반환됩니다. 답에 있을 수 없는 경로는 거절하며, `error.issues[].allowed`에 그 경로에서
답에 있는 가장 긴 앞부분 아래의 경로를 두 단계까지 담습니다.
`artifact_download_chunk`의 페이지에는 읽은 바이트 구간(`offsetBytes`, `size`, `totalBytes`)이 함께 반환됩니다.
클라이언트가 MCP `structuredContent`를 읽을 때는 `structured_only=true`로 중복 텍스트를 생략할 수 있습니다.
같은 사유로 여러 건을 변경할 때는 `ledger_batch`의 `default_reason`을 한 번만 지정하세요. 각 항목에서
`reason`으로 덮어쓸 수 있습니다. MCP로 받는 첨부 원문은 `artifact_download_chunk`에 필요한 바이트 범위를 지정하고 `["data","size","totalBytes"]`를 선택합니다(`data`는 Base64 페이지). `artifact_read`는 파일 내용을 돌려주지 않고 계획과 `downloadTicket`만 돌려줍니다.

`ledger_batch`의 `op=milestone`에서 마일스톤 등록에는 `milestone_create`, 이름·설명 수정과 순서 이동에는 `milestone_update` 권한이 필요합니다.
마일스톤 종료·보관·복원은 관리 웹의 소유자 전용 기능입니다. 기존 항목을 연결하거나 해제할 때는 유형별(`issue`, `spec`, `task`)로 `link_items` 또는 `unlink_items`를 지정하세요.

```json
{"op":"milestone","project_id":"studio","name":"Review 2","link_items":{"spec":["STUDIO-S-0001"],"task":["STUDIO-T-0001"]}}
```

`create=true`로 마일스톤을 등록하며, 새 마일스톤은 프로젝트 순서의 맨 뒤에 놓입니다. 기존 마일스톤은
`milestone_id`(`ledger_projects(include_milestones=true)`에서 조회, 이때 `name`을 주면 새 이름)나 현재 `name`으로
지정합니다. 다른 에이전트가 이름을 바꿔도 id는 그대로이므로 id를 알면 id를 쓰세요. 연결과 해제는 같은 프로젝트의
항목 ID를 받습니다. 항목 연결·해제에는 유형별로 `issue_update`, `spec_update`, `task_update` 권한과
`ACTIVE` 상태의 마일스톤이 필요합니다(`CLOSED`·`ARCHIVED` 마일스톤은 `MILESTONE_NOT_ACTIVE`로 거절됩니다). 사유는 작업의 `reason`
또는 배치의 `default_reason`으로 지정하세요. 새 항목을 만들며 바로 `ACTIVE` 마일스톤에 연결할 때는 `ledger_issue_save`,
`ledger_spec_save`, `ledger_task_save` 또는 `ledger_batch`의 `op=save`에 `milestone`이나 `milestone_id`(둘 다 주면 같은 마일스톤)를 지정합니다.

새 이름, 새 설명, 이동에는 `expected_version`도 필요합니다. `ledger_projects(include_milestones=true)`가 마일스톤과 함께
보여 주는 `version`을 넣습니다. 읽은 뒤에 다른 사람이 마일스톤을 바꾸었으면 `VERSION_CONFLICT`로 거절되므로 다시 읽고 새로
판단하세요. 응답에는 새 `version`이 담깁니다. 연결과 해제만 할 때는 판이 필요 없고 판이 바뀌지도 않으며, 다른 마일스톤을 옮기느라
자리가 밀린 마일스톤의 판도 그대로입니다.

```json
{"op":"milestone","project_id":"studio","milestone_id":"<id>","name":"Review 3","expected_version":4}
```

프로젝트의 마일스톤에는 순서(`sort_order`, 첫 마일스톤이 1)가 있습니다. 마일스톤을 옮기려면 `milestone_id`와 함께
`move_before_id`나 `move_after_id`(같은 프로젝트의 다른 마일스톤 id), `move_to`(`first` 또는 `last`) 중 정확히 하나를
지정합니다. 프로젝트 전체를 1..n으로 다시 매기며 응답에 새 `sort_order`가 담깁니다. 옮기기에는 `milestone_update`
권한이 필요하며 `CLOSED`·`ARCHIVED` 마일스톤도 옮길 수 있습니다.

```json
{"op":"milestone","project_id":"studio","milestone_id":"<id>","move_after_id":"<other id>","expected_version":5}
```

마일스톤 등록·이름 변경·설명 변경·이동은 각각 그 마일스톤의 이력 행 하나를 남깁니다(`ledger_history`의
`entity=milestone`). 이동으로 자리가 밀린 마일스톤에는 이력을 남기지 않습니다.

프로젝트 순서대로 나열한 활성 마일스톤 목록(각각 `milestone_id`, `version`, `sort_order`)과 미완료·전체 항목 건수(`open_issues`, `total_issues`, `open_specs`, `total_specs`, `open_tasks`, `total_tasks`)는
 `ledger_projects(project=..., include_milestones=true)`에서 조회합니다
(`include_inactive=true`로 `CLOSED`·`ARCHIVED` 마일스톤도 함께 조회). `closed_without_verification`은 `NOT_AN_ISSUE`나 `MERGED`로 닫은 연결된 이슈와
`CANCELLED`가 된 연결된 명세·작업의 수이며, `ledger_stats`도 마일스톤 하나를 지정하면 알려 줍니다. 준비 상태는 이 항목들을 끝난 것으로 셉니다. 아무도 검증하지는 않았습니다. 두 도구가 함께 주는 `open_earlier`는 이전 마일스톤의 미완료 이슈·명세·작업 가운데 이 마일스톤도 이후 마일스톤도 담지 않은 것의 수, 곧 남겨진 일입니다. 마일스톤 하나를 지정한 `ledger_stats`는 그 항목들을 `readiness.open_earlier_items`에 나열합니다. 각 항목에는 `entity`(`issue`, `spec`, `task`), `id`, `title`, `state`, `milestones`(그것을 담은 마일스톤 이름, 오래된 것부터)가 있고, 가장 오래된 마일스톤의 항목이 먼저 옵니다. 목록이 비면 생략합니다. 그 일은 끝내거나 뒤 마일스톤으로 옮겨야 합니다. 준비 현황과 차단 요인은 `ledger_stats`·`ledger_attention`에 `project`와 `milestone`을 지정해 확인하고,
여러 항목 유형을 한 번에 보려면 `ledger_search`에 `project`와 `milestone`을 지정하세요. `milestone`을 받는 모든
조회는 `milestone_id`도 받습니다. 프로젝트에 없는 마일스톤은 `NOT_FOUND`이며, 둘 다 주면 같은 마일스톤이어야 합니다.
ID를 알고 있으면 `ledger_get(include_details=true)`에서 연결된 마일스톤(이슈·명세·작업·ADR의 `milestones`는 각각 `milestone_id`와 `name`)을 함께 확인할 수 있습니다.

두 도구는 마일스톤 종료를 정하는 판정도 함께 주며, 관리 웹이 보여 주는 것과 같습니다. `readiness_state`(남은 항목, 충족되지 않은 테스트 케이스, 확인되지 않은 기록이 있으면 연결된 항목이 없어도 `BLOCKED`, 항목이 없고 충족되지 않은 것도 없으면 종료할 수 있는 `EMPTY`, 그 밖에는 `READY_TO_CLOSE`), `tests_unmet`(충족되지 않은 테스트 케이스 수. 프로젝트의 `tests_enabled`와 `test_gate`가 켜진 곳에서만 세며, 프로젝트의 뒤 마일스톤 중 종료하거나 보관한 것에서 충족된 케이스는 세지 않습니다), `unchecked_records`(확인되지도 면제되지도 않은 기록 수. 커버리지 막기가 켜져 있을 때만 세며, `ARCHIVED` 마일스톤과 항목이나 케이스가 아직 막는 동안에는 0입니다)입니다. 마일스톤 하나를 지정한 `ledger_stats`는 그 기록들을 `readiness.unchecked_items`에 `entity`, `id`, `standing`(`NO_CASE`, `FAILED`, `NOT_RUN`, `PARTIAL`)으로 나열하며, 기록마다 무엇이 있는지는 `ledger_tests view=coverage`로 봅니다. 마일스톤에서 충족되지 않았어도 프로젝트 순서상 뒤의 종료·보관 마일스톤에서 충족된 케이스는 앞 마일스톤의 종료를 막지 않습니다. `ledger_tests view=gaps`는 그런 케이스를 나열하지 않고, 마일스톤의 `tally`는 각 수를 그 마일스톤에서 실제로 일어난 대로 두고 그런 케이스 수를 `met_later`(0이면 생략)로 알려 주며 `satisfied`는 이를 충족으로 봅니다. 진행 중(`ACTIVE`)인 뒤 마일스톤은 세지 않으며, 이슈·작업의 완료 조건은 이 규칙을 쓰지 않습니다.

장부 항목 두 개 사이의 관계는 `ledger_link`로 관리합니다.

ID를 모르면 `ledger_search`, ID를 알면 `ledger_get`, 조치 대기 목록은 `ledger_attention`, 집계는 `ledger_stats`를 사용합니다.
`ledger_attention`에 `include_context=true`를 지정하면 제목·담당·수정 시각도 함께 반환합니다.
`ledger_whoami(project=...)`는 해당 프로젝트의 권한만 보여 줍니다. `can_verify_login`은 세션 전체 기준이며,
`ledger_review`에서 대상 프로젝트의 권한과 검수 독립성을 검사합니다.

공통코드가 바뀌면 서버가 `notifications/tools/list_changed`를 보내므로, 연결된 클라이언트는 재시작 없이 도구 정의를 다시 읽습니다. 다른 프로세스(관리 웹, `ledger-server-tool`)가
바꾼 내용은 `ledger.mcp.code-poll-interval` 안에 감지합니다. 새 도구는 서버가 시작될 때 등록됩니다. 알림은 세션의 수신용 스트림(`GET /mcp`)으로
보내며, 도구가 바뀔 때 수신용 스트림이 없던 세션은 스트림을 여는 즉시 알림을 받습니다.

`ledger_record_case`는 `issue_id`, `observation`(1자에서 4000자), `reason`을 받고, 선택으로 `evidence`, `source_quote`, `observed_at`(`Z` 또는 오프셋이 붙은 ISO-8601)을 받습니다.
`ledger_batch`에서는 같은 인자를 연산 `{"op": "record_case", ...}`에 넣습니다.

```json
{"issue_id": "WEB-I-0007", "observation": "checkout returns 500 for a gift card",
 "source_quote": "I can't pay with my gift card",
 "observed_at": "2026-11-05T10:00:00Z", "reason": "second report of the same failure"}
```

### 도구 설명 판본

`tools/list`의 모든 도구 설명은 서버 판본을 대괄호로 묶은 표기(예: `[Veridger 18.4.3]`)로 시작하고, 서버 지침에도 같은 판본이 적혀
있습니다. 도구 설명의 판본이 지침의 판본과 다르면 낡은 정의입니다(서버를 갱신하기 전에 도구를 불러온 클라이언트). 다시 연결하거나 새 세션을 여세요.

표기는 빌드 판본입니다. 서버(`ToolCatalog`)가 모든 설명 앞에 붙이므로 설명에 직접 쓰지 않고, 도구마다 판본을 선언하지도 않습니다. 공통 코드
변경으로 도구를 다시 등록해도 표기는 유지됩니다. 표기는 클라이언트가 어느 판본의 정의를 가졌는지 알려 줄 뿐, 누군가 설명을 다시 읽었다는 뜻은 아닙니다.

### 설명 검토 게이트

도구 설명 검토의 유일한 게이트는 SHA-256 지문입니다. 도구마다 하나, 모든 도구가 제공받는 스키마의 중앙 처리에 하나가 있습니다. 각 MCP 도구는 단일 도구 전용 `ToolAdapter` 클래스로 분리되어 있으며,
`ledger-mcp-server/src/test/resources/tool-description-fingerprints.properties`에 도구 이름 순서로 `<tool>=<fingerprint>` 한 줄씩 지문을
고정합니다. 지문은 모델이 읽는 문구가 아니므로 메시지 번들(`messages/mcp.properties`, `messages/mcp_ko.properties`)에 두지 않고, 시험만
이 파일을 읽습니다. 지문은 도구 클래스 소스(줄바꿈 정규화)와 그 도구가 닿는 입출력 계약, 즉 파라미터, 노출하는 레코드·열거형·봉인 타입과 그
위의 모든 런타임 어노테이션(값의 직렬화·역직렬화 방식을 바꾸는 Jackson 어노테이션 포함)을 함께 해시합니다.

클라이언트가 받는 스키마는 모든 도구에 똑같이 적용되는 처리도 거칩니다. `ToolCatalog`와 `SchemaDocument`가 입력 스키마의 모든 객체를
닫고, 선택값과 공통 코드를 열거형으로 바꾸고(도구가 다른 표기도 받는 선택값은 예시로 넣고), 응답 옵션을 더하고, 출력을 결과 봉투로 감쌉니다. 이 중앙 처리에는 같은 파일의
`catalog.schemaProcessing` 지문 하나가 따로 있습니다. 이 지문은 `org.veridger.mcp.catalog`와 `org.veridger.mcp.reflection`
패키지의 소스(공통 코드 변경을 알아채는 폴러 제외)와, 기본 스키마를 만드는 `gradle/libs.versions.toml`의 Spring AI·MCP SDK·Jackson 판을
해시합니다. 이것이 바뀌면 모든 도구의 설명을 제공되는 스키마와 대조해 읽을 때까지 그 시험이 실패합니다.

| | 판본 표기 | 지문 |
|---|---|---|
| 출처 | `ToolCatalog`가 붙이는 빌드 판본 | `tool-description-fingerprints.properties`의 `<tool>`과 `catalog.schemaProcessing` |
| 바뀌는 때 | 릴리스마다 | 도구 클래스나 그 입출력 계약이 바뀔 때, 그리고 모든 도구에 대해 한꺼번에, 제공 스키마의 중앙 처리가 바뀔 때 |
| 보장하는 것 | 클라이언트가 낡은 정의와 현재 정의를 구별 | 바뀐 도구는 새 계약과 대조해 설명을 읽기 전까지 시험이 실패 |
| 보장하지 않는 것 | 설명을 다시 읽었다는 사실 | 도구 뒤 서비스만 바뀐 경우나 열거형을 채우는 활성 공통 코드가 바뀐 경우에도 설명이 여전히 맞는다는 사실 |

도구 클래스나 그 도구가 노출하는 타입이 바뀌면 그 도구의 지문 시험만 실패하며, 실패 메시지는 새 해시를 출력하지 않습니다.
`./gradlew :ledger-mcp-server:inspectToolDescription -Ptool=<name>`으로 영문·한글 설명을 실제 입출력 계약과 나란히 읽고, 맞지 않는 설명을
고친 뒤 지문 파일의 `<tool>` 줄을 갱신합니다. 설명 문구만 고치는 것은 그 자체가 검토이므로 지문을 바꾸지 않습니다. 릴리스마다 빌드 판본만
올리고 도구별로 할 일은 없습니다. 표기는 빌드를 따라가고, 지문 시험이 실패한 도구만 검토합니다.

## 검증 기록

검증 기록은 작업을 어떻게 점검했는지 남깁니다. 코드, 원고, 영상 어느 분야에도 맞는 형식입니다. `method_summary`(방법),
번호가 매겨지는 점검 항목 하나 이상(`what`, `how`, `expected`, `actual`, `outcome` `PASS`·`FAIL`·`NA`), `result`(`PASS` 또는
`FAIL`), 점검 시각(`performed_at`, 기본값 지금), `environment`(환경), 본인이 올린 확정 증빙 첨부(`attachment_ids`)를
담습니다. 기록 하나는 한 프로젝트의 이슈·명세·작업 여러 개(`targets`)에 대한 것일 수 있습니다. 실패한 항목이 있으면
`result` `PASS`는 거절됩니다(`VERDICT_CONTRADICTS_ITEMS`). 통과한 항목만 있어도 `FAIL`은 쓸 수 있습니다. ID는
`<PROJECT_CODE>-VER-NNNN`입니다.

```json
{"project_id": "studio", "targets": [{"entity": "task", "id": "STUDIO-T-0012"}],
 "method_summary": "Proofread chapter 3 against the house style guide, second pass.",
 "items": [{"what": "spelling", "how": "read aloud", "expected": "no errors", "actual": "2 found, fixed", "outcome": "PASS"},
           {"what": "citations", "expected": "all resolve", "actual": "all resolve", "outcome": "PASS"}],
 "result": "PASS", "environment": "printed proof", "reason": "second proofreading pass of chapter 3"}
```

기록은 바뀌지 않습니다. 다시 점검하면 새 기록을 남깁니다. 잘못 쓴 기록은 그 `CREATE` 이력 행(응답의 `history_id`)에
`ledger_correct`를 써서 철회합니다. 철회된 기록은 계속 읽힙니다. 철회된 통과 기록은 더는 반영되지 않습니다. 실패 기록을
철회해도 그 전의 통과가 되살아나지 않으며, 새로 통과한 기록이 필요합니다.

프로젝트가 검증 기록을 요구하면(`ledger_projects`의 `verification_required`, 기본값 켬) 이슈를 `RESOLVED`로, 작업을
`COMPLETED`로 옮기려면 그 이슈·작업의 최신 기록(철회된 통과는 제외)이 통과했고 검수자의 마지막 재작업 반려보다 새것이어야
합니다. `ledger_transition`, `mark_done=true`(기본값 `false`)를 준 `ledger_record_deliverable`, `ledger_batch` 안의 두 연산, 관리
웹의 소유자 전이에 모두 같은 규칙이 적용됩니다. 그렇지 않으면 `VERIFICATION_REQUIRED`로 거절됩니다. 이런 기록 없이
완료하는 것은 소유자가 관리 웹에서 사유를 적을 때만 됩니다. 사유는 완료와 함께 기록되고 검수자가 보도록 `ledger_verifications`
(`show=WAIVED`)에 나열됩니다. 명세는 검사하지 않습니다. 검수자의 `VERIFIED`, 반려 되돌리기, 규칙이 켜지기 전에 이미
완료된 항목에는 영향이 없습니다. `ledger_batch`에서 같은 대상의 전이보다 앞선 `op=record_verification`은 그 완료에
반영됩니다.

프로젝트가 테스트 케이스를 쓰고 테스트 게이트가 켜져 있으면(`ledger_projects`의 `tests_enabled`와 `test_gate`) 이슈·작업의
같은 완료에는 테스트 범위(연결, `op=test_link`)도 필요합니다. 범위에는 범위 마일스톤에 활성 상태로 연결된 케이스가 하나 이상 있고, 그 케이스가 모두 충족돼야
합니다. 케이스 연결 시점(`linked_seq`) 및 검수자의 마지막 재작업 반려 뒤에 게시된 결과로 통과한 케이스만 충족으로 봅니다. 그렇지 않으면
(이슈·작업에 테스트 범위가 없을 때도) `TESTS_INCOMPLETE`로 거절됩니다. 조사, 문서, 설치처럼 케이스가 없는 일은 `tests_waived_reason`을 주고 완료하며, 검수자가 그 사유를 판단합니다. 충족되지 않은 케이스가 있으면 사유를 주어도 거절되고, 소유자만 관리 웹에서 사유를 적고 완료할 수 있습니다. 은퇴한 지정 케이스는 세지 않으며, 범위가 은퇴한 케이스만 지정하는 일은 `tests_waived_reason`을 주고 완료하며, 범위 밖의 지정 케이스가 은퇴하면 `dropped_cases`에 보입니다. 사유는 판단 당시의 집계와
함께 남고, 검수자가 검증하거나 다시 전이할 때까지 `ledger_attention`에 `RESOLVED_TESTS_WAIVED` 또는
`DONE_TESTS_WAIVED`로 나옵니다. 완료 뒤에 게시된 결과에서 범위의 케이스가 실패하면, 이후
결과가 그 케이스를 충족할 때까지 `RESOLVED_THEN_FAILED` 또는 `DONE_THEN_FAILED`로 나옵니다. 두 게이트는 따로라서 소유자가 두 사유를 모두 적어야 할 수 있습니다. 사유가 케이스를 충족시키지는 않으므로,
충족되지 않은 활성 연결 케이스가 있는 마일스톤은 `BLOCKED`로 남고
종료되지 않습니다. 확인하던 기능을 없앤 경우처럼 케이스가 더 필요하지 않으면, 충족 여부와 관계없이 사용을 중지하거나(`ledger_test_case_save`의 `state=RETIRED`) 마일스톤에서 뺍니다(`ledger_link`의 `test_case_milestone`, `remove=true`). 그러면 집계와 테스트 범위에서 빠지고, 작성자와 사유가 이력에 남습니다. 범위의 연결(`op=test_link`)이나 케이스의 태그를 바꾸거나, 테스트를 소스에서 끄고 동기화해도 똑같이 빠집니다. 충족되지 않은 채 열린 일이나 마일스톤에서 빠진 케이스는 다시 들어올 때까지 계속 보입니다. `ledger_issue`와 `ledger_task`는 `dropped_cases`에, 관리 웹은 이슈, 작업, 마일스톤 화면에 누가 언제 왜 뺐는지와 함께 보여 줍니다. 검수자는 빠진 것이 타당한지 판단하고, 케이스가 다시 필요하면 일을 반려합니다. 반려하면서 `cases_to_return`에 다시 넣을 케이스를 지정하면, 테스트 게이트가 켜져 있든 꺼져 있든 각 케이스가 범위에 돌아와 충족될 때까지 일을 완료할 수 없습니다(`CASES_NOT_RETURNED`). 지정한 케이스는 `ledger_issue`, `ledger_task`와 관리 웹의 화면에 보입니다. 그 일에 참여하지 않은 검수자는 반려에 `ledger_review_correct`를 써서 지정을 모두 거두거나 `cases`에 준 것만 거둡니다. 반려를 되돌려도 지정이 거두어지고, 소유자는 이슈나 작업 화면에서 거둡니다. 케이스가 마일스톤 집계에 다시 들어오면(재활성화, 다시 켬, 다시 연결) 그 뒤에 게시된 결과만 세므로, 새 결과가 올 때까지 미실행입니다. 결과는 케이스의 번호에 속하므로, 번호를 적은 테스트의 이름이나 위치가 바뀌어도, 다른 테스트가 그 번호를 넘겨받아도 유지됩니다. `ledger_test_sync`는 케이스의 본문을 바꾸지 않습니다. `ledger_test_case_save`는 뺀 필드를 그대로 두고, `""`(태그는 `[]`)로 선택 필드를 비웁니다.

**어떤 기록이 확인되는가.** 테스트케이스는 `ledger_batch`의 `op=test_link`(`entity`, `id`, `action`은 `add`, `remove`, `carry`, `move`)로 그것이 확인하는 기록에 연결합니다. 대상은 이슈, 작업, 명세, 결정 기록, 작업 규칙, 목적, 발생 사례입니다. 이슈·작업의 연결은 그 마일스톤의 케이스를 읽어 테스트 범위가 되고, 그 밖의 기록의 연결은 케이스 하나를 가리킵니다. `action`의 `move`에 `milestone`이나 `milestone_id`를 주면 이슈·작업의 범위 전체를 그 기록의 다른 활성 마일스톤으로 옮깁니다. 옮기기 전 마일스톤에서 이미 빠진 기록도 됩니다. 그 기록이 아직 들어 있는 옮기기 전 마일스톤은 활성이어야 하며, 같은 마일스톤으로 옮기면 `NOTHING_CHANGES`, 연결이 없으면 `NOT_FOUND`입니다. 답은 옮긴 연결 수를 `links`로 줍니다. 새 마일스톤에 없는 케이스(`dropped`)와 은퇴한 케이스(`retired`)는 답과 이력에 남고, 검수자는 `dropped_cases`로 봅니다. 기록의 항목은 본문의 최상위 목록 항목이며, 명세는 인수 기준, 작업은 성공 조건이 그 본문입니다. 연결은 확인하는 항목을 `item`(번호)으로 지정합니다. 항목이 고쳐지면 연결은 남고 다시 확인할 것으로 표시되며(`recheck`), `action`의 `carry`와 `link_no`로 지금 확인하는 항목을 가리키게 하면 표시가 풀리고 새 항목이 옛 항목을 뺀 저장 전에 본문에 없었다면 옛 항목은 본문에서 빠진 것으로 치지 않습니다. 항목이 본문에서 빠지면 `ledger_spec`과 `ledger_task`가 `dropped_items`에 보여 줍니다. 명세나 작업을 반려하는 검수자는 `items_to_return`으로 되돌아와야 할 항목을 지정할 수 있으며, 각 항목이 본문에 다시 있고 거기에 케이스가 연결되어야 완료되며(`ITEMS_NOT_RETURNED`), 작업은 그 케이스가 테스트 범위에서 충족되기도 해야 합니다. 명세의 케이스가 통과했는지는 이 검사가 아니라 `coverage_gate`가 판정합니다. `ledger_tests`의 `view=coverage`는 기록마다 완료 때와 같은 방식으로 계산한 상태 하나를 줍니다. `WAIVED`(완료가 면제한 모든 마일스톤에서), `NO_CASE`(케이스나 케이스를 고르는 규칙에 대한 연결이 없거나 연결이 은퇴한 케이스만 지정하고, 테스트 범위에도 케이스가 없음), `FAILED`, `NOT_RUN`(실행하지 않았거나 건너뛴 케이스가 있거나, 연결은 있는데 세는 케이스가 없음. 케이스가 모두 은퇴·비활성이거나 마일스톤 밖이거나, 규칙이 고르는 케이스가 없는 경우), `PARTIAL`(케이스 없는 항목, 바뀐 항목을 가리키는 연결, 본문에서 빠진 항목이 있음), `CONFIRMED`, `CONFIRMED_UNSPLIT`(항목이 없는 기록) 중 하나입니다. 검수자가 이슈·명세·작업을 마지막으로 반려하기 전의 결과는 세지 않으며, `returned_results`는 그 때문에 최신 결과를 뺀 케이스의 수를 기록별·종류별로 줍니다. `view=case`의 `checks`는 그 케이스를 연결한 기록과, 테스트 범위에 그 케이스가 든 이슈·작업입니다. 이 조회는 `milestone`을 주면 그 이슈·명세·작업을, 주지 않으면 연결이 있든 없든 프로젝트의 모든 결정 기록, 적용 중인 작업 규칙, 목적, 발생 사례를 나열합니다. 취소·병합되었거나 이슈가 아닌 기록과 그 발생 사례, 거절·대체·폐기된 결정 기록, 은퇴한 목적, 연결은 있지만 더는 적용되지 않는 작업 규칙은 따로 셉니다. `view=case`의 `indirect_checks`에는 호출자가 읽을 수 있는 프로젝트의 기록만 나옵니다. 한 기록을 따라가려면 그 `id`로 `view=links`를 읽고 케이스마다 `view=case`를 읽습니다. `view=case`는 프로젝트에서 가장 최근에 게시된, 건너뜀이 아닌 그 케이스의 결과 `last_result`(결과, 실행, 실행이 알린 커밋, `published_at`)를 주고, `view=links`는 기록이 가리키는 케이스마다 같은 것을 `last_results`로 줍니다. `view=links`의 항목에는 `standing`(`MET`, `FAILED`, `NOT_RUN`, `NO_CASE`)이 있으며, 기록이 든 마일스톤마다 읽어 가장 나쁜 것을 따릅니다. `deliverable_ref`가 커밋인 코드 변경에는 `evidence_runs`(그 커밋에서 낸 게시된 실행과 거기서 기록의 케이스가 낸 결과)가, 검증 기록의 대상마다 `last_results`(기록한 때까지 게시된, 그 대상 케이스의 마지막 결과)가 붙습니다. 제품의 목적은 따로 된 기록(`<CODE>-P-NNNN`)입니다. 에이전트는 `op=purpose`로 제안하고, 확인·거절·은퇴는 소유자만 관리 웹에서 합니다. `view=purposes`는 확인된 목적마다 끝까지 도는 케이스를 보여 줍니다. 프로젝트 속성 `coverage_gate`를 켜면(기본은 꺼짐) 이슈의 해결과 명세·작업의 완료는 각 마일스톤에서 `CONFIRMED`, `CONFIRMED_UNSPLIT`, `WAIVED`일 때만 되고(`COVERAGE_INCOMPLETE`), 마일스톤은 모든 기록이 그럴 때만 종료됩니다.

**응답의 코드 커버리지.** 게시된 실행에 코드 커버리지([코드 커버리지](administration.ko.md#코드-커버리지))가 있으면 `view=runs`와 `view=run`의 그 실행에 `coverage`가 붙습니다. `commit`, `lines_total`, `lines_covered`, `lines_percent`, `branches_total`, `branches_covered`, `branches_percent`입니다. 백분율은 소수 첫째 자리까지이며 내림하고, 분기가 없으면 `branches_percent`는 생략합니다. `view=runs`의 응답에는 마일스톤의 `coverage`도 있습니다. `standing`(`MET`, `NOT_MET`, 프로젝트에 최저선이 있는데 커버리지를 보고한 실행이 없으면 `NOT_REPORTED`, 최저선이 없으면 `NO_MINIMUM`), 프로젝트의 최저선(`lines_minimum`, `branches_minimum`, 정하지 않은 것은 생략), 커버리지를 보고한 가장 최근의 게시된 실행에서 가져온 `run_id`와 `latest`입니다. `previous`는 커버리지가 있는 가장 가까운 이전 마일스톤의 것(`milestone_id`, `milestone`, `run_id`, `coverage`)과 최근 값이 그보다 몇 퍼센트포인트 달라졌는지(`lines_change`, `branches_change`)를 줍니다. 커버리지를 보고한 실행이 없고 프로젝트에 최저선도 없으면 마일스톤의 `coverage`는 생략합니다. 이 상태는 어떤 완료도 막지 않습니다.

테스트 케이스의 태그는 프로젝트에 속합니다. `ledger_batch`의 `op=test_tag`로 `code`(`^[A-Z][A-Z0-9_]{0,31}$`)와 `name`(200자 이하)을 주어 만들고, 이름을 바꾸고, 사용을 중지하고, 다시 사용합니다. 뒤의 세 가지에는 `ledger_tests(view=tags)`가 주는 `expected_version`이 필요합니다. 코드는 바뀌지 않으며, 같은 프로젝트에 이름이 같은 태그는 둘 수 없습니다. 케이스의 이력에는 태그의 이름을 쉼표로 이어 적으며, 쉼표나 큰따옴표가 든 이름은 큰따옴표로 묶습니다. 케이스의 `tags`와 `TAG` 선택자의 `pattern`에는 코드를 씁니다. 프로젝트에 없는 코드나 사용 중지된 태그의 코드는 `CODE_INVALID`로 거절하고 쓸 수 있는 코드를 알려 줍니다. 사용 중지된 태그는 이미 붙어 있는 케이스와 선택자에 그대로 남습니다.

## 프로젝트 권한

권한은 현재 호스트 세션과 프로젝트에 적용합니다. 생성과 수정에는 각각 권한을 부여합니다. 프로젝트 설정, 마일스톤 종료·보관·복원, 세션 권한 부여와 회수는 소유자 관리 기능입니다.

소유자는 세부 권한을 하나씩 고르거나 프리셋에서 시작해 부여합니다. 제품은 프리셋 세 개를 제공합니다. **조회**(`read`), **작성**(`verify`, `rule_propose`, `rule_publish`를 뺀 모든 권한), **검수**(`read`, `issue_create`, `verification_record`, `verify`)입니다. `rule_propose`와 `rule_publish`는 어느 프리셋에도 없습니다.

| 권한 | 허용되는 작업 |
|---|---|
| `read` | MCP 읽기 도구(OAuth 세션의 경우 MCP 리소스·프롬프트 포함)로 프로젝트와 이슈·명세·작업·결정 기록·검증·테스트·이력·통계·작업 규칙·연결 첨부를 조회합니다. 쓰기·검수 권한만으로는 조회할 수 없습니다. |
| `issue_create` | `ledger_issue_save`로 새 이슈를 등록합니다. |
| `issue_update` | 이슈 내용·작성자 상태를 바꾸고, 관찰 사례를 추가하거나 작업·다른 이슈·마일스톤 연결을 관리합니다. |
| `spec_create` | `ledger_spec_save`로 새 명세를 등록합니다. |
| `spec_update` | 명세 내용·작성자 상태를 바꾸거나 프로젝트를 옮기고, 이슈·작업·마일스톤 연결을 관리합니다. |
| `task_create` | `ledger_task_save`로 새 작업을 등록합니다. |
| `task_update` | 작업 내용·작성자 상태를 바꾸거나 프로젝트를 옮기고, 작성자 완료 보고를 철회하거나 마일스톤 연결을 관리합니다. |
| `deliverable_create` | 새 산출물을 등록합니다. `mark_done=true`로 이슈 해결이나 명세·작업 완료를 보고할 수 있으며, 이때 대상의 `issue_update`, `spec_update`, `task_update`도 필요합니다. |
| `deliverable_update` | 기존 산출물의 점검 정보나 감사 이력을 정정합니다. 대상의 상태는 유지됩니다. |
| `verification_record` | `ledger_record_verification`으로 검증을 기록하거나 `ledger_correct`로 철회합니다. |
| `milestone_create` | 일괄 요청의 `milestone` 연산으로 새 마일스톤을 등록합니다. |
| `milestone_update` | 마일스톤의 이름과 설명을 바꾸거나 프로젝트 안의 순서를 옮깁니다. |
| `adr_create` | `ledger_adr_save`로 아키텍처 결정 기록을 제안합니다. |
| `adr_update` | 제안된 기록을 수정하고, 결정(승인·반려)하고, 승인된 기록을 대체·폐기하며, 연결을 관리합니다. 바로 결정된 기록, 다른 기록을 대체하는 기록, 연결이 있는 기록을 만들 때도 `adr_update`가 필요합니다. |
| `verify` | 독립 판정, 재작업 반려, 판정 철회나 검수 이력 정정을 기록합니다. 검증 기록(`verification_record`)은 점검한 사람이 어떻게 점검했는지 남기는 기록이며 판정이 아닙니다. |
| `test_sync` | 테스트 케이스를 만들거나 고치고(`ledger_test_case_save`, `op=test_case_save`), 케이스를 점검하는 테스트를 동기화하며(`ledger_test_sync`), 케이스와 마일스톤(`ledger_link` `test_case_milestone`) 연결하거나 해제하고, 프로젝트의 태그를 관리합니다(`op=test_tag`). |
| `test_upload` | `ledger_test_results`로 테스트 결과 실행을 기록하고 게시합니다. |
| `test_scope` | 테스트케이스를 그것이 확인하는 기록에 연결합니다(`op=test_link`). |
| `rule_propose` | `ledger_rule_propose`로 작업 규칙 추가·수정·폐기를 제안합니다. 제안은 검토 대기 상태로만 남고 직접 게시되지 않으며, 결과는 `ledger_rule_drafts`로 봅니다. |
| `rule_publish` | `ledger_reviewer` 채널로 프로젝트 자체 규칙 세트의 초안 조회(`ledger_rule_drafts`), 제안 결정(`ledger_rule_decide`), 초안 게시(`ledger_rules_publish`)를 수행합니다. 공유·전체 프로젝트 세트는 다룰 수 없으며 전담 검토 세션에 단독으로 부여하는 것을 권장합니다. |

프로젝트가 다른 두 항목을 연결할 때는 관계에 해당하는 수정 권한을 양쪽 프로젝트에서 확인합니다. 항목을 옮길 때도 해당 유형의 수정 권한을 양쪽에서 확인합니다. 이슈 병합은 양쪽의 `issue_update`가 필요하며, 원본이 검증 상태이면 판정 철회에 원본 프로젝트의 `verify`도 필요합니다. 기존 항목을 마일스톤에 연결할 때는 해당 항목의 수정 권한을 확인합니다. 일괄 요청의 개별 연산에도 같은 규칙이 적용됩니다.

| 검수 상황 | 도구와 필요한 권한 |
|---|---|
| 이슈 `RESOLVED → VERIFIED`, 명세·작업 `COMPLETED → VERIFIED` | `ledger_review`에 `verify`, 근거, 독립 세션이 필요합니다. 이슈는 산출물도 필요합니다. |
| 이슈 `RESOLVED → OPEN`, 명세·작업 `COMPLETED → ACTIVE`로 재작업 반려 | `ledger_review`에 `verify`, 근거, 독립 세션이 필요합니다. |
| 반려 뒤 검수자 외에는 아무도 기록을 바꾸지 않은 동안 자신의 반려 번복: 이슈 `OPEN → RESOLVED` 또는 `OPEN → VERIFIED`, 명세·작업 `ACTIVE → COMPLETED` 또는 `ACTIVE → VERIFIED` | `ledger_review`에 `verify`, 근거, 독립 세션이 필요하며 반려와 같은 규칙입니다. 이력 행은 검수 결정입니다. 검수자 외의 편집·상태 변경·정정·산출물·관측 사례가 있으면 번복할 수 없고 작업자가 다시 보고해야 하며, 그 외에 `OPEN`·`ACTIVE`는 `VERIFIED`로 갈 수 없습니다. |
| 작업 `VERIFIED → ACTIVE`와 같은 판정 철회 | `ledger_review`에 `verify`와 근거가 필요합니다. |
| 판정 철회와 함께 명세·작업 취소 또는 이슈 기각·분쟁 | `ledger_review`에 `verify`, 해당 항목의 수정 권한, 근거가 필요합니다. |
| `VERIFIED` 이슈를 다른 이슈에 병합 | 두 단계입니다. 검수자가 `ledger_review`에 `verify`와 근거로 이슈를 `OPEN`으로 되돌립니다. 그다음 `ledger_transition`에 `to` `MERGED`와 `merged_into`를 주어 병합하며, 양쪽 프로젝트의 `issue_update`가 필요합니다. `ledger_review`는 병합 대상을 받지 않아 병합할 수 없습니다. |
| 이슈의 작업 착수, `OPEN → ACTIVE`(`ACTIVE`는 `OPEN`에서만 들어갑니다) | `ledger_transition`에 `issue_update`가 필요합니다. |
| 작성자가 검수 전 보고를 철회 | `ledger_transition`에 해당 항목의 수정 권한이 필요합니다. |
| 잘못 적힌 이력에 정정 기록 추가 | 작성자 이력은 `ledger_correct`와 항목 또는 관계의 수정 권한, 검수 이력은 `ledger_review_correct`와 `verify`가 필요합니다. |

현재 상태, 목표 상태, 호출 도구를 기준으로 적용할 권한을 판정합니다. 일반 작업 수정에는 `task_update`를 사용합니다. 장부 조회에는 호출자 신원(클라이언트 훅 또는 OAuth 세션)과 접근 대상 프로젝트의 활성 `read` 권한이 필요하며, 프로젝트 권한 없이 호출할 수 있는 도구는 `ledger_whoami`뿐입니다. 첨부 도구의 권한은 아래에서 확인할 수 있습니다.

| 거절 사례 | 오류 |
|---|---|
| 생성 권한으로 기존 항목을 수정하거나 수정 권한으로 새 항목을 등록 | `SESSION_NOT_GRANTED`와 필요한 권한 |
| `verify`만 가진 검수자가 담당자를 지정하거나 일반 작성자 상태를 변경 | `SESSION_NOT_GRANTED`와 해당 항목의 수정 권한 |
| 세션에 활성 권한이 하나도 없는 프로젝트의 항목을 ID로 지정해 쓰기 | `NOT_FOUND`. 없는 ID일 때와 똑같습니다 |
| 세션에 활성 권한이 하나도 없는 프로젝트를 지정해 쓰기(프로젝트가 있든 없든) | `SESSION_NOT_GRANTED` |
| 다른 프로젝트의 기록이 가진 ID로 명세나 작업을 만드는데 세션이 그 프로젝트를 읽을 수 없음 | `ID_PREFIX_MISMATCH`. 다른 프로젝트의 번호 형식 ID일 때와 같습니다 |
| `ledger_transition`에 `VERIFIED`를 목표 상태로 지정 | `VALIDATION_FAILED` |
| 작성자 연산으로 기존 검증 상태를 되돌림 | `VERIFY_NEEDS_REVIEWER_LOGIN` |
| 작업에 참여한 세션이 해당 보고를 승인 또는 반려 | `SAME_SESSION` |
| 새 산출물 또는 파일 근거 참조에 확정 `attachment_id`가 없음 | `VALIDATION_FAILED` (`attachment_id`) |
| 근거가 필요한 상태 전이에서 상태 규칙에 전달된 근거가 비어 있음 | `EVIDENCE_REQUIRED` |

이슈를 등록만 한 세션도 다른 세션이 해결한 이슈를 검증할 수 있습니다. 담당자, 착수한(`ACTIVE`로 옮긴) 세션, 이슈를 편집하거나 해결한 세션, 사례나 산출물을 기록하거나 산출물을 수정한 세션은 해당 이슈의 독립 검토를 맡을 수 없습니다.

## 아키텍처 결정 기록

아키텍처 결정 기록(ADR)은 프로젝트의 결정 하나를 배경, 결정, 대안, 결과로 남깁니다. ID `<PROJECT_CODE>-ADR-NNNN`은 서버가 부여하며, 기록은 다른 프로젝트로 옮겨지지 않습니다.

| 상태 | 이동할 수 있는 상태 | 뜻 |
|---|---|---|
| `PROPOSED` | `ACCEPTED`, `REJECTED` | 작성되어 검토 중이며, 제목과 본문을 바꿀 수 있습니다 |
| `ACCEPTED` | `SUPERSEDED`, `DEPRECATED` | 유효한 결정입니다. 제목과 본문은 다시 바뀌지 않습니다(`ADR_DECIDED`) |
| `REJECTED` | 없음 | 채택하지 않은 결정이며, 다시 열리지 않습니다 |
| `SUPERSEDED` | 없음 | `superseded_by`의 승인된 기록으로 대체되었습니다 |
| `DEPRECATED` | 없음 | 대체 없이 폐기되었습니다 |

- 기록을 결정하면(`ACCEPTED` 또는 `REJECTED`) 서버 시각이 `decided_at`으로 남습니다.
- 결정을 바꾸려면 새 기록을 `supersedes=[<old IDs>]`로 승인하거나, 이전 기록을 `superseded_by=<accepted ID>`로 `SUPERSEDED`로 옮깁니다. 어느 호출이든 두 기록과 그 이력을 한 트랜잭션에서 씁니다. 같은 프로젝트의 `ACCEPTED` 기록만, `ACCEPTED` 기록으로만 대체할 수 있습니다. 이미 대체된 기록은 `ADR_NOT_ACCEPTED`로 거절되므로, 기록은 한 번만 대체되고 체인이 스스로 닫히지 않습니다.
- 같은 프로젝트의 이슈·명세·작업, 그리고 마일스톤(`kind`가 `milestone`, `id`는 `milestone_id` 또는 마일스톤 이름) 연결은 상태와 무관하게 추가하거나 `remove=true`로 제거할 수 있습니다.
- 소유자는 관리 웹에서도 기록을 승인·반려·폐기할 수 있습니다. 기록 작성과 대체는 에이전트가 합니다.
- `ledger_get`, `ledger_search`(`kinds=["adr"]`), `ledger_history`(기록은 `entity=adr`, 연결은 `adr_link`)가 기록을 포함합니다.
- `ledger_correct`로 기록이나 그 연결의 이력 행에 오류를 표시하려면 기록이 속한 프로젝트의 `adr_update`가 필요합니다. 기록 자체는 바뀌지 않습니다.

## 작업 규칙

프로젝트의 적용 작업 규칙은 연결된 전체 프로젝트(`all-projects`) 세트, 공유 세트, 프로젝트 자체 세트를 합쳐 정규 SHA-256 다이제스트(`rules_sha256`)가 붙은 불변 개정(`rules_rev`)으로 관리합니다.

- **전달과 조회.** `ledger_rules`를 `json` 또는 `markdown` 형식으로 호출합니다(선택 필터: `since_rev`, `phase` — `GENERAL`, `BEFORE_COMPLETE`, `BEFORE_REVIEW`, `BEFORE_RELEASE` — `role`, `include_text`). 프로젝트의 활성 `read` 권한을 가진 OAuth MCP 클라이언트는 리소스 템플릿 `veridger://projects/{id}/rules`(`text/markdown`)를 읽거나 프롬프트 `work_rules`를 호출할 수도 있습니다(정적 토큰 세션은 클라이언트 훅과 함께 `ledger_rules`를 사용합니다). 호출 세션이 아직 확인하지 않은 게시 규칙이 프로젝트에 있으면 쓰기 응답(멱등 재응답 포함)에 간결한 `rules_notice`가 함께 붙습니다. 이 조회가 실패하면 커밋된 쓰기를 안내 없이 응답합니다.
- **확인과 집행(`rules_enforce`).** 프로젝트마다 `rules_enforce`를 `NONE`, `ACK`, `CHECK` 중 하나로 정합니다. 값을 정하지 않은 프로젝트에는 프로젝트 속성 정의의 기본값이 그대로 적용됩니다(처음에는 `NONE`이며, 그런 프로젝트 가운데 `verification_required`가 꺼진 곳이 있으면 기본값을 `CHECK`로 바꿀 수 없습니다).
  - `NONE`: 규칙 전달과 알림만 제공하며 쓰기를 막지 않습니다.
  - `ACK`: 세션이 현재 `rules_rev`와 `rules_sha256`으로 `ledger_rules_ack`를 호출할 때까지 다른 작성자 쓰기가 `RULES_NOT_ACKNOWLEDGED`로 거부됩니다(오래된 개정이나 해시는 `RULES_REV_MISMATCH`).
  - `CHECK`: `verification_required`가 켜져 있어야 합니다(`verification_required`가 꺼진 상태에서는 `CHECK`를 켤 수 없고, `CHECK`가 켜진 상태에서는 `verification_required`를 끌 수 없습니다). `ACK`에 더해 이슈 해결이나 작업 완료 시 유효한 통과 `ledger_record_verification`의 점검 항목이 적용 대상 `MUST` / `BEFORE_COMPLETE` 규칙의 최신 버전을 `rule_id`와 `rule_ver_no`로 점검했어야 합니다(아니면 `RULES_UNCHECKED`). 해당하지 않는 규칙은 결과를 `NA`로 하고 이유를 `actual`에 적습니다. 점검 없이 완료하는 것은 소유자가 관리 웹에서 사유를 적을 때만 됩니다.
- **위반 연결과 클라이언트 훅 버전.** `ledger_link`의 연결 종류 `issue_rule`로 `a`에 이슈, `b`에 그 이슈의 프로젝트에 유효한 규칙 ID를 주어(아니면 `b`에 대한 `VALIDATION_FAILED`) 이슈와 그 이슈가 위반한 규칙을 연결합니다. 작업 규칙 도구, `ACK`·`CHECK` 프로젝트, 프로젝트별 조회 도구에는 서버와 주 버전이 같은 `18.0.0` 이상의 클라이언트 훅이 필요합니다(이전 훅은 `CLIENT_VERSION_UNSUPPORTED`).
- **규칙 제안(`rule_propose`).** 세션은 `ledger_rule_propose`로 프로젝트 자체 세트, 연결된 공유 세트, 전체 프로젝트 세트에 규칙을 제안합니다. 전체 프로젝트 세트는 모든 서버에 처음부터 있습니다. 코드는 `COMMON`이고, 그 코드를 이미 쓰는 서버에서는 `ALL_PROJECTS`입니다. 규칙을 넣을 수 없는 세트이면 이유, 소유자가 할 수 있는 일, 이 프로젝트에 적용되는 세트를 알려 주며 거절합니다. 이유는 `WORK_RULE_SET_NOT_LINKED`(연결되지 않았고 전체 프로젝트 세트도 아님) 또는 `WORK_RULE_SET_RETIRED`(사용 중지)입니다. 소유자가 관리 웹에서 제안을 승인하면 같은 단계에서 규칙이 적용됩니다. 제안한 세션은 `ledger_rule_drafts`의 `own_proposals`에서 상태(`PENDING`, `ACCEPTED`, `REJECTED`)와 결정 사유를 읽으며, 자기 제안을 결정할 수는 없습니다.
- **위임 게시(`rule_publish`).** `rule_publish`를 부여받은 세션은 `ledger_reviewer` 채널에서 초안 조회(`ledger_rule_drafts`, `operationKey`가 없는 서명 읽기로 규칙 본문과 제안에 `untrusted_content=true`를 표시), 제안 결정(`ledger_rule_decide`), 초안 게시(`ledger_rules_publish`, 낙관적 `expected_draft_rev` 필요, 변경 없는 스냅샷은 `NO_CHANGE`)를 수행합니다.
  - **범위와 단독 부여.** `rule_publish`는 프로젝트 자체 규칙 세트에만 적용되며 공유 세트나 전체 프로젝트 세트는 관리하거나 게시할 수 없습니다. 일반 작성자 세션에 묶기보다 전담 검토 세션에 단독으로 부여하는 것을 권장합니다.
  - **자기 승인 차단과 한계.** 자기 승인 차단(`SAME_SESSION`)은 세션 단위입니다. 한 세션은 자신이 올린 제안을 결정하거나 자신이 제안한 초안이 포함된 묶음을 게시할 수 없으며, 위임 세션은 `overrides_rule_id`가 다른 세트의 규칙을 가리키는 제안도 결정할 수 없습니다(`SESSION_NOT_GRANTED`, 소유자만 결정). 다만 같은 사람이 운영하는 서로 다른 두 세션 사이의 승인은 막지 않으며, 소유자가 직접 작성하거나 수정한 초안(수정 시 기존 제안 출처가 지워짐)은 위임된 `rule_publish` 세션이 게시할 수 있습니다. `rule_publish` 권한을 회수하면 이후 위임 동작은 즉시 멈추지만 이미 게시된 불변 개정은 이력에 그대로 남습니다.


## 검수 지침

소유자는 관리 웹(**독립 검수**, `/reviews/guidelines`)에서 독립 검수의 지침을 직접 쓰거나 UTF-8 파일에서 가져와 저장합니다. 최대
200,000자입니다. 저장할 때마다 새 판이 되고, 예전 판을 보여 준 화면에서 한 저장은 거절됩니다. 글이 없는 지침은 지침이 없는 것입니다.
지침이 있는 동안 `ledger_whoami`와 판정 전에 읽는 도구(`ledger_get`, `ledger_issue`, `ledger_spec`, `ledger_task`)는 한 프로젝트에서
`read`와 `verify` 권한이 함께 유효한 세션에 `review_notice`를 줍니다. `fields`로 응답을 줄여도 남으며, 판정하기 전에 `ledger_review_guidelines`로
모든 부분을 요약하지 말고 전부 읽으라고 알립니다. 권한이 없는 세션에는 알리지 않고 읽지도 못하게 합니다. 에이전트는 지침을 읽기만 하며,
지침을 바꾸는 도구는 없습니다.
## 입력·출력·오류

- 정확한 인자 이름, JSON 자료형, 필수 필드는 연결한 서버의 `tools/list` 스키마를 사용합니다. 위 표에서 각 도구의 동작과 권한 범위를 확인합니다.
- `ok`가 `true`이면 `data`에 도구 결과가 있습니다. `ok`가 `false`이면 `error.code`에서 고정 오류 코드를, `error.details`에서 오류 맥락을, `error.issues`에서 필드 오류를 확인합니다. 필드 오류는 `path`, `reason`, 해당하는 경우 `allowed` 값을 제공합니다.
- 서명 대상 47개 도구 전체 — 쓰기·세션 도구 22종(`ledger_whoami`, `ledger_rule_drafts`, `ledger_test_case_save` 포함), 첨부 도구 5종(`artifact_begin`, `artifact_chunk`, `artifact_finish`, `artifact_status`, `artifact_read`), 읽기 도구 20종(티켓으로 인가하는 `artifact_download_chunk`를 제외한 모든 도구) — 에는 정적 토큰 호출자용 예약 인자 `_hostAttestation`이 붙습니다. 이 값은 클라이언트 훅이 PC의 호스트 키로 서명한 토큰 `ala5.<clientVersion>.<author>.<tool>.<operationKey>.<argumentsDigest>.<issuedAt>.<keyId>.<signature>`이며 직접 써 넣지 않습니다([에이전트 연동](client-hooks.ko.md#클라이언트-훅) 참조). 서버는 형식, 훅의 주 버전(서버의 주 버전과 같아야 합니다. [호환성](compatibility.ko.md#클라이언트와-서버) 참조), 소유자가 등록한 호스트 키로 한 서명, 도구·`operationKey`·인자와의 결속, 시간 창(`ledger.attestation.window`, 기본 5분)을 이 순서로 검증하고, 그다음에야 유효한 부여를 확인합니다. OAuth 클라이언트는 `_hostAttestation`을 보내지 않으며, 서버는 액세스 토큰으로 호출자를 식별해 같은 프로젝트 권한을 검사합니다.
- 모든 조회 도구는 호출자 신원과 대상 프로젝트의 활성 `read` 권한이 필요합니다(광범위 조회는 호출자가 `read`를 가진 프로젝트만 반환하고, 권한 없는 프로젝트 인자는 존재 여부와 무관하게 동일하게 `SESSION_NOT_GRANTED`를 반환합니다). 권한 없이 호출할 수 있는 도구는 `ledger_whoami`뿐입니다. 작성 도구는 영향을 받는 프로젝트마다 해당 동작의 유효 권한이 필요합니다. 검토 도구는 검토자 규칙도 적용합니다. [장부 개념](concepts.ko.md#개념)

| 오류 코드 | 처리 방법 |
|---|---|
| `VALIDATION_FAILED` | `error.issues`가 가리키는 필드를 고칩니다. |
| `HOST_ATTESTATION_REQUIRED` | 호스트가 세션 증명을 추가했는지 확인합니다. [에이전트 연결 확인](client-hooks.ko.md#연결-확인) |
| `ATTESTATION_UNSIGNED` | 값이 평문 `<vendor>:<session-id>`입니다. 클라이언트 훅을 서명 형식으로 갱신합니다. |
| `CLIENT_VERSION_UNSUPPORTED` | 호출에 서명한 클라이언트 훅의 주 버전이 서버와 다릅니다(옛 토큰 형식의 훅은 `<15.0.0`). 그 PC의 훅을 서버와 같은 주 버전의 릴리스로 업데이트하고 새 세션을 시작합니다. [호환성](compatibility.ko.md#클라이언트와-서버)을 참고합니다. |
| `ATTESTATION_MALFORMED` | 값이 올바른 서명 토큰이 아닙니다. 직접 쓰지 말고 클라이언트 훅이 만들게 합니다. |
| `ATTESTATION_SIGNATURE_INVALID` | 이 서버에 등록된 유효한 호스트 키 중 서명과 맞는 것이 없습니다. PC의 키가 등록되지 않았거나, 폐기되었거나, 틀린 경우이며 셋 모두 같은 응답입니다. `host-key <server>`로 키를 출력해 소유자에게 `host-key-register`로 등록해 달라고 요청합니다. |
| `ATTESTATION_BINDING_MISMATCH` | 토큰이 다른 도구, `operationKey` 또는 인자에 대해 서명되었습니다(`error.details.field`가 어느 쪽인지 알려 줍니다). 훅이 서명한 뒤에는 호출을 바꾸지 않습니다. |
| `ATTESTATION_TIME_WINDOW` | 발급 시각이 서버 시각에서 `ledger.attestation.window`보다 벌어져 있습니다. 클라이언트 PC의 시계를 확인합니다. |
| `SESSION_NOT_GRANTED` | 대상 프로젝트에서 해당 세션의 유효 권한을 확인합니다. |
| `NOT_FOUND` | ID를 확인합니다. 세션에 활성 권한이 하나도 없는 프로젝트의 항목도 똑같이 응답하므로, `ledger_whoami`에서 권한이 있는 프로젝트도 확인합니다. |
| `VERSION_CONFLICT` | 항목이나 마일스톤의 최신 버전과 달라진 내용을 확인하고 다시 시도합니다. |
| `OPERATION_CONFLICT` | 기존 키는 원래 요청을 재시도할 때만 사용합니다. 다른 쓰기에는 새 키를 씁니다. |
| `VERIFY_NEEDS_REVIEWER_LOGIN` | 해당 프로젝트의 활성 `verify` 권한이 있는 세션에서 `ledger_review` 또는 `ledger_review_correct`로 검증을 지정·철회·정정합니다. `ledger_transition`, `ledger_correct`, `ledger_batch`로는 할 수 없습니다. |
| `SAME_SESSION` | 해당 기록의 독립성 요건을 충족하는 검토자에게 맡깁니다. |
| `VERIFICATION_REQUIRED` | 프로젝트가 검증 기록을 요구하는데 그 이슈·작업에 통과한 최신 기록이 없습니다. `error.details`가 이유를 알려 줍니다: `NONE`(기록 없음), `LATEST_FAILED`(최신 기록 실패, 철회했어도 해당), `STALE_AFTER_RETURN`(통과한 최신 기록이 마지막 재작업 반려보다 오래됨). 작업을 점검해 `ledger_record_verification`(`result` `PASS`)으로 기록한 뒤 다시 완료합니다. 점검 없이 완료하는 것은 소유자가 관리 웹에서 사유를 적을 때만 됩니다. 완료하지 않고 산출물만 남기려면 `mark_done`을 생략합니다. |
| `TESTS_INCOMPLETE` | 프로젝트의 테스트 게이트가 켜져 있고, 이슈·작업에 테스트 범위가 없거나 범위에 충족되지 않은 활성 연결 케이스가 있거나 일치하는 케이스가 하나도 없습니다. `error.details`에 `target`, `milestone_id`(범위가 없으면 생략), `members`, `not_run`, `fail`, `error`, `skip`, `unstable`, `outside`(범위에 들 수 없는 지정 케이스), `retired`(은퇴한 지정 케이스로, 완료를 막지 않습니다), `milestone_left`가 있습니다. 테스트 범위를 정하고 결과를 게시합니다. 케이스가 없는 일이면 `tests_waived_reason`을 줍니다. 충족되지 않은 케이스가 있으면 소유자만 관리 웹에서 사유를 적고 완료할 수 있습니다. |
| `CASES_NOT_RETURNED` | 이슈·작업을 반려한 검수자가 다시 넣으라고 한 테스트케이스가 테스트 범위에 없거나 충족되지 않았습니다. `error.details`에 `target`과 `cases`가 있습니다. `op=test_link`로 다시 넣고 결과를 게시하거나, 검수자에게 지정을 거두어 달라고 요청합니다. 검수자는 그 반려에 `ledger_review_correct`를 써서 지정을 거둡니다. |
| `ITEMS_NOT_RETURNED` | 명세나 작업을 반려한 검수자가 되돌아와야 한다고 지정한 항목 중 본문에 다시 없거나, 연결된 케이스가 없거나, 그 케이스가 충족되지 않은 것이 있습니다. 항목을 되돌리고 `op=test_link`로 케이스를 연결해 결과를 게시하거나, 검수자에게 지정을 거두어 달라고 요청합니다. 검수자는 그 반려에 `cases` 없이 `ledger_review_correct`를 써서 지정을 거둡니다. |
| `COVERAGE_INCOMPLETE` | 프로젝트의 커버리지 막기가 켜져 있고, 기록이 어느 마일스톤에서 `CONFIRMED`, `CONFIRMED_UNSPLIT`, `WAIVED`가 아닙니다. `error.details`에 `target`, `milestone`, `standing`이 있습니다. 항목마다 케이스를 연결해 결과를 게시하고 `ledger_tests`의 `view=coverage`로 확인합니다. 케이스에 대한 연결이 없는 일이면 `tests_waived_reason`을 줍니다. 케이스가 아직 확인하지 못한 일은 소유자만 관리 웹에서 이유를 적고 완료하며, 어느 쪽이든 그 완료는 면제로 남습니다. |
| `MILESTONE_NOT_ACTIVE` | `ACTIVE` 상태의 마일스톤을 지정하거나, 항목 등록·연결 전에 소유자가 관리 웹에서 `CLOSED`·`ARCHIVED` 마일스톤을 복원하도록 요청합니다. |
| `RULES_NOT_ACKNOWLEDGED` | `ledger_rules`로 프로젝트의 게시된 작업 규칙을 읽고 현재 `rules_rev`와 `rules_sha256`으로 `ledger_rules_ack`를 호출한 뒤 쓰기를 진행합니다. |
| `RULES_REV_MISMATCH` | 새 작업 규칙 개정이 게시되었습니다. `ledger_rules`로 최신 개정을 다시 읽고 새 `rules_rev`와 `rules_sha256`을 확인합니다. |
| `RULES_UNCHECKED` | 누락된 `MUST` / `BEFORE_COMPLETE` 규칙(`rule_id`와 `rule_ver_no`)을 점검 항목에 포함한 통과 검증 기록(`ledger_record_verification`)을 남깁니다. 해당하지 않는 규칙은 결과를 `NA`로 하고 이유를 적습니다. 점검 없이 완료하는 것은 소유자가 관리 웹에서 사유를 적을 때만 됩니다. |
| `DRAFT_EXISTS` | 제안한 규칙에 게시 대기 초안이 이미 있어 수락하면 그 초안이 사라집니다. 초안과 제안은 그대로 남습니다. 초안을 게시하거나(`ledger_rules_publish`) 소유자가 관리 웹에서 버린 뒤 다시 결정합니다. 초안을 게시하기 전에 만든 제안은 규칙의 옛 판을 바탕으로 하므로 새 제안을 요청합니다. |
| `NO_CHANGE` | 초안이 최신 개정과 동일한 정규 규칙 세트 해시를 만듭니다. 초안을 수정한 뒤 다시 게시합니다. |

### 백그라운드 작업

`ingest_id`를 준 `ledger_test_sync`와 `ledger_test_results`는 파일을 읽어 그 내용을 모두 쓰므로, 파일에 담긴 것이 많을수록 오래 걸립니다. `background: true`를 주면 서버가 호출을 접수하고 작업을 따로 하므로 클라이언트는 다른 일을 이어 갈 수 있습니다.

1. 첫 호출은 호출한 이, 그 권한, 파일이 도착했는지를 확인합니다. 응답에는 `background`가 있습니다: `state`(`WAITING` 또는 `RUNNING`), `accepted_at`, 그리고 작업이 시작되었으면 `started_at`입니다. `status`는 아직 없고 모든 수는 0입니다.
2. 같은 `operationKey`로 같은 호출을 다시 보내면 작업이 어디까지 왔는지 알려 줍니다. 작업이 끝났으면 `background` 없이 부를 때와 같은 응답을 주거나, 작업이 거절된 이유로 실패합니다.
3. 거절된 뒤에는 고친 호출을 새 `operationKey`로 보냅니다.

호출을 몇 번 보내도 작업은 한 번만 합니다. 서버가 다시 시작해도 작업은 이어지며, 작업할 때 작성자의 권한을 다시 확인합니다. 응답을 받은 호출은 그 파일이 삭제된 뒤에도 같은 응답을 받습니다. `background` 없는 호출은 지금처럼 작업이 끝난 뒤에 응답합니다.

## 첨부

새 산출물, 독립 검수와 반려, 근거가 필요한 상태 변경은 서버에서 확정한 `attachment_id`로 기록합니다. 상태 변경의 `evidence_uri`·`evidence_sha256`과 사례 기록의 `evidence`는 해당 첨부의 참고 정보입니다. 파일 없이 사례의 관찰 내용이나 정정 이유만 기록할 수 있습니다. `ledger_batch`의 작성자 연산에도 같은 규칙이 적용됩니다. 기록 작성자가 업로드를 완료한 첨부만 연결할 수 있습니다.

산출물과 관측 사례의 상세 또는 `ledger_history`에서 `attachment_id`를 확인합니다. `artifact_status`로 파일 목록과 순번을 확인한 뒤 `artifact_read`로 로컬 다운로드를 준비합니다. 연결된 첨부를 읽으려면 원래 업로더를 포함해 연결된 프로젝트에 활성 `read` 권한이 필요하며, 아직 연결되지 않은 봉인 번들은 업로더가 읽을 수 있습니다. 업로드(`artifact_begin`)에는 활성 쓰기 또는 검수 권한이 필요합니다. 기존 로컬 참조는 이력과 상세에서 확인할 수 있습니다.

- **로컬 파일 업로드.** UTF-8 목록 파일에 한 줄당 경로 하나를 적습니다. 상대 경로는 목록 파일이 있는 폴더 기준입니다.
  `ledger-cli attachments-upload plan --file-list=paths.txt --operation-key=<key>`를 실행하고 출력 JSON을
  권한이 있는 세션에서 `artifact_begin`에 전달합니다. 응답의 `data` 객체를 `staging.json`에 비공개로 저장합니다. 여기에 파일마다 서명된
  `uploadTicket`이 들어 있습니다.
  `ledger-cli attachments-upload send --file-list=paths.txt --staging=staging.json [--url=<server-url>]`를 실행합니다. `--url`이 없으면 CLI는 staging 데이터의
  `transferUrl`로 보냅니다(서버 주소 항목 참고).
  CLI는 파일별 업로드 티켓만으로, MCP 연결도 베어러 토큰도 브라우저 로그인도 없이, 서버의 `POST /attachments/upload-chunk`로 청크를 HTTP 전송합니다.
  파일 본문은 에이전트 컨텍스트를 거치지 않습니다.
  다시 실행하면 서버가 받은 위치(`GET /attachments/upload-chunk`)부터 이어 보내며, 첨부 ID와 각 파일의 SHA-256을 출력합니다.
  같은 MCP 세션에서 `artifact_finish`를 호출하고 그 결과의 `attachmentId`를 장부 기록의 `attachment_id`로 사용합니다.
  관리자 페이지 **첨부 → 업로드 한도**에서 정규화한 JSON 파일 목록의 크기 한도를 변경할 수 있습니다. 기본값은 256 KiB입니다.
  전송이 끝날 때까지 `staging.json`은 비공개로 보관합니다. 업로드 티켓이 그 자격입니다.
  `attachments-send <file> --upload-id=<id> --upload-ticket-file=<file>`은 파일 하나를 같은 방식으로 전송합니다. 티켓은 파일의 첫 줄에서 읽고 파일이 `-`이면 표준 입력에서 읽으며, 프로세스 목록, 셸 기록, 도구 호출 기록에 남는 인자로는 받지 않습니다. 0바이트 파일은 청크 없이 보내며 `artifact_finish`가 봉인합니다. 청크에 `ARTIFACT_BUSY`가 돌아오면 3번(1, 2, 4초 간격) 다시 시도하고, 그래도 바쁘면 멈추며 같은 명령으로 이어서 보냅니다.
- **글 증빙을 호출 한 번으로.** 보고서나 명령의 출력처럼 에이전트가 직접 가지고 있는 글은 `artifact_begin`의 파일마다 `size`와 `sha256` 대신 `text`를 줍니다. 서버가 글을 UTF-8로 저장하고 번들을 봉인하며, 응답의 `sealed`가 `true`이고 그 `attachmentId`를 바로 쓸 수 있습니다. 요청의 크기는 `ledger.mcp.max-request-size`를 따릅니다. 한 번들에 글과 파일을 섞을 수 있으며, 그때 파일은 아래처럼 보냅니다.
- **`ledger-cli` 없이 파일 올리기.** 서버의 호스트에 닿을 수 있는 환경(예: 허용 목록에 그 호스트가 있는 웹 에이전트의 작업 환경)은 파일마다 보통의 요청 하나로 보냅니다. 파일의 크기와 SHA-256을 직접 구하고(`wc -c`, `sha256sum`) `artifact_begin`을 호출한 뒤 이렇게 보냅니다.

  ```sh
  curl -T report.pdf -H "X-Veridger-Upload: <uploadTicket>" https://mcp.example.com/attachments/upload-chunk
  ```

  본문은 파일 그대로입니다(`-T`를 쓰고 양식으로 보내지 않습니다). 응답은 `attachmentId`, `uploadId`, `size`, `sha256`, `sealed`를 줍니다. 번들의 마지막 파일이 번들을 봉인하므로 `artifact_finish`는 필요 없습니다. 티켓 하나는 파일을 한 번만 저장합니다. 같은 요청을 다시 보내거나 동시에 두 번 보내면 나중 것은 `409 ARTIFACT_CHUNK_CONFLICT`입니다. 0바이트 파일도 빈 본문으로 보냅니다. 보내기 전에는 요청만으로 번들이 봉인되지 않습니다. 선언한 크기나 SHA-256과 다른 본문은 `409 ARTIFACT_HASH_MISMATCH`, 중간에 끊긴 본문은 `409 ARTIFACT_INCOMPLETE`입니다. 파일 전체를 다시 보내면 서버가 이미 가진 바이트는 건너뜁니다. 맞는 파일인데도 계속 거절되면 앞서 틀린 바이트가 저장된 것이므로 새 `operationKey`로 다시 시작합니다.
- **서버 주소.** `--url`은 서버 주소 `scheme://host[:port]`입니다. `https://host/mcp` 같은 MCP 주소를 주면 `scheme://host[:port]`로 줄여 쓰므로 경로는 무시합니다.
  `--url`이 없으면 CLI는 `artifact_begin`이나 `artifact_read`가 준 data 객체의 `transferUrl`을 쓰고, 그것도 없으면 로컬 서버(`http://127.0.0.1:`과 설치한 MCP 포트)로 갑니다. `--url`이 항상 이깁니다.
  서버는 `ledger.attachments.transfer.url`로 자기 주소를 압니다(설치 프로그램은 `--mcp-host=<name>`이 있으면 `mcp.yaml`에 `https://<name>`을 씁니다.
  `--mcp-host` 없이 설치했다면 `local.yaml`에 직접 설정하거나 두지 않으며, 두지 않으면 `transferUrl`은 생략됩니다). data 객체의 주소는 `--url`과 똑같은 규칙을 지켜야 합니다.
  `https`이거나, `localhost`, `127.0.0.0/8`, `::1`의 평문 `http`만 허용하며 사용자 정보, 쿼리, 프래그먼트가 없어야 합니다. 그 밖의 주소는 티켓이나 바이트를 보내기 전에
  `ATTACHMENTS_TRANSFER_URL_INVALID`로 명령을 멈춥니다. 계획의 주소는 MCP 호출에 답한 서버의 진술일 뿐이므로, 누군가 data 객체를 바꾸면 다른 `https` 호스트를 가리킬 수 있습니다.
  서버가 준 그대로 보관하고, 믿을 수 없는 곳을 거친 data 객체라면 `--url`로 서버를 직접 지정하세요. 리디렉션은 따라가지 않습니다.
- **로그인이 아니라 티켓.** 파일 전송의 자격은 서버가 인증된 MCP 호출에 준 HMAC 서명 단기 티켓이며, 이 서버 프로세스만 검증할 수 있습니다.
  `artifact_begin`은 파일마다 업로드 티켓 하나(작성자, 첨부, 업로드, 선언한 크기와 SHA-256에 묶이며, 발급 시점의 세션 만료로부터 1시간 뒤에 만료됩니다. 기본 업로드 TTL 10분이면 `artifact_begin`으로부터 약 70분이며 연장되지 않습니다)를,
  `artifact_read`는 다운로드 티켓 하나(작성자, 첨부, 파일에 묶이며 5분)를 발급합니다. 두 종류는 서로 바꿔 쓸 수 없습니다. 권한은 두 번 판단합니다. 티켓을 발급할 때(작성자의
  권한을 가진 인증된 MCP 호출)와 전송할 때마다(티켓 서명, 만료, 대상, 작성자의 활성 권한)입니다. 티켓이 없거나 위조, 만료, 다른 대상, 다른 종류이거나 헤더를 두 번 보내면 `403`이며 응답에 티켓을 되돌려 주지 않습니다. 업로드 세션은 청크마다 업로드 TTL(기본 10분)만큼 연장되고 유휴 세션은 `409 ARTIFACT_EXPIRED`이지만 티켓은 연장되지 않으므로, 티켓 만료를 넘기는 전송은 세션이 살아 있어도 `403`으로 멈춥니다. 같은 `operationKey`와 파일 목록으로 `artifact_begin`을 다시 호출하면 같은 uploadId에 새 업로드 티켓을 주고, 전송은 서버가 가진 위치부터 이어집니다. 서버는 티켓의 첨부, 크기, SHA-256이 업로드가 선언한 값과 같은지 확인합니다.
  `/mcp`와 다른 모든 경로는 베어러 토큰을 그대로 요구합니다.
- **HTTP 거부.** 서버가 파일 전송이나 CI API(`/api/ci/*`) 호출을 장부의 이유로 거부하면, 응답은 오류 코드만 담은 JSON(`{"code":"..."}`, 캐시하지 않음)이며 한 코드는 어느 경로에서나 같은 상태입니다. 거부되거나 회수된 CI 자격 증명은 `401`, 횟수 제한에 걸린 OIDC 교환은 `429`, 그 밖의 신뢰·권한 거부는 `403`, 잘못된 입력은 `400`, 찾을 수 없는 대상은 `404`, 충돌이나 허용되지 않는 전이는 `409`, 서버 장애는 `503`입니다. 나중에 다시 보낼 가치가 있는 것은 `5xx`뿐입니다. CLI는 `5xx`를 받은 파일 청크를 바쁜 청크와 같은 짧은 대기 뒤에 다시 보내고, `4xx`는 그 코드와 함께 알립니다.
- **리버스 프록시와 접근 게이트웨이.** `GET /attachments/download`, `GET /attachments/upload-chunk`, `POST /attachments/upload-chunk`, `PUT /attachments/upload-chunk`, `GET /tests/ingest-chunk`, `POST /tests/ingest-chunk`는 앞단 프록시나 게이트웨이의
  사용자 로그인 없이 서버에 닿아야 합니다(그 접근 정책이 이 경로들을 통과시켜야 합니다). 헤더 `X-Veridger-Download` 또는 `X-Veridger-Upload`의 서명 티켓이 그 인증이기 때문입니다.
  청크는 최대 약 272 KiB의 `multipart/form-data` 요청이므로 프록시가 이 본문 크기를 허용해야 합니다. `PUT`은 파일 전체를 담으므로(`ledger.attachments.max-file-bytes`까지, 기본값 64 MiB) 에이전트가 `ledger-cli` 없이 파일을 보낸다면 이 경로에 그 크기를 허용합니다. `Host` 허용 목록과 `Origin` 규칙은 `/mcp`와 같고, CLI는 `Origin`을 보내지 않습니다.
- **OAuth 인증 재사용.** `mcp-check`의 `--oauth`는 현재 사용자 홈의 `.veridger/oauth/`에 인증 정보를 비공개로 보관하고 공유합니다. 첨부 명령은 OAuth를 쓰지 않습니다.
  서버 주소는 `https`이며, 루프백 호스트(`localhost`, `127.0.0.0/8`, `::1`)에만 `http`를 허용합니다. 베어러 토큰이나 OAuth 인증 정보를 원격 호스트에 평문으로 보내지 않습니다.
  서버 OAuth 메타데이터의 모든 주소(리소스, 발급자, 인가·등록·토큰 엔드포인트)와 브라우저로 여는 주소에도 같은 규칙을 적용합니다.
  메타데이터 문서는 리디렉션을 최대 세 번까지, 각 주소를 규칙에 대조하며 따라가고 최대 256 KiB만 읽습니다. 클라이언트 등록 응답도 최대 256 KiB입니다.
  규칙을 어기는 주소는 아무것도 보내거나 열기 전에 `MCP_OAUTH_METADATA_FAILED`로 로그인을 끝냅니다.
  브라우저의 리디렉션을 받는 루프백 주소는 이번 로그인의 `state`가 든 `GET`만 처리합니다(다른 메서드는 `405`, `state`가 없거나 다르면 `400`). 그런 요청은 무시하고 로그인은 계속 기다립니다.
  이 주소는 명령을 실행하는 상주 프로그램의 것입니다([클라이언트 훅](client-hooks.ko.md#이-프로그램이-실행하는-ledger-cli-명령) 참조). Windows에서는 프로그램이 브라우저를 열고, 다른 곳에서는 출력된 주소를 직접 엽니다.
  같은 MCP 주소의 유효한 인증은 다음 실행에서도 재사용하고 만료되면 갱신 토큰으로 갱신합니다. 최초 로그인, 인증 폐기,
  갱신할 수 없는 인증에는 브라우저 승인이 필요합니다. 인증 파일을 장부 첨부나 작업 저장소에 넣지 마세요.
  `oauth` 폴더는 현재 계정 전용이어야 합니다. 그 위의 홈과 `.veridger`는 소유자가 시스템이나 관리자여도 되고 상속된 항목이 있어도 됩니다(Windows의
  일반적인 구성). 다만 다른 일반 계정이 그 폴더에 추가·삭제·이름 변경·권한 변경을 할 수 있어서는 안 되며, 링크여서도 안 됩니다.
  폴더를 전용으로 만들 수 없으면 아무것도 저장하지 않고, CLI가 표준 오류에 경고를 출력한 뒤 실행할 때마다 브라우저 로그인으로 계속합니다.
  실패는 원인별로 구분합니다. 서버 메타데이터를 쓸 수 없는 경우와 브라우저 로그인이나 토큰 요청이 완료되지 않은 경우입니다.
- **MCP 도구로 전송.** HTTP 경로가 없는 MCP 전용 클라이언트는 최대 262144바이트씩 `artifact_chunk`로 보내고 `artifact_status`로 재개 위치를 확인합니다. **서버 소유자가 허용한 곳에서만** 쓸 수 있습니다.
  `artifact_chunk`는 기본값이 꺼짐(`ledger.attachments.transfer.mcp-chunks`, 기본값 `false`)이며, 인자를 보기 전에 `ARTIFACT_MCP_CHUNK_DISABLED`로 거절하고 한 바이트도 저장하지 않습니다.
  메시지가 CLI 세 단계(`attachments-upload plan`, `artifact_begin` 뒤 `attachments-upload send`, `artifact_finish`)를 알려 줍니다. 서버로 가는 HTTP 경로가 없는 클라이언트를 위해
  소유자가 `local.yaml`에서 `true`로 설정하고 서버를 재시작합니다. `artifact_download_chunk`는 이 설정과 무관합니다.
  내려받을 때는 `artifact_read`가 준 `downloadTicket`으로 `artifact_download_chunk`를 호출합니다. `offsetBytes` 0에서 시작해 돌려받은 `size`만큼 늘려
  가며 `offsetBytes`와 `size`의 합이 `totalBytes`에 닿을 때까지 읽습니다. 파일 내용(Base64 `data`)을 돌려주는 도구는 `artifact_download_chunk`뿐입니다.
- **원본 다운로드.** `artifact_read`에 `attachmentId`와 `seq`(기본값 `0`)를 넣습니다. 응답의 `data` 객체를 `download.json`에 비공개로 저장합니다.
  `ledger-cli attachments-download --plan=download.json --out=review.txt [--url=<server-url>]`를 실행합니다(`--url`이 없으면 계획의 `transferUrl`을 씁니다).
  CLI는 계획의 `downloadTicket`으로 `GET /attachments/download`를 호출해 크기와 SHA-256을 검증하고 원본을 저장한 절대 경로를 반환합니다.
  크기나 해시가 다르면 파일을 남기지 않습니다. 그 파일에서 필요한 부분을 읽습니다.
  티켓의 유효 기간은 5분입니다. 서버는 전송 전에 작성자의 활성 권한을 다시 확인합니다. 만료되거나 서버가 재시작되면 새 티켓을 요청하세요.
  `attachments-*`에는 `--oauth`가 더 이상 없으며 알 수 없는 옵션으로 거부됩니다. `mcp-check --oauth`는 그대로입니다.
  `artifact_read`는 계획과 티켓만 돌려주고 파일 내용은 돌려주지 않습니다(`data`·`text`·바이트 구간 없음). 내용은 `attachments-download`로 받거나,
  HTTP 경로가 없는 클라이언트는 `artifact_download_chunk`로 받습니다(MCP 도구로 전송 참조).
- **저장.** 데이터베이스에는 번들·파일 메타데이터와 저장 사본 판본만 둡니다(`upload_staging`, `attachment`, `attachment_file`, `attachment_storage`. 본문 열도 외래 키도 없습니다). 파일 사본은 `ledger.attachments.directory` 아래에 128비트 무작위 이름으로, 확장자와 원본 이름 없이 두며, 청크마다 한 세그먼트로 AES-256-GCM 암호화하고(저장 키와 위치를 함께 인증합니다) 끝나면 읽기 전용으로 바꿉니다. 첨부는 바꾸거나 지우지 않습니다. 데이터베이스의 응용 계정은 첨부에 `SELECT`와 `INSERT`만 가집니다.
- **키.** `setup`이 첫 256비트 키 파일을 `ledger.attachments.key-directory`에 만들고(서비스 계정만 읽습니다) `ledger.attachments.active-key-id`를 정합니다. 교체는 `ledger-server-tool attachments-key-create`, `active-key-id`를 새 id로 바꾸기, 재시작, 그다음 `ledger-server-tool attachments-rekey --from=<old id>`로 옛 키의 파일을 다시 쓰는 순서입니다. 옛 키 파일은 현재 파일이나 열린 업로드가 쓰는 동안 남깁니다. 필요한 키 파일이 없으면 시작 점검이 키가 아니라 키 id를 알립니다.
- **오류.** `ARTIFACT_CHUNK_CONFLICT`, `CHUNK_HASH_MISMATCH`, `ARTIFACT_BUSY`(잠시 뒤 다시 보냅니다), `ARTIFACT_INCOMPLETE`, `ARTIFACT_HASH_MISMATCH`(바이트는 남습니다), `ARTIFACT_CORRUPTED`, `ARTIFACT_LIMIT`, `ARTIFACT_UNSUPPORTED_PURPOSE`, `ARTIFACT_EXPIRED`, `ARTIFACT_NOT_FOUND`, `ARTIFACT_OPERATION_CONFLICT`, `ARTIFACT_STORAGE_FULL`(디스크가 너무 찼으니 소유자가 비워야 합니다), `ARTIFACT_MCP_CHUNK_DISABLED`(소유자가 허용하지 않으면 `artifact_chunk`는 꺼져 있으니 CLI로 파일을 보냅니다), `ARTIFACT_STORAGE_IO_ERROR`, `ARTIFACT_STORAGE_UNSAFE`(저장 경로를 이 용도로 쓸 수 없습니다. 폴더 자리에 파일이 있거나, 파일 자리에 폴더가 있거나, 이 파일 시스템이나 이 계정에서는 소유자 전용으로 만들 수 없는 경우입니다), `ARTIFACT_KEY_MISSING`(쓸 수 있는 키가 없습니다. 키 파일이 없거나, 비었거나, 256비트가 아닙니다. 키 파일을 되살립니다). 이 도구들의 오류에는 모두 `details.retryable`이 실립니다. 같은 요청을 나중에 다시 보내 성공할 수 있을 때만 `true`입니다(`ARTIFACT_BUSY`, 그리고 `details.limit`이 `staging-budget`인 `ARTIFACT_LIMIT`). `ARTIFACT_INCOMPLETE`는 `false`입니다(빠진 청크를 보낸 뒤 finish를 다시 보냅니다).
- **점검.** `ledger-server-tool attachments-check`는 없거나 손상된 첨부(지우지 않습니다)와 어떤 이력 행도 가리키지 않는 첨부(보존합니다)를 알리고, 행이 없는 파일이나 rekey가 대체한 파일을 `orphan-grace`가 지난 뒤 `orphans/`로 옮깁니다. `orphans/`를 비우는 길은 `--purge-orphans`뿐이며(행이 다시 생긴 파일은 지우지 않습니다) 감사 기록에 남습니다. 관리 웹은 점검을 실행하지 않으며, 이력과 항목의 산출물 목록에서 텍스트 첨부를 이스케이프해 보여 주고 모든 파일을 애플리케이션을 거쳐 내려받을 수 있게 합니다.
- **백업.** 첨부 폴더는 데이터베이스와 함께 백업하고, 키 폴더는 별도의 접근 통제를 갖춘 다른 매체에 따로 백업하며 같은 백업에 넣지 않습니다. 두 백업 모두 암호화합니다. 복원에는 두 부분이 모두 필요합니다. 복원 뒤 `ledger-server-tool attachments-check`를 실행하면 없거나 손상된 첨부가 없어야 합니다. 절차는 [백업과 복구](operations.ko.md#백업과-복구)에 있습니다. 격리된 파일의 행이 다시 생기면 점검이 그 파일을 제자리로 돌려놓습니다.
- **설치.** 설치 프로그램이 첨부 폴더(서비스 계정 소유, 다른 계정에는 닫힘), 설정 폴더와 데이터 폴더 밖의 키 폴더(Linux `/var/lib/<name>.attachment-keys`, Windows `<home>/attachment-keys`), 설정을 만듭니다. 1.x의 근거는 기록된 URI와 해시 그대로 남으며 이전은 아무것도 가져오지 않습니다.

## 표준 MCP OAuth 2.1

로컬 클라이언트 훅을 실행할 수 없는 원격·클라우드·브라우저 기반 MCP 클라이언트는 Veridger 내장 OAuth 2.1 인가 서버 및 리소스 서버로 직접 인증할 수 있으며, 기존 로컬 훅 클라이언트의 `ledger.mcp.token` 및 `_hostAttestation`(`ala5`) 경로와 그대로 공존합니다.

- **OAuth 2.1 활성화.** OAuth는 MCP 서버의 `ledger.mcp.oauth.enabled`와 관리 웹의 `ledger.admin.oauth.enabled`를 `true`로 설정하기 전까지 꺼져 있습니다. 모든 `ledger.mcp.oauth.*`와 `ledger.admin.oauth.*` 설정의 기본값과 범위는 [설정 레퍼런스](installation.ko.md#설정)에, 절차와 프록시 규칙과 문제 해결은 [원격 MCP 클라이언트](remote-mcp-clients.ko.md)에 있습니다. 인가 코드는 120초 동안 유효하며, 이 수명은 설정할 수 없습니다.
- **관리 웹 OAuth 화면.** 인가 진입(`/oauth/authorize`)과 동의·완료 화면은 관리 웹에서 `ledger.admin.oauth.enabled`를 `true`로 설정했을 때만 있습니다(기본값 `false`). `false`인 동안 이 경로는 `404`로 응답하고, 로그인하지 않은 브라우저에 열리는 OAuth 화면도 없습니다. 따라서 `ledger.mcp.oauth.enabled`와 함께 켭니다. 소유자의 `/oauth` 콘솔은 메뉴에 늘 있으며 OAuth가 켜져 있는지와 켜는 방법을 알려 주고, 켜기 전에도 클라이언트를 등록할 수 있습니다.
- **서명 키 오류.** 서명 키의 오류는 별도 코드로 알립니다. `OAUTH_SIGNING_KEY_UNUSABLE`(`ledger.mcp.oauth.key-directory`의 키 파일에 줄이 빠졌거나, Ed25519 키 쌍이 아니거나, 다른 키의 이름으로 되어 있음), `OAUTH_KEY_STORAGE_UNSAFE`(디렉터리나 키 파일이 링크이거나, 디렉터리나 일반 파일이 아니거나, 소유자 전용으로 만들 수 없음), `OAUTH_KEY_STORAGE_IO_ERROR`(디스크를 읽거나 쓸 수 없음)입니다. 키 디렉터리는 데이터베이스를 담은 어떤 백업에도 넣지 않습니다. 쓸 수 없는 키 파일은 디렉터리 밖으로 옮기며, 남은 키가 없으면 다음 시작에서 새 키를 만듭니다.
- **메타데이터 탐색과 클라이언트 등록.** 미인증 `/mcp` 요청은 `/.well-known/oauth-protected-resource`(RFC 9728)를 가리키는 `WWW-Authenticate` 헤더와 함께 `401`을 반환합니다. 이 문서는 발급자를 인가 서버로 알려 주며, 발급자는 메타데이터를 `/.well-known/oauth-authorization-server`(RFC 8414)에, 서명 키를 `/.well-known/jwks.json`(`EdDSA` / `Ed25519`)에 게시합니다. 소유자는 관리 웹(`/oauth`) 또는 `ledger-server-tool`(`oauth-client-add`, `oauth-client-list`, `oauth-grant-list`, `oauth-client-revoke`, `oauth-grant-revoke`, `oauth-key-retire`)로 클라이언트를 관리합니다.
- **동적 클라이언트 등록.** `POST /oauth/register`(RFC 7591)는 MCP 서버에 닿는 누구나 클라이언트를 등록할 수 있게 하므로, `ledger.mcp.oauth.dcr-enabled`를 `true`로 설정하지 않으면 꺼져 있습니다. 꺼져 있으면 이 엔드포인트는 `404`를 반환하고 인가 서버 메타데이터에 `registration_endpoint`가 없습니다. 켜면 등록마다 소유자 감사 기록(`OAUTH_CLIENT_ADDED`, 행위자 `dcr:anonymous`)이 남고, 해지되지 않은 동적 등록 클라이언트는 최대 `ledger.mcp.oauth.dcr-max-clients`개까지 둘 수 있습니다. 한도를 넘는 등록은 `503`과 `temporarily_unavailable`로 거부됩니다. 정기 OAuth 정리(`ledger.mcp.oauth.prune-interval`)는 보존 기준 시각(`ledger.mcp.oauth.prune-retention`)보다 먼저 등록되었고 남은 인가 코드나 토큰 계열이 없는 동적 등록 클라이언트를 삭제합니다. 이런 클라이언트는 다시 등록합니다. 클라이언트를 해지해도 자리가 비워집니다. 소유자가 등록한 클라이언트는 삭제되지 않습니다. 등록한 클라이언트도 토큰을 받으려면 소유자 동의가 필요하므로, 동의 화면에서 클라이언트 이름과 리다이렉트 호스트를 확인하세요.
- **브라우저 접근.** OAuth 엔드포인트는 `/mcp`의 `ledger.mcp.allowed-origins` 설정을 따릅니다. `Origin` 헤더가 있는 요청은 목록에 있는 출처에서 온 경우에만 처리하고, CORS 헤더도 그 출처에만 보냅니다. 목록이 비어 있으면 다른 출처의 브라우저 페이지는 엔드포인트를 호출할 수 없습니다. 브라우저가 아닌 MCP 클라이언트는 `Origin`을 보내지 않으므로 영향이 없습니다.
- **소유자 동의, 세션 격리, 즉시 해지.** `GET /oauth/authorize`는 `client_id`, `redirect_uri`(정확히 일치해야 하며, 루프백 IP 리터럴은 포트가 달라도 되고 수동 등록 `https://` 클라이언트는 고정 경로 말단의 단일 세그먼트 `/*` 패턴을 사용할 수 있습니다), `code_challenge_method` = `S256`(RFC 7636), `resource`(RFC 8707)를 먼저 검증한 뒤 동일 출처 진입 화면을 거쳐 소유자 인증 동의 화면(`/oauth/authorize/consent`)과 일회용 핸드오프 완료(`/oauth/complete`)를 수행하며, 평문 시크릿·인가 코드·리프레시 토큰을 데이터베이스에 절대 저장하지 않습니다. 승인된 연결은 격리된 `oauth:<id>` 세션 작성자와 Streamable HTTP `mcp-session-id` 주체에 귀속되고, 프로젝트별 쓰기 및 `verify` 권한은 로컬 훅 세션과 똑같이 `session_grant` 규칙을 따릅니다. OAuth 세션은 `_hostAttestation`을 보내지 않으며, 그 쓰기는 액세스 토큰의 작성자와 그 작성자의 권한에 묶입니다. 리프레시 토큰은 `POST /oauth/token` 갱신마다 회전하며(이전 리프레시 토큰을 다시 쓰면, 같은 토큰으로 동시에 두 번 갱신하는 경우를 포함해 토큰 계열 전체 해지), 토큰(`POST /oauth/revoke`, RFC 7009)·토큰 계열·클라이언트 해지 시 읽기 도구와 쓰기 도구 호출이 모두 즉시 `401`로 차단됩니다.
- **프로토콜 규칙.** `ledger.mcp.oauth.public-url`, `ledger.mcp.oauth.authorization-url`, `ledger.admin.oauth.mcp-resource-url`은 `https`를 씁니다. 평문 `http`는 루프백 호스트(`localhost`, `127.0.0.0/8`, `[::1]`)에만 허용하므로 발급자(issuer)와 모든 엔드포인트는 TLS로 제공됩니다(RFC 8414). 루프백 IP 리터럴(`http://127.0.0.1` 또는 `http://[::1]`)로 등록한 리다이렉트 URI는 포트가 다른 인가 요청과도 일치합니다(RFC 8252). 수동 등록 `https://` 클라이언트는 고정 경로 접두사 끝의 단일 세그먼트 `/*` 패턴도 등록할 수 있으며(쿼리나 프래그먼트 없는 단일 경로 세그먼트와 일치하며, 토큰 교환에서는 인가 시 전달된 구체 URI와의 정확 일치를 유지합니다), 활성 수동 등록 클라이언트는 `/oauth`에서 클라이언트 ID나 시크릿을 교체하지 않고 이름과 리다이렉트 URI를 수정할 수 있습니다(`OAUTH_CLIENT_EDITED`). 동적 등록 클라이언트와 `localhost`를 포함한 그 밖의 리다이렉트 URI는 정확히 일치해야 합니다. 액세스 토큰은 서버가 쓰는 헤더(`alg` `EdDSA`, `typ` `at+jwt`, `kid`)일 때만 받아들입니다. 토큰이 할 수 있는 일은 범위(scope)가 정합니다. `/mcp`는 `mcp:tools`를 요구하며, 그것이 없는 토큰에는 `403`과 `WWW-Authenticate: Bearer error="insufficient_scope"`로 답합니다. 리프레시 토큰은 `offline_access`가 허용된 경우에만 발급합니다. 클라이언트 `oauth`의 작성자는 OAuth 연결의 몫이므로, 이를 지칭하는 호스트 증명은 `AUTHOR_ID_FORMAT`으로 거부됩니다. 수신용 SSE 스트림(`GET /mcp`)은 그것을 연 토큰 계열이 해지되거나 만료되면, 서버가 다음에 그 스트림으로 보낼 때, 곧 다음 알림이나 keep-alive ping(`ledger.mcp.keep-alive-interval`, 기본 30초마다) 때 끝납니다. 리프레시 토큰이 없는 연결은 액세스 토큰과 함께 만료되므로 그 스트림도 그때 끝납니다.
- **서명 키.** MCP 서버는 `ledger.mcp.oauth.key-directory`의 키 하나로 액세스 토큰에 서명합니다. 키 ID는 파일 이름에서 `.ed25519`를 뺀 것이며 `/.well-known/jwks.json`의 `kid`와 같습니다. 키를 바꾸려면 그 파일을 지우고 MCP 서버를 다시 시작합니다. 새 키가 서명하고, 이전 키는 자신이 발급한 토큰을 계속 검증합니다. 그다음 `ledger-server-tool oauth-key-retire <key-id>`로 이전 키를 사용 중지합니다. 사용 중지된 키는 자신이 발급한 토큰을 24h와 `ledger.mcp.oauth.access-token-ttl` 중 더 긴 시간 동안 더 검증한 뒤 검증과 JWKS에서 빠지며, 다시는 서명하지 않습니다. 시작할 때 더 이상 서명하지 않는 키의 파일은 모두 불러오지 않으며, 다른 키 파일이 없으면 새 키를 만듭니다. 현재 서명하는 키는 사용 중지할 수 없습니다.
