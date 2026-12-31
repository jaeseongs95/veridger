{
const $ = id => document.getElementById(id);
const root = document.documentElement;
const lang = () => root.lang;
// The files stand beside this script, whatever address the page has
const base = new URL('.', document.currentScript.src).href;

const bar = document.querySelector('.head');
const template = () => root.dataset.device;

// The other language opens at the same section
let section = '', leaves = [], now = 0;
$('other').onclick = () => { const at = leaves[now]?.id || section; $('other').hash = at === 'hero' ? '' : at; };

// ---- The captures: the desktop picks a screen from a list and a layout above it, the tablet swipes through one layout, and the phone picks from ten small pictures
const sizes = { phone: [390, 844], tablet: [1180, 820], desktop: [1366, 768] };
const ko = lang() === 'ko', names = ko ? { phone: '휴대전화', tablet: '태블릿', desktop: '데스크톱' } : { phone: 'Phone', tablet: 'Tablet', desktop: 'Desktop' };
// The page brings the ten screens with their names and texts. From here on they are drawn for the template and the layout.
const screens = [...$('shots').querySelectorAll('figure')].map(f => ({ id: f.dataset.id, name: f.querySelector('b').textContent, text: f.querySelector('figcaption').lastChild.textContent.trim(), alt: f.querySelector('img').alt }));
let picked = null, screen = 0;
const figure = (s, d) => {
  const [w, h] = sizes[d];
  return `<figure class="${d}"><button type="button" aria-label="${s.name}, ${names[d]}, ${ko ? '크게 보기' : 'enlarge'}"><img src="${base}shots/${s.id}-${d}-${lang()}.webp" width="${w}" height="${h}" loading="lazy" alt="${s.alt} (${names[d]})"></button>`;
};
// A phone held upright shows one thing at a time. The size it goes by is the small viewport, with the address bar out, so it stays the same while that bar folds away.
const probe = document.body.appendChild(Object.assign(document.createElement('i'), { className: 'probe' }));
const shape = () => { const h = probe.offsetHeight; return template() === 'phone' && h > innerWidth && h >= 460 ? innerWidth + 'x' + h : ''; };
function gallery() {
  const d = picked || template();
  for (const b of $('pick').children) b.setAttribute('aria-pressed', b.dataset.d === d);
  $('pick').hidden = template() === 'phone'; // the section above has just shown the three layouts
  if (template() === 'phone') {
    const tile = i => `<button type="button" data-walk="${i}" aria-label="${screens[i].name}, ${ko ? '크게 보기' : 'enlarge'}"><img src="${base}shots/${screens[i].id}-phone-${lang()}.webp" width="390" height="844" loading="lazy" alt=""><span>${screens[i].name}</span></button>`;
    // One screen at a time, they go by what belongs together: where things stand, the records of the work, and who checked and decided
    $('shots').innerHTML = (shape() ? [[0, 1], [2, 3, 4, 5], [6, 7, 8, 9]] : [screens.map((s, i) => i)]).map(l => `<div><div class="tiles">${l.map(tile).join('')}</div></div>`).join('');
  } else if (template() === 'desktop') {
    $('shots').innerHTML = `<div class="list" role="group">${screens.map((s, i) => `<button type="button" data-i="${i}" aria-pressed="${i === screen}">${s.name}</button>`).join('')}</div>
      ${figure(screens[screen], d)}<figcaption>${screens[screen].text}</figcaption></figure>`;
  } else {
    $('shots').innerHTML = `<div class="reel" tabindex="0">${screens.map(s => figure(s, d) + `<figcaption><b>${s.name}</b> ${s.text}</figcaption></figure>`).join('')}</div>
      <div class="turn"><button type="button" data-by="-1">${ko ? '이전 화면' : 'Previous'}</button><button type="button" data-by="1">${ko ? '다음 화면' : 'Next'}</button></div>`;
  }
}
const turn = by => { const r = document.querySelector('.reel'); r.scrollBy({ left: by * pace(r), behavior: root.classList.contains('moves') ? 'smooth' : 'auto' }); };
const pace = r => r.children[1].offsetLeft - r.children[0].offsetLeft;
$('pick').onclick = e => {
  const b = e.target.closest('button');
  if (!b) return;
  // The same screen stays in front in the other layout
  const was = document.querySelector('.reel'), at = was ? Math.round(was.scrollLeft / pace(was)) : 0;
  picked = b.dataset.d; gallery();
  const reel = document.querySelector('.reel');
  if (reel && at) reel.scrollTo({ left: at * pace(reel), behavior: 'instant' });
};
$('shots').onclick = e => {
  const b = e.target.closest('button');
  if (!b) return;
  if (b.dataset.i) { screen = +b.dataset.i; gallery(); document.querySelector(`.list [data-i="${screen}"]`).focus({ preventScroll: true }); }
  else if (b.dataset.by) turn(+b.dataset.by);
  else if (b.dataset.walk) walk(+b.dataset.walk);
  else enlarge(b.querySelector('img'));
};
function draw(src, alt, w, h) { const i = $('large-img'); i.src = src; i.alt = alt; i.width = w; i.height = h; i.parentElement.scrollTo(0, 0); if (!$('large').open) $('large').showModal(); }
function enlarge(img) { $('walk').hidden = true; draw(img.src, img.alt, +img.getAttribute('width'), +img.getAttribute('height')); }
// On a phone the enlarged screens lead on to each other, and the last one to the first
let step = 0;
function walk(i) {
  step = (i + screens.length) % screens.length;
  const s = screens[step];
  $('walk').hidden = false; $('walk-name').textContent = `${s.name} ${step + 1}/${screens.length}`; $('walk-text').textContent = s.text;
  draw(`${base}shots/${s.id}-phone-${lang()}.webp`, s.alt, ...sizes.phone);
}
$('back').onclick = () => walk(step - 1);
$('forth').onclick = () => walk(step + 1);
$('shots').onkeydown = e => { if (e.target.classList.contains('reel') && /^Arrow(Left|Right)$/.test(e.key)) { e.preventDefault(); turn(e.key === 'ArrowLeft' ? -1 : 1); } };
$('shut').onclick = () => $('large').close();
$('large').onclick = e => { if (e.target === $('large')) $('large').close(); };

// ---- The three layouts, one tab each: click, or the arrow keys, Home and End. On a phone held upright they also stand side by side for the finger (swipe), and the tabs follow it.
const kinds = [...$('kinds').children];
let layout = null, swipe = null, aim = -1;
function lit(d) {
  layout = d;
  for (const b of kinds) {
    const on = b.dataset.d === d, panel = $('panel-' + b.dataset.d);
    b.setAttribute('aria-selected', on); b.tabIndex = on ? 0 : -1;
    panel.hidden = !on && !swipe; panel.inert = !on && !!swipe;
  }
}
const slide = () => Math.round(swipe.scrollLeft / pace(swipe));
function tab(d, focus, glide) {
  lit(d);
  const i = kinds.findIndex(b => b.dataset.d === d);
  if (focus) kinds[i].focus({ preventScroll: true });
  if (!swipe) return;
  aim = slide() === i ? -1 : i; // on the way there the tabs stay as they are
  swipe.scrollTo({ left: i * pace(swipe), behavior: glide && moves() ? 'smooth' : 'instant' });
}
function sideways() {
  swipe = add($('screens').firstElementChild, null, 'div', 'swipe');
  undo.push(() => { swipe = null; });
  put(swipe, null, ...kinds.map(b => $('panel-' + b.dataset.d)));
  for (const i of swipe.querySelectorAll('img')) i.loading = 'eager'; // the neighbour is there when the finger brings it in
  swipe.onscroll = () => { const i = slide(); if (i === aim) aim = -1; if (aim < 0 && kinds[i] && kinds[i].dataset.d !== layout) lit(kinds[i].dataset.d); };
  swipe.ontouchstart = () => { aim = -1; };
}
$('rule-list').onclick = e => { const b = e.target.closest('button'); if (b) enlarge(b.firstChild); };
$('kinds').onclick = e => { const b = e.target.closest('button'); if (b) tab(b.dataset.d, false, true); };
$('kinds').onkeydown = e => {
  const n = kinds.length, i = kinds.findIndex(b => b.dataset.d === layout), to = { ArrowRight: (i + 1) % n, ArrowLeft: (i + n - 1) % n, Home: 0, End: n - 1 }[e.key];
  if (to !== undefined) { e.preventDefault(); tab(kinds[to].dataset.d, true, true); }
};
for (const b of document.querySelectorAll('.peek button, .scene figure button')) b.onclick = () => enlarge(b.firstChild);

// ---- Motion: the page moves on like a gear, one stop at a time. Scroll snapping holds it at the stops, whatever moved it: keys, touch, the scrollbar.
// The wheel is counted out below, because a wheel that keeps turning would run through the stops without a pause.
const calm = matchMedia('(prefers-reduced-motion: reduce)'), coarse = matchMedia('(pointer: coarse)');
const moves = () => root.classList.contains('moves');
// Not on a phone, which has a layout of its own below, and not in a window too low for it, like a tablet with its keyboard open.
const geared = () => moves() && innerHeight >= 520 && template() !== 'phone';
function art() {
  $('motion').hidden = !calm.matches || (template() === 'phone' ? !shape() : innerHeight < 520);
  $('motion').textContent = moves() ? (ko ? '스크롤 움직임 끄기' : 'Turn scroll motion off') : (ko ? '스크롤 움직임 켜기' : 'Turn scroll motion on');
  tab(layout || template());
  // Scenes and stops are laid out before the snapping starts, or the browser would jump to the first place it finds.
  const live = geared(), y = scrollY, was = root.classList.contains('live');
  root.classList.toggle('live', live);
  root.classList.add('glide');
  root.style.setProperty('--foot', document.querySelector('footer').offsetHeight + 'px');
  fold(); stops();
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
  // On a tablet the gallery reaches from edge to edge, so the strip makes room for it
  $('teeth').classList.toggle('off', places[i]?.key === 'all');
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
function scrolls(e, down) {
  for (; e && e.nodeType === 1; e = e.parentElement) {
    if (e === document.body || e === root) return false;
    if (e.scrollHeight > e.clientHeight + 2 && /auto|scroll/.test(getComputedStyle(e).overflowY) && (down ? e.scrollTop + e.clientHeight < e.scrollHeight - 2 : e.scrollTop > 2)) return true;
  }
  return false;
}
function roll(e) {
  // Zooming, sideways scrolling and an enlarged capture stay as they are
  if (!root.classList.contains('live') || e.ctrlKey || e.metaKey || e.shiftKey || !e.deltaY || Math.abs(e.deltaX) > Math.abs(e.deltaY) || $('large').open) return;
  const now = performance.now(), down = e.deltaY > 0, size = Math.abs(e.deltaY), from = e.target.nodeType === 1 ? e.target : e.target.parentElement;
  if (scrolls(from, down)) { inside = now; return; }
  const i = nearest(), next = down ? places.findIndex(p => p.y > scrollY + 8) : places.findLastIndex(p => p.y < scrollY - 8);
  if (next < 0 && now >= held) return;
  e.preventDefault();
  if (now - lastRoll > 200) rolls = [];
  lastRoll = now;
  rolls.push(size); if (rolls.length > 60) rolls.shift();
  // The end of a box that scrolls is not the start of the next step: that takes a new turn of the wheel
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
  for (const id of ['design']) {
    const s = $(id);
    s.classList.remove('whole');
    if (!root.classList.contains('live')) continue;
    s.classList.add('whole', 'measure');
    const fits = s.offsetHeight <= innerHeight - bar.offsetHeight - 140;
    s.classList.remove('measure');
    s.classList.toggle('whole', fits);
  }
}
// Where the page rests: one scene fills the window below the bar, so nothing of its neighbours shows. A scene that is still
// longer gets further stops, each at the start of the block that did not fit. Under a finger it scrolls freely inside.
function stops() {
  const live = root.classList.contains('live'), top = bar.offsetHeight, view = innerHeight - top;
  // By layout, not by what is drawn at the moment
  const at = e => { let y = 0; for (let x = e; x; x = x.offsetParent) y += x.offsetTop; return y; };
  const list = [];
  if (live) {
    const scenes = [['hero', [$('hero')]]];
    for (const s of document.querySelectorAll('main > section')) {
      const parts = [...s.querySelectorAll('.part, #rule-list > li')];
      if (s.classList.contains('whole')) scenes.push([s.id, [s], parts]);
      else parts.forEach((e, i) => scenes.push([s.id + (i || ''), [e]]));
    }
    for (const [key, [e], els = [e]] of scenes) {
      const y = at(e), h = e.offsetHeight;
      list.push([key, y, h > view + 2 && coarse.matches ? h : 0, els]);
      if (h <= view + 2 || coarse.matches) continue;
      const blocks = [...e.querySelectorAll('h2, h3, p, li, figure, dt, .box, .get, .pick, .shots')].filter(x => x.offsetParent).map(x => [at(x), at(x) + x.offsetHeight]).filter(x => x[1] - x[0] < view);
      for (let from = y, n = 1; from + view < y + h - 2 && n < 12; n++) {
        const cut = blocks.filter(x => x[0] > from + 40 && x[1] > from + view - 8).map(x => x[0] - 20);
        from = Math.min(y + h - view, cut.length ? Math.min(...cut) : Infinity, from + view * .9);
        list.push([key + '+' + n, from, 0, els]);
      }
    }
    list.push(['end', document.body.offsetHeight - innerHeight + top, 0, [$('start').querySelector('.wrap')]]);
  }
  const end = Math.max(0, document.documentElement.scrollHeight - innerHeight);
  places = [];
  for (const [key, y, h, els] of list) { const to = Math.round(Math.max(0, Math.min(end, y - top))); if (!places.length || to > places[places.length - 1].y + 4) places.push({ y: to, key, els, free: h ? to + h - view : to }); }
  teeth();
  const had = new Map([...document.querySelectorAll('.stop')].map(e => [e.dataset.at, e]));
  for (const [key, y, h] of list) {
    const e = had.get(key) || document.body.appendChild(Object.assign(document.createElement('i'), { className: 'stop' }));
    had.delete(key); e.dataset.at = key; e.style.top = y + 'px'; e.style.height = Math.max(1, h) + 'px';
  }
  for (const e of had.values()) e.remove();
}
let wide = innerWidth;
addEventListener('resize', () => { if (geared() !== root.classList.contains('live') || innerWidth !== wide) { wide = innerWidth; art(); } else { fold(); stops(); } });
// A scroll that was cut short (End pressed twice, a layout that changed on the way) can come to rest between two stops, where the browser leaves it. Then the page goes on to the nearest one.
let touching = false, settling;
const settle = () => {
  clearTimeout(settling);
  settling = setTimeout(() => {
    if (!root.classList.contains('live') || root.classList.contains('glide') || touching || !places.length || $('large').open) return;
    if (places.some(p => scrollY >= p.y - 3 && scrollY <= p.free + 3)) return;
    scrollTo({ top: places[nearest()].y, behavior: calm.matches ? 'instant' : 'smooth' });
  }, 140);
};
addEventListener('onscrollend' in window ? 'scrollend' : 'scroll', settle, { passive: true });
addEventListener('touchstart', () => { touching = true; }, { passive: true });
for (const type of ['touchend', 'touchcancel']) addEventListener(type, e => { touching = e.touches.length > 0; if (!touching) settle(); }, { passive: true });
document.fonts?.ready.then(() => { fold(); stops(); });
calm.addEventListener('change', () => { root.classList.toggle('moves', !calm.matches); art(); });
$('motion').onclick = () => {
  const on = root.classList.toggle('moves');
  try { localStorage.setItem('veridger-motion', on ? 'on' : 'off'); } catch {}
  art();
};
// The length of the page changes with the fonts and the images that arrive
new ResizeObserver(() => requestAnimationFrame(stops)).observe(document.body);

// ---- Phone: the page is cut into leaves, one thing to a leaf and one leaf to the window. The browser alone does the snapping (page.css): no script touches a finger's scroll.
// What the leaves need is moved into place here and moved back when the window takes another template.
let undo = [], cut = '', watch;
const put = (parent, before, ...nodes) => { for (const n of nodes) { const p = n.parentNode, next = n.nextSibling; undo.push(() => p.insertBefore(n, next)); parent.insertBefore(n, before); } };
const add = (parent, before, tag, name) => { const e = document.createElement(tag); e.className = name; parent.insertBefore(e, before); undo.push(() => e.remove()); return e; };
const mark = (e, name) => { e.classList.add(name); undo.push(() => e.classList.remove(name)); };
const named = (e, id) => { if (!e.id) { e.id = id; undo.push(() => e.removeAttribute('id')); } };
const leaf = e => { mark(e, 'leaf'); leaves.push(e); };
// The parts of one section: each says which section it is and where it stands in it. The heading opens the first one.
function parts(id, els, head) {
  const h2 = $(id).querySelector('h2');
  if (head) put(els[0], els[0].firstChild, h2, ...$(id).querySelectorAll('.lead'));
  els.forEach((e, i) => {
    const at = add(e, e.firstChild, 'div', 'at');
    at.append(Object.assign(document.createElement('span'), { textContent: i ? h2.textContent : '' }), Object.assign(document.createElement('b'), { textContent: `${i + 1} / ${els.length}` }));
    if (i) named(e, `${id}-${i + 1}`);
    leaf(e);
  });
}
// Longer than the window: the same things stand closer together, in one step or two
const view = () => probe.offsetHeight + probe.offsetWidth - bar.offsetHeight; // the leaf with its spare room (page.css)
const long = (e, more = 0) => { e.style.minHeight = '0'; const h = e.offsetHeight + more; e.style.minHeight = ''; return h > view() + 1; };
const fits = (e, more, ...steps) => ['', ...steps].some(s => { e.classList.remove('slim', 'slimmer'); if (s) e.classList.add(...s.split(' ')); return !long(e, more); });
const LINE = 28; // the line that says which part of its section a leaf is
// A second leaf for what the first one of a section has no room for
const rest = (id, tag, name, ...nodes) => { const e = add($(id), null, 'div', 'part more'); put(tag ? add(e, null, tag, name) : e, null, ...nodes); return e; };
function leafOut() {
  watch?.disconnect();
  for (const f of undo.reverse()) f();
  undo = []; leaves = []; now = 0;
  for (const a of posts) a.style.removeProperty('--p');
}
const ENDS = { reviews: .97, verification: 1.42, grants: 1.55, tests: 1.4, history: 1.55, rules: 1.18 };
function leafUp() {
  const all = (id, q) => [...$(id).querySelectorAll(q)];
  leaf($('hero').parentElement);
  // The three cases on one leaf, or on two where the window is too small for them
  const cases = $('problem').firstElementChild;
  mark(cases, 'leaf'); undo.push(() => cases.classList.remove('slim', 'slimmer'));
  if (fits(cases, 0, 'slim', 'slim slimmer')) leaves.push(cases);
  else {
    const more = rest('problem', 'ul', 'cases', ...all('problem', '.cases > li').slice(1));
    parts('problem', [cases, more], false);
    fits(cases, 0, 'slim', 'slim slimmer'); fits(more, 0, 'slim', 'slim slimmer');
  }
  // Each rule brings its capture: the phone layout, or for the work rules, which have none, the part of the tablet layout that says it
  for (const img of all('rule-list', 'figure img')) {
    const id = img.src.match(/shots\/([\w-]+)-tablet-/)[1], was = ['src', 'width', 'height'].map(n => [n, img.getAttribute(n)]), figure = img.closest('figure');
    mark(figure, id === 'rules' ? 'wide' : 'tall');
    // The picture ends where the capture has nothing more to show
    figure.style.maxHeight = `calc((100vw - 32px)*${ENDS[id]})`; undo.push(() => figure.removeAttribute('style'));
    if (id === 'rules') continue;
    undo.push(() => { for (const [n, v] of was) img.setAttribute(n, v); });
    img.src = `${base}shots/${id}-phone-${lang()}.webp`; img.width = 390; img.height = 844;
  }
  parts('rules', all('rule-list', ':scope > li'), true);
  leaf($('screens')); sideways();
  parts('all', [...$('shots').children], true);
  parts('design', all('design', '.choices > li'), true);
  const picture = $('design').lastElementChild;
  named(picture, 'structure'); leaf(picture);
  if (leaves.some(e => e.matches('.choices li, .pairs li') && long(e))) root.classList.add('tight');
  if (long(picture)) mark(picture, 'snug');
  // How it is made: all of it on one leaf, or the four steps and then the tests. Only where not even the steps fit do they part, two and two.
  const made = $('making').firstElementChild;
  mark(made, 'leaf'); undo.push(() => made.classList.remove('slim', 'slimmer'));
  if (fits(made, 0, 'slim')) leaves.push(made);
  else {
    const proof = rest('making', '', '', made.querySelector('.proof')), cut = [made, proof];
    if (!fits(made, LINE, 'slim', 'slim slimmer')) { 
      const half = rest('making', 'ol', 'path', ...all('making', '.path > li').slice(2));
      $('making').insertBefore(half, proof); cut.splice(1, 0, half);
      for (const e of [made, half]) fits(e, LINE, 'slim', 'slim slimmer');
    }
    parts('making', cut, false);
  }
  put($('start'), null, document.querySelector('footer'));
  leaf($('start')); undo.push(() => $('start').classList.remove('slim', 'slimmer')); fits($('start'), 0, 'slim');
  // A capture with too little room left says nothing: then the text has the leaf to itself
  for (const f of all('rule-list', 'figure')) if (f.offsetHeight < 110) mark(f, 'none');
  watch = new IntersectionObserver(list => { for (const e of list) if (e.isIntersecting) { now = leaves.indexOf(e.target); shine(); } }, { rootMargin: '-45% 0px -54% 0px' });
  for (const e of leaves) watch.observe(e);
}
// Which of the five signposts a section belongs to: what has none of its own belongs to the one before it
const posts = [...document.querySelectorAll('.tabs a')];
const post = e => { const id = (e.closest('section') || $('hero')).id; return { problem: 'hero', all: 'screens', making: 'design' }[id] || id; };
// The line under each of them fills as the page moves on through its leaves
function shine() {
  for (const a of posts) { const own = leaves.filter(e => '#' + post(e) === a.hash); a.style.setProperty('--p', own.filter(e => leaves.indexOf(e) <= now).length / own.length); }
}
// Cut the page anew when the phone is turned or shares its window, and stay at the same leaf. On its side there are no leaves, so what is at the top there is kept as the reader scrolls on:
// once the phone is turned, the page has already taken its other shape.
let aside = null;
addEventListener('scroll', () => { if (aside && innerWidth === aside.width && Math.abs(scrollY - aside.y) > 8) aside.at = [...document.querySelectorAll('.top, main > section, .cases > li, #rule-list > li, .choices > li, #design > :last-child, .path > li, .proof')].findLast(e => e.getBoundingClientRect().top < bar.offsetHeight + 40); }, { passive: true });
function lay() {
  const was = cut, y = scrollY, spot = aside?.at || leaves[now]?.querySelector('.more h3') || leaves[now], home = spot?.closest('section');
  leafOut();
  gallery();
  cut = shape();
  root.classList.toggle('paged', !!cut); root.classList.remove('tight');
  tab(layout || template());
  aside = cut || !was && template() !== 'phone' ? null : { at: spot?.isConnected ? spot : home, width: innerWidth };
  const stay = () => { const to = spot?.isConnected ? spot.closest('.leaf') || spot : home; if (to && y && (was || cut)) to.scrollIntoView({ block: 'start', behavior: 'instant' }); };
  if (!cut) { stay(); if (aside) aside.y = scrollY; return; }
  root.style.setProperty('--bar', bar.offsetHeight + 'px');
  leafUp(); tab(layout); shine(); stay();
}
const relay = () => { if (shape() !== cut) { lay(); art(); } };
addEventListener('resize', relay);

let kind = template();
const onSize = new ResizeObserver(() => {
  pickTemplate();
  if (template() !== kind) { kind = template(); picked = null; lay(); art(); }
});
lay(); art();
// An address with a leaf in it (the other language, a tab) opens at that leaf. Going back stays where the reader was.
if (cut) {
  const land = () => { const to = location.hash.length > 1 && $(location.hash.slice(1)); if (to && performance.getEntriesByType('navigation')[0]?.type === 'navigate') to.scrollIntoView({ block: 'start', behavior: 'instant' }); };
  land();
  if (document.fonts?.status === 'loading') document.fonts.ready.then(lay);
}
onSize.observe(root);
// The height of the bar at the top, so that a link lands with its section right below it
new ResizeObserver(() => root.style.setProperty('--bar', bar.offsetHeight + 'px')).observe(bar);
// The bars mark the section in the middle of the window
const seen = new IntersectionObserver(list => {
  for (const e of list) if (e.isIntersecting) for (const a of document.querySelectorAll('.tabs a, .links .sec')) {
    section = e.target.id || 'hero';
    a.hash === '#' + (posts.includes(a) ? post(e.target) : e.target.dataset.of || section) ? a.setAttribute('aria-current', 'true') : a.removeAttribute('aria-current');
  }
}, { rootMargin: '-45% 0px -54% 0px' });
for (const s of document.querySelectorAll('.top, main > section')) seen.observe(s);
}
