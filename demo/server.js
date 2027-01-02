// The demo has no server. This file answers the requests of the Veridger admin web (v18.4.2, the files in app/) from
// responses that were recorded on a running v18.3.0 with fictional data and then brought to the shape of v18.4.2. It filters
// recorded lists itself; every write is refused with a notice.
(() => {
  const listed = {
    '/tasks': { state: 'state', owner: 'ownerActorId', milestone: r => r.milestones, q: r => [r.id, r.title] },
    '/issues': { status: 'status', severity: 'severity', category: 'category', owner: 'owner', milestone: r => r.milestones, q: r => [r.id, r.title] },
    '/specs': { status: 'status', priority: 'priority', owner: 'ownerActorId', milestone: r => r.milestones, q: r => [r.id, r.title] },
    '/tests': { kind: 'kindCode', state: 'state', priority: 'priority', milestoneId: r => r.milestones.map(m => m.milestoneId), q: r => [r.id, r.title] },
    '/adrs': { status: 'status', q: r => [r.id, r.title] },
    '/history': { entity: 'entity', op: 'op', authorId: 'authorId', entityId: 'entityId' },
    '/deliverables': { target: 'target', kind: 'kind' },
    '/reviews': { kind: 'entity', q: r => [r.id, r.title] },
  };
  // one choice only, so the server keeps the value itself and not a list
  const single = new Set(['q', 'milestone', 'milestoneId', 'entityId']);
  // the server names these pages by default; a request with the same values is the same page
  const usual = { sort: 'created', direction: 'desc' };

  function key(address) {
    const [path, query = ''] = address.split('#')[0].split('?');
    const all = [...new URLSearchParams(query)].filter(([k, v]) => v !== '' && k !== 'limit').sort((a, b) => a[0] < b[0] ? -1 : a[0] > b[0] ? 1 : a[1] < b[1] ? -1 : 1);
    return { path, all, text: path + (all.length ? '?' + all.map(([k, v]) => encodeURIComponent(k) + '=' + encodeURIComponent(v).replace(/%2F/g, '/').replace(/\*/g, '%2A')).join('&') : '') };
  }

  class Recorded {
    constructor(data, state, device, chosen) { Object.assign(this, { data, state, device, chosen }); }
    raw(u) {
      const after = this.state === 'after';
      if (after && this.data.gone.includes(u)) return null;
      return (after && this.data.states.after[u]) || this.data.states.before[u] || null;
    }
    open([component, url, props, sessions]) {
      const { pool, app, version } = this.data, out = {};
      for (const k in props) out[k] = structuredClone(pool[props[k]]);
      out.app = { ...app, device: this.device, deviceChosen: this.chosen };
      if (sessions !== null) out.app.sessions = pool[sessions];
      return { component, props: out, url, version };
    }
    find(address) {
      const k = key(address);
      const same = this.raw(k.text) || this.raw(key(k.path + '?' + new URLSearchParams(k.all.filter(([n, v]) => usual[n] !== v))).text);
      if (same) { const page = this.open(same); page.url = address; return page; }
      return this.filtered(address, k);
    }
    filtered(address, { path, all }) {
      if (path === '/' && all.some(([n]) => n === 'attentionKind')) return this.attention(address, all);
      const rules = listed[path];
      if (!rules) return null;
      const asked = {}, rest = [];
      for (const [n, v] of all) n in rules ? (asked[n] ??= []).push(v) : rest.push([n, v]);
      if (!Object.keys(asked).length) return null;
      const base = this.raw(key(path + '?' + new URLSearchParams(rest)).text) || this.raw(key(path + '?' + new URLSearchParams(rest.filter(([n, v]) => usual[n] !== v))).text);
      if (!base) return null;
      const page = this.open(base), { props } = page;
      if (path === '/adrs' && asked.status) { // the plain list leaves out what was replaced
        props.page = this.open(this.raw('/adrs?project=harbor&status=all')).props.page; props.selectedStatus = asked.status;
      }
      let items = props.page.items, next = props.paging?.nextHref;
      while (next) { // a list of several pages is filtered as a whole
        const more = this.raw(key(next).text);
        if (!more) return null;
        const p = this.open(more).props;
        for (const m of ['itemMilestones', 'itemProjects', 'itemHrefs']) if (props[m]) Object.assign(props[m], p[m]);
        items = items.concat(p.page.items); next = p.paging?.nextHref;
      }
      for (const n in asked) {
        const of = typeof rules[n] === 'string' ? r => [r[rules[n]]] : rules[n];
        items = n === 'q'
          ? items.filter(r => of(r).some(t => t.toLowerCase().includes(asked.q[0].toLowerCase())))
          : items.filter(r => of(r).some(v => asked[n].includes(v)));
        const value = single.has(n) ? asked[n][0] : asked[n];
        if (props.filter && n in props.filter) props.filter[n] = value;
        if (n in props && (n === 'q' || path === '/reviews')) props[n] = value;
      }
      Object.assign(props.page, { items, truncated: false, nextCursor: null, matchingCount: items.length });
      if (props.paging) Object.assign(props.paging, { number: 1, previousHref: null, nextHref: null });
      if (props.listHref) props.listHref += Object.entries(asked).flatMap(([n, vs]) => vs.map(v => '&' + n + '=' + encodeURIComponent(v))).join('');
      for (const m of ['itemMilestones', 'itemProjects', 'itemHrefs']) if (props[m]) props[m] = Object.fromEntries(items.filter(r => r.id in props[m]).map(r => [r.id, props[m][r.id]]));
      if (asked.entityId && 'defaultPeriod' in props) props.defaultPeriod = false;
      if ('hasFilters' in props) props.hasFilters = true;
      if ('narrowed' in props) props.narrowed = true;
      for (const s of ['createdSort', 'updatedSort', 'decidedSort']) if (props[s]?.href) {
        const more = Object.entries(asked).flatMap(([n, vs]) => vs.map(v => encodeURIComponent(n) + '=' + encodeURIComponent(v))).join('&');
        props[s].href += (props[s].href.includes('?') ? '&' : '?') + more;
      }
      page.url = address;
      return page;
    }
    // the overview narrowed to one kind of its queue
    attention(address, all) {
      const kind = all.find(([n]) => n === 'attentionKind')[1];
      const page = this.find('/?' + new URLSearchParams(all.filter(([n]) => n !== 'attentionKind')));
      if (!page) return null;
      const { props } = page;
      props.selectedAttentionKind = kind;
      props.selectedAttentionAllHref = props.attentionHrefs[kind];
      props.console.attentionItems = props.console.attentionItems.filter(item => item.kind === kind);
      page.url = address;
      return page;
    }
    // the part of a list of cases after the first "from" of it, which a page asks for when its list is turned past what it holds
    cases(address) {
      const [path, query = ''] = address.split('?'), asked = new URLSearchParams(query);
      const issue = path.match(/^\/issues\/([^/]+)\/cases$/), task = path === '/tasks/cases' && asked.get('id');
      if (!issue && !task) return null;
      const page = this.find(issue ? '/issues/' + issue[1] : '/tasks/detail?id=' + task);
      if (!page) return null;
      return page.props.testsCard[asked.get('met') === 'true' ? 'metCases' : 'unmetCases'].slice(+asked.get('from'));
    }
    search(address) {
      const query = new URLSearchParams(address.split('?')[1]), q = (query.get('q') || '').trim().toLowerCase();
      const items = [];
      // the fields that the server searches (SearchQueryRepository), read from the recorded page of each record
      for (const [path, entity, page, of] of [
        ['/adrs?status=all&', 'adr', id => '/adrs/' + id, p => [p.adr.context, p.adr.decision, p.adr.alternatives, p.adr.consequences]],
        ['/issues?', 'issue', id => '/issues/' + id, p => [p.issue.symptom, p.issue.rootCause]],
        ['/tasks?', 'task', id => '/tasks/detail?id=' + id, p => [p.task.purpose, p.task.successCondition]],
        ['/specs?', 'spec', id => '/specs/detail?id=' + id, p => [p.spec.summary, p.spec.acceptanceCriteria]],
        ['/tests?', 'test_case', id => '/tests/' + id, () => []],
      ]) {
        for (const r of this.find(path + 'project=harbor').props.page.items) {
          const text = [r.id, r.title, ...of(this.find(page(r.id)).props)];
          if (q && text.some(t => t?.toLowerCase().includes(q))) items.push({ entity, id: r.id, title: r.title, state: r.state ?? r.status, projectId: 'harbor' });
        }
      }
      return { items, more: false };
    }
  }
  if (typeof module !== 'undefined') { module.exports = { Recorded, key }; return; }

  const told = new URLSearchParams(location.search);
  let given = {};
  try { given = JSON.parse(window.name || '{}'); } catch { /* another page named this window */ }
  const lang = given.l || told.get('l') || (navigator.language.startsWith('ko') ? 'ko' : 'en');
  const width = document.documentElement.clientWidth;
  let device = given.d || told.get('d') || (width < 700 ? 'phone' : width < 1100 ? 'tablet' : 'desktop');
  const words = {
    ko: { write: '데모라서 저장하지 않아요. 설치한 제품에서는 이 동작이 기록됩니다.', page: '이 데모에 담지 않은 화면이에요.', file: '데모에서는 파일을 내려받지 않아요. 보기 버튼으로 내용을 볼 수 있어요.' },
    en: { write: 'This is a demo, so nothing is saved. An installed Veridger would record this.', page: 'This demo does not include that page.', file: 'The demo has no downloads. Use the view button to read the file.' },
  }[lang];
  let server, box, timer;
  const say = kind => {
    if (!box) {
      box = document.createElement('div'); box.setAttribute('role', 'status');
      Object.assign(box.style, { position: 'fixed', left: '50%', bottom: '24px', transform: 'translateX(-50%)', zIndex: 99999, maxWidth: 'min(92vw, 460px)', padding: '12px 18px', borderRadius: '10px', background: '#2456d6', color: '#fff', font: '500 14px/1.5 "Pretendard Variable", system-ui, sans-serif', boxShadow: '0 8px 28px rgb(0 0 0 / .3)', pointerEvents: 'none' });
    }
    (document.querySelector('dialog[open]') || document.body).append(box);
    box.textContent = words[kind]; box.hidden = false;
    clearTimeout(timer); timer = setTimeout(() => { box.hidden = true; }, 4500);
  };
  const tell = url => { if (parent !== window) parent.postMessage({ veridgerDemo: url }, '*'); };

  // A page that moves the focus or shows a part of itself scrolls inside the demo only, not the page around it
  const focus = HTMLElement.prototype.focus;
  HTMLElement.prototype.focus = function (options) { focus.call(this, { ...options, preventScroll: true }); inside(this); };
  Element.prototype.scrollIntoView = function () { inside(this); };
  function inside(e) {
    for (let box = e.parentElement; box; box = box.parentElement) {
      const root = box === document.documentElement;
      if (!root && !/auto|scroll/.test(getComputedStyle(box).overflowY + getComputedStyle(box).overflowX)) continue;
      const a = e.getBoundingClientRect(), b = root ? { top: 0, left: 0, bottom: box.clientHeight, right: box.clientWidth } : box.getBoundingClientRect();
      if (a.height < b.bottom - b.top) box.scrollTop += Math.min(0, a.top - b.top) + Math.max(0, a.bottom - b.bottom);
      if (a.width < b.right - b.left) box.scrollLeft += Math.min(0, a.left - b.left) + Math.max(0, a.right - b.right);
    }
  }

  // the pages keep the address of this file, because a static host knows no other. Each entry of the history counts how many
  // pages were opened in this frame before it: the page around takes them back before it replaces the frame.
  let reached = 0, started = false;
  const put = {}, depth = () => history.state?.demoDepth || 0;
  for (const name of ['pushState', 'replaceState']) put[name] = history[name].bind(history);
  const keep = (state, more, title) => { put[more ? 'pushState' : 'replaceState']({ ...state, demoDepth: depth() + more }, title); reached = depth(); };
  history.replaceState = (state, title) => keep(state, 0, title);
  // the first page of the frame has another address than this file and would count as a second one
  history.pushState = (state, title) => { keep(state, started ? 1 : 0, title); started = true; };
  window.addEventListener('popstate', () => {
    if (history.state === null) put.replaceState({ demoDepth: reached + 1 }, ''); // a link to a part of the same page
    reached = depth();
  });
  window.demoDepth = depth;
  window.XMLHttpRequest = class {
    constructor() { this.upload = {}; this.status = 0; this.response = this.responseText = ''; this.heads = ''; this.sent = {}; }
    open(method, url) { this.method = method.toUpperCase(); this.url = String(url).replace(location.origin, ''); }
    setRequestHeader(name, value) { this.sent[name] = value; }
    getAllResponseHeaders() { return this.heads; }
    getResponseHeader(n) { return n.toLowerCase() === 'x-inertia' && this.heads ? 'true' : null; }
    abort() { if (this.over) return; this.over = true; this.onabort?.(); }
    answer(page) {
      this.over = true; this.status = 200; this.responseURL = page.url;
      this.heads = 'content-type: application/json\r\nx-inertia: true\r\nvary: X-Inertia\r\n';
      this.response = this.responseText = JSON.stringify(page);
      this.onload?.();
      if (this.sent.Purpose !== 'prefetch') tell(page.url); // a page fetched ahead is not shown yet
    }
    send(body) {
      setTimeout(() => {
        if (this.over) return;
        if (this.method !== 'GET') {
          if (this.url.startsWith('/ui/view-mode')) { // the choice of the layout works, it is a choice of the browser
            const sent = new URLSearchParams(body), mode = sent.get('mode');
            device = ['phone', 'tablet', 'desktop'].includes(mode) ? mode : (width < 700 ? 'phone' : width < 1100 ? 'tablet' : 'desktop');
            window.name = JSON.stringify({ ...given, l: lang, s: server.state, d: device, u: sent.get('returnTo') || '/' });
            return this.answer(server.find(sent.get('returnTo') || '/') || server.find('/'));
          }
          say('write'); return this.abort();
        }
        // the page asks for itself again, for example after Back: its address is that of this file, so the history names the page
        const page = server.find(this.sent['X-Veridger-Check'] && history.state?.page?.url || this.url);
        if (page) return this.answer(page);
        if (this.sent.Purpose === 'prefetch') { this.over = true; return this.onerror?.(); } // nobody asked for it, so nothing is said
        say(/download/.test(this.url) ? 'file' : 'page'); this.abort();
      }, 60);
    }
  };
  const net = window.fetch.bind(window);
  window.fetch = async (input, init) => {
    const url = String(input.url || input).replace(location.origin, '');
    if (!url.startsWith('/')) return net(input, init);
    if (url.startsWith('/api/search')) return Response.json(server.search(url));
    const read = (init?.method || 'GET') === 'GET';
    const found = read && (server.cases(url) || server.find(url)); // further cases of a list, or a file opened from the list
    if (found) return Response.json(found);
    say(read ? 'page' : 'write');
    throw new DOMException('the demo has no server', 'AbortError');
  };
  // a link that the pages leave to the browser would ask a server
  const left = event => {
    const a = event.target.closest?.('a[href]');
    if (!a || a.getAttribute('href').startsWith('#') || a.origin !== location.origin) return;
    if (event.type === 'click' && !event.ctrlKey && !event.metaKey && !event.shiftKey && event.defaultPrevented) return;
    event.preventDefault(); event.stopPropagation();
    if (event.type === 'click' && (a.hasAttribute('download') || /download/.test(a.href))) say('file');
    else say('page');
  };
  window.addEventListener('click', left);
  window.addEventListener('click', e => { if (e.ctrlKey || e.metaKey || e.shiftKey) left(e); }, true);
  window.addEventListener('auxclick', left, true);
  window.addEventListener('submit', e => { if (!e.defaultPrevented) { e.preventDefault(); say('write'); } });

  // The page around the demo names no version, so that it stays right after the next release. The app shows its own in three places:
  // under the menu of the desktop, in the menu of the phone and the tablet, and on the page of updates. They are hidden as they are drawn.
  function hideVersion(version) {
    new MutationObserver(changes => {
      for (const { addedNodes } of changes) for (const n of addedNodes) for (const e of n.querySelectorAll?.('span, code') ?? []) {
        if (e.childElementCount || !e.textContent.includes(version)) continue;
        const row = e.closest('dl > div');
        if (row) row.style.display = 'none'; else e.style.visibility = 'hidden';
      }
    }).observe(document.body, { childList: true, subtree: true });
  }
  window.startDemo = async () => {
    const data = await (await net('data-' + lang + '.json')).json();
    server = new Recorded(data, given.s || told.get('s') || 'before', device, !!given.d);
    const page = server.find(given.u || told.get('u') || '/?project=harbor') || server.find('/');
    document.documentElement.lang = lang;
    const first = document.createElement('script');
    first.type = 'application/json'; first.dataset.page = 'app'; first.textContent = JSON.stringify(page);
    document.body.prepend(first);
    if (given.t) document.documentElement.dataset.theme = given.t;
    hideVersion(data.app.version);
    await import('./app/assets/main-CYWCg0F6.js');
    tell(page.url);
  };
})();
