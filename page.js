{
const $ = id => document.getElementById(id);
const root = document.documentElement;
const lang = () => root.lang;
const docs = 'https://github.com/jaeseongs95/veridger/blob/v18.3.0/docs/';

// ---- The guided tour: each step opens one recorded page of the demo (s: before or after the approval)
const steps = [
  { s: 'before', u: '/?project=harbor',
    ko: ['개요', '끝났다고 보고했지만 아직 확인하지 않은 일이 있습니다', '가상의 항만 비상 훈련 프로젝트입니다. ‘완료 보고 후 미검증 작업’이 1건 있습니다. 에이전트는 끝났다고 했고, 아직 아무도 확인하지 않았습니다.'],
    en: ['Overview', 'Something is reported as done but not checked yet', 'This is a made-up project for an emergency drill in a harbor. One task is “Completed, not verified”: an agent says it is done, and nobody has checked it.'] },
  { s: 'before', u: '/tasks/detail?id=HRD-T-0002',
    ko: ['작업', '작업마다 목적과 완료 조건이 있습니다', '‘완료 조건’ 탭을 보면 야간 당직자 8명 모두에게 2분 안에 비상 호출이 닿아야 합니다. 산출물과 연결된 이슈, 명세도 같은 기록에 있습니다. 상태는 ‘완료 보고’입니다.'],
    en: ['Task', 'Every task has a purpose and a success criterion', 'Under “Success criterion”: an emergency call has to reach all 8 people on night duty within 2 minutes. The deliverables and the linked issue and spec are on the same record. Its state is “Completed”.'] },
  { s: 'before', u: '/verifications/HRD-VER-0004', h: '#items',
    ko: ['검증 기록', '어떻게 확인했는지도 기록으로 남습니다', '첫 시험 호출에서는 7명만 응답해 실패로 남았습니다. 고친 뒤의 이 기록에서는 8명이 1분 24초 안에 응답했습니다. 통과한 검증 기록이 있어야 완료를 보고할 수 있습니다.'],
    en: ['Verification', 'How it was checked is on record too', 'In the first test call only 7 people answered, and that failure stays on record. After the fix, this one shows all 8 answering in 1 min 24 s. Work can only be reported as completed with a passing verification.'] },
  { call: true,
    ko: ['스스로 승인', '일한 세션이 자기 일을 승인하려 하면 거절됩니다', '작업한 세션이 “직접 시험하고 모두 통과했다”며 승인을 요청했습니다. 서버는 독립된 세션을 고르라며 SAME_SESSION으로 거절했습니다.'],
    en: ['Self-approval', 'The session that did the work is refused', 'The working session asked for approval, saying it had tested everything itself. The server refused with SAME_SESSION and asked for an independent session.'] },
  { s: 'before', u: '/reviews?project=harbor',
    ko: ['검수', '승인을 기다리는 일은 검수 화면에 모입니다', '여기서 다른 세션이 볼 일을 확인합니다. ‘반려됨’을 누르면 검수자가 지난해 사진이라며 돌려보낸 작업도 볼 수 있습니다.'],
    en: ['Reviews', 'Work that waits for approval is listed here', 'This is what another session has to look at. Under “Returned” there is a task that a reviewer sent back because its photos were a year old.'] },
  { s: 'after', u: '/tasks/detail?id=HRD-T-0002',
    ko: ['승인 뒤', '다른 세션이 근거를 대조하고 승인했습니다', 'Codex 세션이 시험 호출 기록과 교대표를 대조한 다음 승인했습니다. 작업 상태가 ‘검증됨’으로 바뀌었습니다.'],
    en: ['Approved', 'Another session compared the evidence and approved it', 'A Codex session checked the call log against the shift table and then approved. The task is now “Verified”.'] },
  { s: 'after', u: '/history?project=harbor&entity=task&entityId=HRD-T-0002',
    ko: ['이력', '누가 언제 왜 바꿨는지 남아 있습니다', '작업을 만들고, 시작하고, 완료를 보고하고, 승인한 네 번의 변경이 세션과 사유와 함께 있습니다. 서비스가 쓰는 데이터베이스 계정으로는 이력을 고치거나 지울 수 없습니다.'],
    en: ['History', 'Who changed it, when and why', 'Four changes: created, started, reported as completed, approved, each with its session and reason. The database account of the services cannot edit or delete history.'] },
  { s: 'after', u: '/?project=harbor',
    ko: ['다시 개요', '확인을 기다리던 작업이 사라졌습니다', '이제 자유롭게 둘러보세요. 메뉴, 목록 필터, 검색(Ctrl+K), 첨부 보기와 테마 바꾸기가 됩니다.'],
    en: ['Overview again', 'The task that was waiting is gone', 'Now look around freely. The menu, list filters, search (Ctrl+K), attachments and themes all work.'] },
];

// ---- The six purposes, in the order of Purpose.java
const rules = [
  ['독립 검수', '일에 참여하지 않은 쪽만 승인합니다. 작업한 세션의 승인은 거절됩니다.', '소유자는 관리 웹에서 직접 판정할 수 있습니다.',
   'Independent review', 'Only somebody who took no part in the work approves it. The session that did the work is refused.', 'The owner can decide in the admin web.'],
  ['근거 있는 완료', '이슈와 작업은 통과한 검증 기록이 있어야 완료를 보고할 수 있습니다.', '기본으로 켜져 있습니다. 소유자만 사유를 남기고 넘어갈 수 있습니다.',
   'Completion with evidence', 'Issues and tasks need a passing verification record before they are reported as done.', 'On by default. Only the owner can waive it, with a reason.'],
  ['권한', '세션은 소유자가 허락한 프로젝트에서 허락한 일만 읽고 씁니다.', '권한은 세션마다 줍니다.',
   'Permission', 'A session reads and writes only what the owner granted, in the projects the owner granted.', 'Granted for each session.'],
  ['테스트 케이스', '번호를 붙인 테스트 케이스가 실제 결과로 통과해야 일을 끝낼 수 있습니다.', '기본으로 꺼져 있습니다. 필요한 프로젝트에서 켭니다.',
   'Test cases', 'The numbered test cases of the work have to pass with real results before the work is done.', 'Off by default. Turn it on for the projects that need it.'],
  ['작업 규칙', '프로젝트 규칙의 최신판을 읽은 다음에야 일을 이어 갈 수 있게 합니다.', '기본은 알리기만 합니다. 강제하도록 바꿀 수 있습니다.',
   'Work rules', 'Work goes on only after the current revision of the project’s rules was read.', 'By default it only notifies. You can make it binding.'],
  ['이력', '누가 무엇을 왜 바꿨는지 남기고, 나중에 고칠 수 없게 합니다.', '서비스의 데이터베이스 계정에는 이력을 수정하거나 삭제할 권한이 없습니다.',
   'History', 'It keeps who changed what and why, and it cannot be changed afterwards.', 'The database account of the services has no right to update or delete history.'],
];

const shelves = [
  ['처음 설치할 때', 'Installing', [
    ['installation', 'linux-서버', 'linux-server', 'Linux 서버에 설치', 'Install on a Linux server'],
    ['installation', 'windows-개인-pc-또는-서버', 'windows-a-personal-pc-or-a-server', 'Windows PC나 서버에 설치', 'Install on a Windows PC or server'],
    ['docker', '시작하기-전에', 'before-you-begin', 'Docker Compose로 설치 (Linux)', 'Install with Docker Compose (Linux)'],
    ['installation', '릴리스-검증', 'verifying-a-release', '릴리스 서명 확인', 'Verify a release']]],
  ['에이전트를 연결할 때', 'Connecting agents', [
    ['client-hooks', '상주-프로그램을-거쳐-연결', 'connect-through-the-resident-program', 'Claude Code, Codex, Antigravity 연결', 'Connect Claude Code, Codex or Antigravity'],
    ['remote-mcp-clients', '시작하기-전에', 'before-you-begin', '훅을 못 쓰는 클라이언트는 OAuth로', 'OAuth for clients without the hook'],
    ['client-hooks', '연결-확인', 'verify-the-connection', '연결 확인', 'Check the connection'],
    ['test-adapters', '시험에서-결과까지', 'from-a-test-to-a-result', '테스트 결과 올리기', 'Send test results']]],
  ['매일 쓸 때', 'Everyday use', [
    ['user-guide', '', '', '사용자 가이드', 'User guide'],
    ['workflows', '', '', '실전 활용 가이드', 'Workflows'],
    ['user-guide', '검색과-변경-추적', 'find-records-and-trace-changes', '검색과 변경 추적', 'Find records and trace changes'],
    ['mcp', '프로젝트-권한', 'project-permissions', '프로젝트 권한', 'Project permissions']]],
  ['운영하고 올릴 때', 'Running and upgrading', [
    ['compatibility', '업그레이드-경로', 'upgrade-path', '업그레이드 경로 (18.x는 17.0.2에서)', 'Upgrade path (to 18.x from 17.0.2)'],
    ['operations', '업데이트와-마이그레이션', 'update-and-migrate', '업데이트와 마이그레이션', 'Update and migrate'],
    ['operations', '백업과-복구', 'back-up-and-restore', '백업과 복구', 'Back up and restore'],
    ['operations', '장애-진단', 'diagnose-a-failure', '문제가 생겼을 때', 'Diagnose a failure']]],
];

// ---- Sent to and answered by a running v18.3.0 (author: the working session, claude:1f2e3d4c)
const recorded = {
  "ko": {
    "tool": "ledger_review",
    "author": "claude:1f2e3d4c",
    "arguments": {
      "entity": "task",
      "id": "HRD-T-0002",
      "expected_version": 4,
      "to": "VERIFIED",
      "reason": "직접 시험했고 모두 통과했다",
      "attachment_id": "7642204c-71d9-43f9-bdf7-75bb91c062f7"
    },
    "answer": {
      "schemaVersion": "1.0.0",
      "ok": false,
      "error": {
        "code": "SAME_SESSION",
        "message": "Choose an independent reviewing session. Owners and sessions that contributed to the item, its deliverables, or its reports cannot review that work. Registering an issue by itself is allowed."
      }
    }
  },
  "en": {
    "tool": "ledger_review",
    "author": "claude:1f2e3d4c",
    "arguments": {
      "entity": "task",
      "id": "HRD-T-0002",
      "expected_version": 4,
      "to": "VERIFIED",
      "reason": "I tested it myself and everything passed",
      "attachment_id": "479521ed-7e8c-40e9-afe7-31cf5ed5800b"
    },
    "answer": {
      "schemaVersion": "1.0.0",
      "ok": false,
      "error": {
        "code": "SAME_SESSION",
        "message": "Choose an independent reviewing session. Owners and sessions that contributed to the item, its deliverables, or its reports cannot review that work. Registering an issue by itself is allowed."
      }
    }
  }
};

const pair = (ko, en) => `<span lang="ko">${ko}</span><span lang="en">${en}</span>`;
const link = (doc, at) => docs + doc + (lang() === 'ko' ? '.ko.md' : '.md') + (at ? '#' + encodeURIComponent(at) : '');

// One scene for each rule. Text and capture change sides from one to the next.
const proofs = ['reviews', 'verification', 'grants', 'tests', 'rules', 'history'];
$('rule-list').innerHTML = rules.map((r, i) => `<li id="rule-${i + 1}"><div class="wrap"><div><b class="no">${i + 1} / ${rules.length}</b><h3>${pair(r[0], r[3])}</h3><p>${pair(r[1], r[4])}</p><small>${pair(r[2], r[5])}</small></div><figure><button type="button" data-id="${proofs[i]}"><img width="1180" height="820" loading="lazy" alt=""></button></figure></div></li>`).join('');
$('names').innerHTML = rules.map((r, i) => `<li><a href="#rule-${i + 1}"><b>${i + 1}</b>${pair(r[0], r[3])}</a></li>`).join('');
$('steps').innerHTML = steps.map((s, i) => `<button type="button" data-i="${i}">${pair(s.ko[0], s.en[0])}</button>`).join('');
const layouts = [['phone', '휴대전화', 'Phone'], ['tablet', '태블릿', 'Tablet'], ['desktop', '데스크톱', 'Desktop']].map(([d, ko, en]) => `<button type="button" data-d="${d}">${pair(ko, en)}</button>`).join('');
$('size').innerHTML = $('pick').innerHTML = layouts;

const stage = $('stage'), pane = $('pane'), call = $('call'), wait = $('wait');
const waiting = wait.innerHTML;
let now = 0, chosen = null, frame = null, coming = null, late;

const bar = document.querySelector('.head');
const template = () => root.dataset.device;
const device = () => chosen || template();
const theme = () => root.dataset.theme || (matchMedia('(prefers-color-scheme: dark)').matches ? 'dark' : 'light');

// The layout of the demo keeps a width it is made for. Where the page is narrower, it gets smaller, and below 60% it scrolls.
function fit() {
  const w = stage.clientWidth, d = device();
  // The whole demo, its steps and its captions fit the window, so it takes one stop. In a low window the admin web is drawn smaller.
  const room = innerHeight - bar.offsetHeight - { phone: 64, tablet: 0, desktop: 32 }[template()] - ($('demo').offsetHeight - stage.offsetHeight);
  const height = template() === 'phone' ? Math.max(340, Math.min(700, room)) : Math.max(300, Math.min(d === 'tablet' ? 820 : 760, room));
  const low = template() === 'phone' ? 1 : Math.max(.7, Math.min(1, height / 500));
  const width = (d === 'phone' ? Math.min(w, 440) === w ? w : 390 : d === 'tablet' ? (w >= 744 && w <= 1280 ? w : 1180) : Math.max(w, 1200)) / (d === 'phone' ? 1 : low);
  const scale = d === 'phone' ? low : Math.max(Math.min(1, w / width), .6);
  stage.style.height = height + 'px';
  Object.assign(pane.style, { width: width * scale + 'px', height: height + 'px' });
  for (const f of [frame, coming]) if (f) Object.assign(f.style, { width: width + 'px', height: height / scale + 'px', transform: scale < 1 ? `scale(${scale})` : 'none' });
}

// A step gets a new frame. The one before it stays in sight until the new one has drawn its page.
function open(step) {
  coming?.remove();
  coming = document.createElement('iframe');
  coming.title = 'Veridger 18.3.0 demo';
  coming.name = JSON.stringify({ l: lang(), s: step.s, d: device(), u: step.u, t: theme() });
  coming.src = 'demo/index.html' + (step.h || '');
  coming.style.visibility = 'hidden';
  // With the pointer over the demo, the wheel scrolls the demo first and then the page
  coming.onload = e => { try { e.target.contentWindow.addEventListener('wheel', roll, { passive: false }); } catch {} };
  wait.innerHTML = waiting;
  wait.hidden = !!frame;
  pane.append(coming);
  fit();
  clearTimeout(late);
  late = setTimeout(() => { if (!coming) return; wait.hidden = false; wait.innerHTML = pair('데모 화면이 아직 열리지 않았습니다. 페이지를 새로고침해 주세요.', 'The demo has not opened yet. Please reload the page.'); }, 25000);
}
addEventListener('message', e => {
  if (!coming || e.source !== coming.contentWindow || !e.data?.veridgerDemo) return;
  clearTimeout(late);
  frame?.remove();
  frame = coming; coming = null;
  frame.style.visibility = '';
  wait.hidden = true;
});

function show(i) {
  now = i;
  const step = steps[i], [, title, text] = step[lang()];
  $('say-title').textContent = title; $('say-text').textContent = text;
  for (const b of $('steps').children) b.dataset.i == i ? b.setAttribute('aria-current', 'step') : b.removeAttribute('aria-current');
  const tab = $('steps').children[i];
  $('steps').scrollTo({ left: tab.offsetLeft - $('steps').offsetLeft - 60 });
  $('count').textContent = `${i + 1} / ${steps.length}`;
  $('prev').disabled = i === 0; $('next').disabled = i === steps.length - 1;
  call.hidden = !step.call;
  if (step.call) {
    coming?.remove(); coming = null; clearTimeout(late);
    if (frame) frame.style.visibility = 'hidden';
    const r = recorded[lang()];
    $('asked').textContent = r.author + '\n' + r.tool + ' ' + JSON.stringify(r.arguments, null, 2);
    $('answered').innerHTML = JSON.stringify(r.answer, null, 2).replace(/[<&]/g, c => c === '<' ? '&lt;' : '&amp;').replace(/"ok": false|"SAME_SESSION"/g, '<span class="no">$&</span>');
    fit();
  } else open(step);
}
function pressed() {
  for (const b of $('size').children) b.setAttribute('aria-pressed', b.dataset.d === device());
}
function speak(l) {
  root.lang = l;
  document.title = l === 'ko' ? 'Veridger 둘러보기' : 'Take a look at Veridger';
  $('to-ko').setAttribute('aria-pressed', l === 'ko'); $('to-en').setAttribute('aria-pressed', l === 'en');
  $('docs').innerHTML = shelves.map(([ko, en, rows]) => `<section><h3>${l === 'ko' ? ko : en}</h3><ul>${rows.map(r => `<li><a href="${link(r[0], l === 'ko' ? r[1] : r[2])}">${l === 'ko' ? r[3] : r[4]}</a></li>`).join('')}</ul></section>`).join('');
  for (const a of document.querySelectorAll('a[data-doc]')) a.href = link(a.dataset.doc);
  for (const a of document.querySelectorAll('a[data-file]')) a.href = 'https://github.com/jaeseongs95/veridger/blob/v18.3.0/' + a.dataset.file + (l === 'ko' ? '.ko.md' : '.md');
  gallery(); art();
  $('terms').href = 'https://github.com/jaeseongs95/veridger/blob/v18.3.0/ADDITIONAL-TERMS' + (l === 'ko' ? '.ko' : '') + '.md';
  show(now);
}

$('steps').onclick = e => { const b = e.target.closest('button'); if (b) show(+b.dataset.i); };
$('prev').onclick = () => show(Math.max(0, now - 1));
$('next').onclick = () => show(Math.min(steps.length - 1, now + 1));
$('size').onclick = e => { const b = e.target.closest('button'); if (b) { chosen = b.dataset.d; pressed(); steps[now].call ? show(0) : show(now); } };
$('to-ko').onclick = () => speak('ko');
$('to-en').onclick = () => speak('en');
addEventListener('hashchange', () => { const h = location.hash.slice(1); if ((h === 'ko' || h === 'en') && h !== lang()) speak(h); });

// ---- The captures: phone and tablet swipe through one layout, the desktop picks a screen from a list and a layout above it
const sizes = { phone: [390, 844], tablet: [1180, 820], desktop: [1366, 768] };
const names = { phone: ['휴대전화', 'Phone'], tablet: ['태블릿', 'Tablet'], desktop: ['데스크톱', 'Desktop'] };
const screens = [
  ['overview', '개요', '진행 중인 마일스톤과 지금 처리할 일', 'Overview', 'Active milestones and what needs attention now'],
  ['milestone', '마일스톤', '릴리스까지 남은 이슈, 작업, 명세', 'Milestone', 'Issues, tasks and specs left before the release'],
  ['issue', '이슈', '언제 어디서 관찰했는지 모은 사례', 'Issue', 'Each time the problem was seen'],
  ['task', '작업', '완료 보고에 붙은 산출물', 'Task', 'The deliverables behind a completed task'],
  ['tests', '테스트', '단위, 통합, 종단간, 수동 테스트 케이스', 'Tests', 'Unit, integration, end-to-end and manual test cases'],
  ['verification', '검증', '무엇을 점검했고 결과가 어땠는지', 'Verification', 'What was checked and how it came out'],
  ['reviews', '검수', '다른 세션의 승인을 기다리는 일', 'Reviews', 'Work that waits for another session'],
  ['history', '이력', '작업을 만든 때부터 승인까지의 변경', 'History', 'Every change from creation to approval'],
  ['adr', '결정 기록', '이전 결정을 대체한 관계', 'Decision record', 'Which decision replaced which'],
  ['grants', '세션 권한', '세션마다 준 프로젝트 권한', 'Session grants', 'What each session may do'],
];
let picked = null, screen = 0;
const figure = (s, d) => {
  const ko = lang() === 'ko', [w, h] = sizes[d], name = names[d][ko ? 0 : 1], title = ko ? s[1] : s[3];
  return `<figure class="${d}"><button type="button" aria-label="${title}, ${name}, ${ko ? '크게 보기' : 'enlarge'}"><img src="shots/${s[0]}-${d}-${lang()}.png" width="${w}" height="${h}" loading="lazy" alt="${title}, ${name}"></button>`;
};
function gallery() {
  const ko = lang() === 'ko', d = picked || template();
  for (const b of $('pick').children) b.setAttribute('aria-pressed', b.dataset.d === d);
  if (template() === 'desktop') {
    $('shots').innerHTML = `<div class="list" role="group">${screens.map((s, i) => `<button type="button" data-i="${i}" aria-pressed="${i === screen}">${ko ? s[1] : s[3]}</button>`).join('')}</div>
      ${figure(screens[screen], d)}<figcaption>${ko ? screens[screen][2] : screens[screen][4]}</figcaption></figure>`;
  } else {
    $('shots').innerHTML = `<div class="reel" tabindex="0">${screens.map(s => figure(s, d) + `<figcaption><b>${ko ? s[1] : s[3]}</b> ${ko ? s[2] : s[4]}</figcaption></figure>`).join('')}</div>
      <div class="turn"><button type="button" data-by="-1">${ko ? '이전 화면' : 'Previous'}</button><button type="button" data-by="1">${ko ? '다음 화면' : 'Next'}</button></div>`;
  }
}
const turn = by => { const r = document.querySelector('.reel'); r.scrollBy({ left: by * (r.children[1].offsetLeft - r.children[0].offsetLeft), behavior: root.classList.contains('moves') ? 'smooth' : 'auto' }); };
$('pick').onclick = e => { const b = e.target.closest('button'); if (b) { picked = b.dataset.d; gallery(); } };
$('shots').onclick = e => {
  const b = e.target.closest('button');
  if (!b) return;
  if (b.dataset.i) { screen = +b.dataset.i; gallery(); document.querySelector(`.list [data-i="${screen}"]`).focus({ preventScroll: true }); }
  else if (b.dataset.by) turn(+b.dataset.by);
  else enlarge(b.querySelector('img'));
};
function enlarge(img) { $('large-img').src = img.src; $('large-img').alt = img.alt; $('large-img').width = +img.getAttribute('width'); $('large-img').height = +img.getAttribute('height'); $('large').showModal(); }
$('shots').onkeydown = e => { if (e.target.classList.contains('reel') && /^Arrow(Left|Right)$/.test(e.key)) { e.preventDefault(); turn(e.key === 'ArrowLeft' ? -1 : 1); } };
$('shut').onclick = () => $('large').close();
$('large').onclick = e => { if (e.target === $('large')) $('large').close(); };

// ---- The three layouts, one tab each: click, or the arrow keys, Home and End
const kinds = [...$('kinds').children];
let layout = null;
function tab(d, focus) {
  layout = d;
  for (const b of kinds) {
    const on = b.dataset.d === d;
    b.setAttribute('aria-selected', on); b.tabIndex = on ? 0 : -1;
    $('panel-' + b.dataset.d).hidden = !on;
    if (on && focus) b.focus({ preventScroll: true });
  }
}
function captures() {
  const ko = lang() === 'ko';
  $('peek').src = `shots/overview-tablet-${lang()}.png`;
  $('peek').alt = ko ? 'Veridger 관리 화면의 개요' : 'The overview of the Veridger admin web';
  for (const { dataset: { d } } of kinds) {
    const img = $('art-' + d);
    img.src = `shots/overview-${d}-${lang()}.png`;
    img.alt = `${ko ? '개요' : 'Overview'}, ${names[d][ko ? 0 : 1]}`;
    img.parentElement.setAttribute('aria-label', `${img.alt}, ${ko ? '크게 보기' : 'enlarge'}`);
  }
  for (const b of $('rule-list').querySelectorAll('button')) {
    const s = b.dataset.id === 'rules' ? ['rules', '작업 규칙', '', 'Work rules'] : screens.find(x => x[0] === b.dataset.id), img = b.firstChild;
    img.src = `shots/${s[0]}-tablet-${lang()}.png`;
    img.alt = ko ? s[1] : s[3];
    b.setAttribute('aria-label', `${img.alt}, ${ko ? '크게 보기' : 'enlarge'}`);
  }
  tab(layout || template());
}
$('rule-list').onclick = e => { const b = e.target.closest('button'); if (b) enlarge(b.firstChild); };
$('kinds').onclick = e => { const b = e.target.closest('button'); if (b) tab(b.dataset.d); };
$('kinds').onkeydown = e => {
  const n = kinds.length, i = kinds.findIndex(b => b.dataset.d === layout), to = { ArrowRight: (i + 1) % n, ArrowLeft: (i + n - 1) % n, Home: 0, End: n - 1 }[e.key];
  if (to !== undefined) { e.preventDefault(); tab(kinds[to].dataset.d, true); }
};
for (const b of kinds) $('art-' + b.dataset.d).parentElement.onclick = () => enlarge($('art-' + b.dataset.d));

// ---- Motion: the page moves on like a gear, one stop at a time. Scroll snapping holds it at the stops, whatever moved it: keys, touch, the scrollbar.
// The wheel is counted out below, because a wheel that keeps turning would run through the stops without a pause.
const calm = matchMedia('(prefers-reduced-motion: reduce)'), coarse = matchMedia('(pointer: coarse)');
const moves = () => root.classList.contains('moves');
function art() {
  const ko = lang() === 'ko';
  $('motion').hidden = !calm.matches || innerHeight < 520;
  $('motion').textContent = moves() ? (ko ? '스크롤 움직임 끄기' : 'Turn scroll motion off') : (ko ? '스크롤 움직임 켜기' : 'Turn scroll motion on');
  captures();
  // Scenes and stops are laid out before the snapping starts, or the browser would jump to the first place it finds.
  // Too low for it, like a phone on its side: the page scrolls freely
  const live = moves() && innerHeight >= 520, y = scrollY, was = root.classList.contains('live');
  root.classList.toggle('live', live);
  root.classList.add('glide');
  root.style.setProperty('--foot', document.querySelector('footer').offsetHeight + 'px');
  fold(); fit(); stops();
  if (live !== was && y < 40) scrollTo({ top: 0, behavior: 'instant' });
  root.classList.remove('glide');
}
let places = [], gliding = 0, held = 0, inside = 0, rolls = [], lastRoll = 0;
const GLIDE = 460, HOLD = 280; // ms: the way to the next stop, and the rest there before the wheel counts again
// The strip at the side: one tooth for each stop, a long one where a section starts, the current one lit
function teeth() {
  const show = root.classList.contains('live') && places.length > 1;
  $('teeth').hidden = !show;
  if (show && $('teeth').children.length !== places.length) $('teeth').innerHTML = places.map(p => `<i${/\d$|^end$/.test(p.key) ? '' : ' class="long"'}></i>`).join('');
  tooth();
}
const nearest = () => places.reduce((n, p, i) => Math.abs(p.y - scrollY) < Math.abs(places[n].y - scrollY) ? i : n, 0);
function tooth(i = places.length ? nearest() : 0) {
  // On a tablet the demo and the gallery reach from edge to edge, so the strip makes room for them
  $('teeth').classList.toggle('off', /^(demo|all)$/.test(places[i]?.key));
  [...$('teeth').children].forEach((e, n) => e.classList.toggle('on', n === i));
}
function glide(to, from) {
  const y0 = scrollY, way = places[to].y - y0, start = performance.now(), mine = ++gliding;
  held = start + GLIDE + HOLD;
  root.classList.add('glide'); // no snapping on the way
  const a = places[from].els, b = places[to].els, side = Math.sign(way);
  for (const e of a) if (!b.includes(e)) e.animate([{ opacity: 1 }, { opacity: .12, offset: .45 }, { opacity: 1 }], { duration: GLIDE + 120, easing: 'ease-in-out' });
  for (const e of b) if (!a.includes(e)) e.animate([{ opacity: .08, transform: `translateY(${side * 90}px) scale(.94)` }, { opacity: 1, transform: 'none' }], { duration: GLIDE + 80, easing: 'cubic-bezier(.2,.9,.25,1)' });
  tooth(to);
  const frame = now => {
    if (mine !== gliding) return;
    // It runs a few pixels past the stop and falls back into it
    const t = Math.min(1, Math.max(0, now - start) / GLIDE) - 1, s = Math.min(1.1, 420 / Math.abs(way));
    scrollTo({ top: y0 + way * (1 + (s + 1) * t * t * t + s * t * t), behavior: 'instant' });
    if (t < 0) requestAnimationFrame(frame); else root.classList.remove('glide');
  };
  requestAnimationFrame(frame);
}
// A key, a click or a touch on the way takes over at once
const letGo = () => { if (root.classList.contains('glide')) { gliding++; held = 0; root.classList.remove('glide'); } };
// Whether something under the pointer still has content to scroll to
function scrolls(e, down, page) {
  for (; e && e.nodeType === 1; e = e.parentElement) {
    if (e === page) return down ? e.scrollTop + e.clientHeight < e.scrollHeight - 2 : e.scrollTop > 2;
    if (e === document.body || e === root) return false;
    if (e.scrollHeight > e.clientHeight + 2 && /auto|scroll/.test(e.ownerDocument.defaultView.getComputedStyle(e).overflowY) && (down ? e.scrollTop + e.clientHeight < e.scrollHeight - 2 : e.scrollTop > 2)) return true;
  }
  return false;
}
function roll(e) {
  // Zooming, sideways scrolling and an enlarged capture stay as they are
  if (!root.classList.contains('live') || e.ctrlKey || e.metaKey || e.shiftKey || !e.deltaY || Math.abs(e.deltaX) > Math.abs(e.deltaY) || $('large').open) return;
  const now = performance.now(), down = e.deltaY > 0, size = Math.abs(e.deltaY), from = e.target.nodeType === 1 ? e.target : e.target.parentElement;
  if (scrolls(from, down, from && from.ownerDocument !== document ? from.ownerDocument.scrollingElement : null)) { inside = now; return; }
  const i = nearest(), next = down ? places.findIndex(p => p.y > scrollY + 8) : places.findLastIndex(p => p.y < scrollY - 8);
  if (next < 0 && now >= held) return;
  e.preventDefault();
  if (now - lastRoll > 200) rolls = [];
  lastRoll = now;
  rolls.push(size); if (rolls.length > 60) rolls.shift();
  // The end of a list inside the demo is not the start of the next step: that takes a new turn of the wheel
  if (now - inside < 220) { inside = now; return; }
  if (now < held || next < 0) return;
  // A trackpad keeps sending after the fingers have left, less and less. That tail does not count; a wheel's even clicks do.
  const mean = l => l.reduce((n, x) => n + x, 0) / l.length, click = size >= 50 && e.wheelDeltaY && Math.abs(e.wheelDeltaY) % 120 === 0;
  if (!click && mean(rolls.slice(-8)) < mean(rolls) * .98) return;
  glide(next, i);
}
addEventListener('wheel', roll, { passive: false });
for (const type of ['keydown', 'pointerdown', 'touchstart']) addEventListener(type, letGo, { passive: true });
addEventListener('scroll', () => { if (!root.classList.contains('glide')) tooth(); }, { passive: true });
// A section of two parts is one scene where the window is tall enough for both, and two scenes otherwise
function fold() {
  for (const id of ['design', 'making', 'start']) {
    const s = $(id);
    s.classList.remove('whole');
    if (!root.classList.contains('live') || template() === 'phone') continue;
    s.classList.add('whole', 'measure');
    const fits = s.offsetHeight <= innerHeight - bar.offsetHeight - 40;
    s.classList.remove('measure');
    s.classList.toggle('whole', fits);
  }
}
// Where the page rests: one scene fills the window below the bar, so nothing of its neighbours shows. A scene that is still
// longer gets further stops, each at the start of the block that did not fit. Under a finger it scrolls freely inside.
function stops() {
  const live = root.classList.contains('live'), phone = template() === 'phone', top = bar.offsetHeight, view = innerHeight - top - (phone ? 64 : 0);
  // By layout, not by what is drawn at the moment
  const at = e => { let y = 0; for (let x = e; x; x = x.offsetParent) y += x.offsetTop; return y; };
  const list = [];
  if (live) {
    const scenes = [['hero', [$('hero')]], ['demo', [document.querySelector('.hold-demo')]]];
    for (const s of document.querySelectorAll('main > section, #limits')) {
      const parts = [...s.querySelectorAll('.part, #rule-list > li')];
      if (phone || s.classList.contains('whole')) scenes.push([s.id, [s], parts]);
      else parts.forEach((e, i) => scenes.push([s.id + (i || ''), [e]]));
    }
    for (const [key, [e], els = [e]] of scenes) {
      const y = at(e), h = e.offsetHeight;
      list.push([key, y, h > view + 2 && coarse.matches ? h : 0, els]);
      if (h <= view + 2 || coarse.matches) continue;
      const blocks = [...e.querySelectorAll('h2, h3, p, li, figure, blockquote, .say, .stage, .under, .box, .get, .pick, .shots')].filter(x => x.offsetParent && !x.closest('.stage > *')).map(x => [at(x), at(x) + x.offsetHeight]).filter(x => x[1] - x[0] < view);
      for (let from = y, n = 1; from + view < y + h - 2 && n < 12; n++) {
        const cut = blocks.filter(x => x[0] > from + 40 && x[1] > from + view - 8).map(x => x[0] - 20);
        from = Math.min(y + h - view, cut.length ? Math.min(...cut) : Infinity, from + view * .9);
        list.push([key + '+' + n, from, 0, els]);
      }
    }
    list.push(['end', document.body.offsetHeight - innerHeight + top, 0, [$('limits').querySelector('.wrap')]]);
  }
  const end = Math.max(0, document.documentElement.scrollHeight - innerHeight);
  places = [];
  for (const [key, y, , els] of list) { const to = Math.round(Math.max(0, Math.min(end, y - top))); if (!places.length || to > places[places.length - 1].y + 4) places.push({ y: to, key, els }); }
  teeth();
  const had = new Map([...document.querySelectorAll('.stop')].map(e => [e.dataset.at, e]));
  for (const [key, y, h] of list) {
    const e = had.get(key) || document.body.appendChild(Object.assign(document.createElement('i'), { className: 'stop' }));
    had.delete(key); e.dataset.at = key; e.style.top = y + 'px'; e.style.height = Math.max(1, h) + 'px';
  }
  for (const e of had.values()) e.remove();
}
let wide = innerWidth;
addEventListener('resize', () => { const low = innerHeight < 520 || !moves(); if (low === root.classList.contains('live') || innerWidth !== wide) { wide = innerWidth; art(); } else { fold(); if (template() !== 'phone') fit(); stops(); } });
document.fonts?.ready.then(() => { fold(); stops(); });
calm.addEventListener('change', () => { root.classList.toggle('moves', !calm.matches); art(); });
$('motion').onclick = () => {
  const on = root.classList.toggle('moves');
  try { localStorage.setItem('veridger-motion', on ? 'on' : 'off'); } catch {}
  art();
};
// The length of the page changes with the language, the demo step and the images that arrive
new ResizeObserver(() => stops()).observe(document.body);

let kind = template(), shade = theme(), last = 0;
const onSize = new ResizeObserver(() => {
  pickTemplate();
  if (template() !== kind) { kind = template(); chosen = picked = null; gallery(); art(); pressed(); fit(); if (!steps[now].call) show(now); }
  if (stage.clientWidth !== last) { last = stage.clientWidth; pressed(); fit(); }
});
speak(lang());
onSize.observe(root);
// The height of the bar at the top, so that a link lands with its section right below it
new ResizeObserver(() => root.style.setProperty('--bar', bar.offsetHeight + 'px')).observe(bar);
// The bars mark the section in the middle of the window
const seen = new IntersectionObserver(list => {
  for (const e of list) if (e.isIntersecting) for (const a of document.querySelectorAll('.tabs a, .links .sec')) a.hash === '#' + (e.target.dataset.of || e.target.id || 'demo') ? a.setAttribute('aria-current', 'true') : a.removeAttribute('aria-current');
}, { rootMargin: '-45% 0px -54% 0px' });
for (const s of document.querySelectorAll('.top, main > section, #limits')) seen.observe(s);
const recolor = () => { if (theme() !== shade) { shade = theme(); if (!steps[now].call) show(now); } };
const onTheme = new MutationObserver(recolor);
onTheme.observe(root, { attributeFilter: ['data-theme'] });
matchMedia('(prefers-color-scheme: dark)').addEventListener('change', recolor);
}
