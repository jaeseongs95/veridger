{
const $ = id => document.getElementById(id);
const root = document.documentElement;
const lang = () => root.lang;
const ko = lang() === 'ko';
// The files stand beside this script, whatever address the page has
const base = new URL('.', document.currentScript.src).href;

// ---- The guided tour: the page brings the texts, and each step opens one recorded page of the demo (s: before or after the approval)
const steps = [
  { s: 'before', u: '/?project=harbor' },
  { s: 'before', u: '/tasks/detail?id=HRD-T-0002' },
  { s: 'before', u: '/verifications/HRD-VER-0004', h: '#items' },
  { call: true },
  { s: 'before', u: '/reviews?project=harbor' },
  { s: 'after', u: '/tasks/detail?id=HRD-T-0002' },
  { s: 'after', u: '/history?project=harbor&entity=task&entityId=HRD-T-0002' },
  { s: 'after', u: '/?project=harbor' },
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

const tour = [...$('tour').children];
$('steps').innerHTML = tour.map((li, i) => `<button type="button" data-i="${i}">${li.dataset.name}</button>`).join('');
$('size').innerHTML = [['phone', '휴대전화', 'Phone'], ['tablet', '태블릿', 'Tablet'], ['desktop', '데스크톱', 'Desktop']].map(([d, k, e]) => `<button type="button" data-d="${d}">${ko ? k : e}</button>`).join('');

const stage = $('stage'), pane = $('pane'), call = $('call'), wait = $('wait');
const waiting = wait.innerHTML;
let now = 0, chosen = null, frame = null, coming = null, late;
const template = () => root.dataset.device;
const device = () => chosen || template();
const theme = () => root.dataset.theme || (matchMedia('(prefers-color-scheme: dark)').matches ? 'dark' : 'light');

// The demo has all the room below the guide. On a phone it is the phone layout in its real size. Elsewhere a layout keeps
// a width it is made for: where the window is narrower or very low it is drawn smaller, and below 60% it scrolls sideways.
function fit() {
  const w = stage.clientWidth, height = stage.clientHeight, d = device();
  let width = w, scale = 1;
  if (template() !== 'phone') {
    const low = Math.max(.7, Math.min(1, height / 500));
    width = d === 'phone' ? 390 : (d === 'tablet' ? (w >= 744 && w <= 1280 ? w : 1180) : Math.max(w, 1200)) / low;
    scale = d === 'phone' ? low : Math.max(Math.min(1, w / width), .6);
  }
  Object.assign(pane.style, { width: width * scale + 'px', height: height + 'px' });
  for (const f of [frame, coming]) if (f) Object.assign(f.style, { width: width + 'px', height: height / scale + 'px', transform: scale < 1 ? `scale(${scale})` : 'none' });
}

// A step gets a new frame. The one before it stays in sight until the new one has drawn its page.
function open(step) {
  coming?.remove();
  coming = document.createElement('iframe');
  coming.title = 'Veridger 18.3.0 demo';
  coming.name = JSON.stringify({ l: lang(), s: step.s, d: device(), u: step.u, t: theme() });
  coming.src = base + '../demo/index.html' + (step.h || '');
  coming.style.visibility = 'hidden';
  // On a phone the guide lies over the top of the demo, and makes way as soon as the demo is touched
  coming.onload = e => { try { e.target.contentWindow.addEventListener('pointerdown', () => { if (template() === 'phone') unfold(false); }, true); } catch {} };
  wait.innerHTML = waiting;
  wait.hidden = !!frame;
  pane.append(coming);
  fit();
  clearTimeout(late);
  late = setTimeout(() => { if (!coming) return; wait.hidden = false; wait.textContent = ko ? '데모 화면이 아직 열리지 않았습니다. 페이지를 새로고침해 주세요.' : 'The demo has not opened yet. Please reload the page.'; }, 25000);
}
addEventListener('message', e => {
  if (!coming || e.source !== coming.contentWindow || !e.data?.veridgerDemo) return;
  clearTimeout(late);
  frame?.remove();
  frame = coming; coming = null;
  frame.style.visibility = '';
  wait.hidden = true;
});

function unfold(on) {
  $('say').classList.toggle('folded', !on);
  $('fold').setAttribute('aria-expanded', on);
}
$('fold').onclick = () => unfold($('say').classList.contains('folded'));

function show(i) {
  now = i;
  const step = steps[i];
  tour.forEach((li, n) => { li.hidden = n !== i; });
  $('name').textContent = tour[i].dataset.name;
  for (const b of $('steps').children) b.dataset.i == i ? b.setAttribute('aria-current', 'step') : b.removeAttribute('aria-current');
  const tab = $('steps').children[i];
  $('steps').scrollTo({ left: tab.offsetLeft - $('steps').offsetLeft - 60 });
  $('count').textContent = $('at').textContent = `${i + 1} / ${steps.length}`;
  $('prev').disabled = i === 0; $('next').disabled = i === steps.length - 1;
  $('note').hidden = i !== 0;
  $('note').nextElementSibling.hidden = i !== 0 && i !== steps.length - 1;
  unfold(true);
  call.hidden = !step.call;
  if (step.call) {
    coming?.remove(); coming = null; clearTimeout(late);
    if (frame) frame.style.visibility = 'hidden';
    const r = recorded[lang()];
    $('asked').textContent = r.author + '\n' + r.tool + ' ' + JSON.stringify(r.arguments, null, 2);
    $('answered').innerHTML = JSON.stringify(r.answer, null, 2).replace(/[<&]/g, c => c === '<' ? '&lt;' : '&amp;').replace(/"ok": false|"SAME_SESSION"/g, '<span class="no">$&</span>');
    call.scrollTop = 0;
    fit();
  } else open(step);
}

// Back goes through the pages opened inside the demo, then to the step before, then off this page. A frame that is replaced
// takes its pages out of the history first, or Back would have to be pressed once for each of them with nothing to see.
let busy = false;
async function rewind() {
  let n = 0;
  try { n = frame?.contentWindow.demoDepth?.() || 0; } catch {}
  if (!n) return;
  const inner = frame.contentWindow;
  await new Promise(done => { inner.addEventListener('popstate', done, { once: true }); setTimeout(done, 400); history.go(-n); });
}
async function go(i, add) {
  if (busy) return;
  busy = true;
  await rewind();
  if (add) history.pushState({ step: i }, ''); else history.replaceState({ step: i }, '');
  busy = false;
  show(i);
}
addEventListener('popstate', () => {
  const i = history.state?.step;
  if (!busy && i !== undefined && i !== now) show(i);
});

function pressed() {
  for (const b of $('size').children) b.setAttribute('aria-pressed', b.dataset.d === device());
}
$('steps').onclick = e => { const b = e.target.closest('button'); if (b && +b.dataset.i !== now) go(+b.dataset.i, true); };
$('prev').onclick = () => go(Math.max(0, now - 1), true);
$('next').onclick = () => go(Math.min(steps.length - 1, now + 1), true);
$('size').onclick = e => { const b = e.target.closest('button'); if (b) { chosen = b.dataset.d; pressed(); go(steps[now].call ? 0 : now, false); } };
// The other language opens at the same step
$('other').onclick = () => { $('other').hash = now ? 'step-' + (now + 1) : ''; };

pressed();
const first = history.state?.step ?? Math.max(0, Math.min(steps.length, +location.hash.replace('#step-', '') || 1) - 1);
history.replaceState({ step: first }, '', location.pathname);
show(first);

let kind = template(), shade = theme();
new ResizeObserver(() => {
  pickTemplate();
  if (template() !== kind) { kind = template(); chosen = null; pressed(); if (!steps[now].call) go(now, false); }
  fit();
}).observe(stage);
// The refused request starts below the guide where the guide lies over it
new ResizeObserver(() => stage.style.setProperty('--guide', $('say').offsetHeight + 'px')).observe($('say'));
const recolor = () => { if (theme() !== shade) { shade = theme(); if (!steps[now].call) go(now, false); } };
new MutationObserver(recolor).observe(root, { attributeFilter: ['data-theme'] });
matchMedia('(prefers-color-scheme: dark)').addEventListener('change', recolor);
}
