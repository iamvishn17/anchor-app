'use strict';
/* Doc Writer's page: lays a document out on real sheets, edits it, and gives back HTML that the Windows app reads.
   A block that was not changed is given back exactly as it came. */
(() => {
const $ = id => document.getElementById(id);
const doc = $('doc'), flow = $('flow'), sheets = $('sheets'), floats = $('floats'), stage = $('stage'), zoomer = $('zoomer');
const host = window.Host || { changed() {}, state() {}, link() {}, ready() {}, addImage() { return ''; } };
const NATURAL = 1.149;            // Arial's own line height; Qt's percentages multiply it
const GAP = 22, PAD = 14;
const MARK = '-qt-paragraph-type:empty;';
const PLAIN = 'margin-top:0px;margin-bottom:8px;line-height:115%;';
const TAGS = new Set('P H1 H2 H3 H4 H5 H6 SPAN A UL OL LI HR TABLE TBODY THEAD TR TD TH IMG BR B STRONG I EM U S STRIKE DEL SUP SUB DIV FONT BLOCKQUOTE PRE CODE'.split(' '));
const DROP = new Set('SCRIPT STYLE IFRAME OBJECT EMBED LINK META TITLE HEAD SVG MATH TEMPLATE FORM INPUT BUTTON TEXTAREA SELECT VIDEO AUDIO'.split(' '));
const ATTRS = new Set('style class href width height bgcolor border cellspacing cellpadding colspan rowspan type start align src valign color'.split(' '));
const BLOCK = new Set('P H1 H2 H3 H4 H5 H6 DIV BLOCKQUOTE PRE'.split(' '));
let zoom = 1, wide = false;      // wide: a tablet, where the sheet keeps its real size like on the PC
let setup = { w: 793.7, h: 1122.52, m: [96, 96, 96, 96], header: '', footer: '', numbers: 'None' };
let styles = {}, view = 'page', editing = false, gap = GAP, pages = 1, typed = 0, original = new Map(), nextKey = 1;
let undoStack = [], redoStack = [], lastPush = 0, lastKind = '', savedRange = null, quiet = false;

// ---------- small helpers ----------
const esc = t => t.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');
const css = text => { const o = {}; for (const part of (text || '').split(';')) { const i = part.indexOf(':'); if (i > 0) o[part.slice(0, i).trim().toLowerCase()] = part.slice(i + 1).trim(); } return o; };
const cssText = o => Object.entries(o).map(([k, v]) => `${k}:${v};`).join('');
/* The style is edited as text: the browser would throw away Qt's own properties. */
function setStyle(el, prop, value) { const o = css(el.getAttribute('style')); if (value == null || value === '') delete o[prop]; else o[prop] = value; el.setAttribute('style', cssText(o)); decorate(el); }
function hex(value) {
  if (!value) return '';
  value = value.trim().toLowerCase();
  if (/^#[0-9a-f]{6}$/.test(value)) return value;
  const m = value.match(/^rgba?\(\s*(\d+)[ ,]+(\d+)[ ,]+(\d+)(?:[ ,/]+([\d.]+))?/);
  if (m) return m[4] === '0' ? '' : '#' + [1, 2, 3].map(i => (+m[i]).toString(16).padStart(2, '0')).join('');
  if (value === 'transparent' || value === 'initial' || value === 'inherit') return '';
  const c = document.createElement('canvas').getContext('2d'); c.fillStyle = '#010203'; c.fillStyle = value;
  return c.fillStyle === '#010203' ? '' : c.fillStyle;
}
function points(value) {
  const m = (value || '').match(/^([\d.]+)(pt|px)$/);
  return m ? Math.round((m[2] === 'px' ? m[1] * .75 : +m[1]) * 10) / 10 : 0;
}
const CJK = /[\u3040-\u30ff\u3400-\u9fff\uf900-\ufaff]/g;
function countWords(text) { const c = text.match(CJK); return (c ? c.length : 0) + text.replace(CJK, ' ').split(/\s+/).filter(w => /[\p{L}\p{N}_]/u.test(w)).length; }
const leaves = root => [...root.querySelectorAll('p,h1,h2,h3,h4,h5,h6,li')];
function plainText() {
  return leaves(doc).map(el => { let t = ''; const w = n => { for (const c of n.childNodes) { if (c.nodeType === 3) t += c.data; else if (c.tagName === 'BR') t += '\n'; else if (!/^(UL|OL|P|H\d)$/.test(c.tagName || '')) w(c); } }; w(el); return t; }).join('\n');
}

// ---------- reading HTML safely ----------
function clean(node, out) {
  for (const child of [...node.childNodes]) {
    if (child.nodeType === 3) { out.appendChild(document.createTextNode(child.data)); continue; }
    if (child.nodeType !== 1 || DROP.has(child.tagName)) continue;
    if (!TAGS.has(child.tagName)) { clean(child, out); continue; }
    const el = document.createElement(child.tagName);
    for (const a of [...child.attributes]) {
      const name = a.name.toLowerCase();
      if (!ATTRS.has(name)) continue;
      if (name === 'href' && !/^(https?:|mailto:)/i.test(a.value.trim())) continue;
      if (name === 'class' && !/^(checked|unchecked)$/.test(a.value)) continue;
      if (name === 'src') continue;
      if (name === 'style' && /url\s*\(|expression|position\s*:|@import/i.test(a.value)) continue;
      el.setAttribute(name, a.value);
    }
    if (el.tagName === 'IMG') { if (!picture(el, child.getAttribute('src') || '')) continue; }
    else clean(child, el);
    out.appendChild(el);
  }
}
function picture(el, src) {
  let sha = (src.match(/^dw-image:([0-9a-f]{40})$/) || [])[1];
  if (!sha && /^data:image\/(png|jpe?g|gif|webp|bmp);base64,/i.test(src)) { sha = host.addImage(src); el.setAttribute('data-new', '1'); }
  if (!sha) return false;
  el.setAttribute('data-sha', sha);
  el.setAttribute('src', 'img/' + sha);
  el.addEventListener('error', () => el.setAttribute('data-missing', '1'));
  el.addEventListener('load', () => { el.removeAttribute('data-missing'); later(); });
  return true;
}
function parse(html) { return new DOMParser().parseFromString(html, 'text/html').body; }
/* Blocks of a document, each with the text it came as. */
function blocksOf(html) {
  let body = parse(html);
  const only = body.children.length === 1 && body.firstElementChild;
  if (only && only.tagName === 'TABLE' && /-qt-table-type: ?root/.test(only.getAttribute('style') || '')) body = only.querySelector('td');
  const out = [];
  let loose = null;
  for (const child of [...body.childNodes]) {
    if (child.nodeType === 3 && !child.data.trim()) continue;
    if (child.nodeType === 8) continue;
    const box = document.createElement('div'), one = document.createElement('div');
    one.appendChild(child.cloneNode(true));
    clean(one, box);
    const isBlock = child.nodeType === 1 && (BLOCK.has(child.tagName) || /^(UL|OL|TABLE|HR)$/.test(child.tagName));
    if (!isBlock) {
      if (!loose) { loose = document.createElement('p'); loose.setAttribute('style', PLAIN); out.push([loose, null]); }
      loose.append(...box.childNodes); continue;
    }
    loose = null;
    for (const el of [...box.children]) out.push([el, box.children.length === 1 && !box.querySelector('[data-new]') ? child.outerHTML : null]);
  }
  return out;
}

// ---------- writing HTML ----------
function look(node, stop) {
  const p = {};
  for (let el = node.parentElement; el && el !== stop; el = el.parentElement) {
    const s = css(el.getAttribute('style')), t = el.tagName;
    if (!p.font && s['font-family']) p.font = s['font-family'].replace(/"/g, "'");
    if (!p.size) p.size = points(s['font-size']);
    if (!p.weight) { const w = s['font-weight'] || (t === 'B' || t === 'STRONG' ? '700' : ''); if (w) p.weight = w === 'bold' ? '700' : w === 'normal' ? '400' : w; }
    if (!p.slant) p.slant = s['font-style'] || (t === 'I' || t === 'EM' ? 'italic' : '');
    const d = (s['text-decoration'] || '') + ' ' + (s['text-decoration-line'] || '');
    if (/underline/.test(d) || t === 'U') p.under = true;
    if (/line-through/.test(d) || t === 'S' || t === 'STRIKE' || t === 'DEL') p.strike = true;
    if (!p.color) p.color = hex(s.color || (t === 'FONT' ? el.getAttribute('color') : ''));
    if (p.back === undefined && (s['background-color'] || s.background)) p.back = hex(s['background-color'] || s.background);
    if (!p.align) p.align = /^(super|sub)$/.test(s['vertical-align'] || '') ? s['vertical-align'] : t === 'SUP' ? 'super' : t === 'SUB' ? 'sub' : '';
    if (t === 'A' && !p.href) p.href = el.getAttribute('href') || '';
  }
  if (p.href) { p.color = p.color || '#2f6bff'; p.under = true; }
  return p;
}
function lookText(p) {
  let s = '';
  if (p.font) s += `font-family:${p.font};`;
  if (p.size) s += `font-size:${p.size}pt;`;
  if (p.weight) s += `font-weight:${p.weight};`;
  if (p.slant) s += `font-style:${p.slant};`;
  if (p.under || p.strike) s += `text-decoration:${[p.under && 'underline', p.strike && 'line-through'].filter(Boolean).join(' ')};`;
  if (p.color) s += `color:${p.color};`;
  if (p.back) s += `background-color:${p.back};`;
  if (p.align) s += `vertical-align:${p.align};`;
  return s;
}
/* The text inside one paragraph: neighbouring pieces with the same look become one. */
function inline(block) {
  const runs = [];
  const add = (key, href, text) => { const last = runs[runs.length - 1]; if (last && last.key === key && last.href === href) last.text += text; else runs.push({ key, href, text }); };
  const walk = node => {
    for (const c of node.childNodes) {
      if (c.nodeType === 3) { const t = c.data.replace(/[\u200b\ufeff]/g, ''); if (t) { const p = look(c, block); add(lookText(p), p.href || '', esc(t)); } }
      else if (c.tagName === 'BR') { if (c.nextSibling || c.parentElement !== block || c.previousSibling) { const p = look(c, block); add(lookText(p), p.href || '', '<br />'); } }
      else if (c.tagName === 'IMG') { const p = look(c, block); add('img', p.href || '', image(c)); }
      else if (!/^(UL|OL|TABLE)$/.test(c.tagName)) walk(c);
    }
  };
  walk(block);
  // The browser keeps one <br> at the end of a line that is not part of the text.
  const last = runs[runs.length - 1];
  if (last && last.text.endsWith('<br />') && runs.some(r => r.text !== '<br />')) { last.text = last.text.slice(0, -6); if (!last.text) runs.pop(); }
  return runs;
}
const image = el => `<img src="dw-image:${el.getAttribute('data-sha')}"` + ['width', 'height'].map(a => el.getAttribute(a) ? ` ${a}="${esc(el.getAttribute(a))}"` : '').join('') + ' />';
function runsHtml(runs) {
  return runs.map(r => { const s = r.key === 'img' || !r.key ? r.text : `<span style="${esc(r.key)}">${r.text}</span>`; return r.href ? `<a href="${esc(r.href)}">${s}</a>` : s; }).join('');
}
function attrs(el, skip = '') {
  return [...el.attributes].filter(a => ATTRS.has(a.name) && a.name !== 'src' && a.name !== skip).map(a => ` ${a.name}="${esc(a.value)}"`).join('');
}
function paragraph(el, tag) {
  const runs = inline(el), empty = !runs.length || (runs.length === 1 && runs[0].text === '<br />');
  const s = css(el.getAttribute('style')); delete s['-qt-paragraph-type'];
  for (const k of ['font-size', 'font-weight', 'color', 'font-family', 'white-space', 'text-wrap', 'text-wrap-mode', 'caret-color']) delete s[k];
  if (!('margin-top' in s)) s['margin-top'] = '0px';
  if (!('margin-bottom' in s)) s['margin-bottom'] = '8px';
  const style = cssText(s) + (empty ? MARK : '');
  const body = empty ? (runs.length && runs[0].key ? `<span style="${esc(runs[0].key)}"><br /></span>` : '<br />') : runsHtml(runs);
  return `<${tag}${attrs(el, 'style')} style="${esc(style)}">${body}`;
}
function write(el) {
  const t = el.tagName;
  if (BLOCK.has(t)) {
    if ([...el.children].some(c => BLOCK.has(c.tagName) || /^(UL|OL|TABLE)$/.test(c.tagName))) return writeAll(el);
    const tag = /^H[1-6]$/.test(t) ? t.toLowerCase() : 'p';
    return paragraph(el, tag) + `</${tag}>`;
  }
  if (t === 'UL' || t === 'OL') {
    let out = '';
    for (const c of el.children) {
      if (c.tagName !== 'LI') { out += write(c); continue; }
      const inner = [...c.children].filter(x => /^(UL|OL|TABLE)$/.test(x.tagName));
      const only = [...c.children].find(x => BLOCK.has(x.tagName));
      out += (only ? paragraph(only, 'li').replace(/^<li/, '<li' + (c.className ? ` class="${c.className}"` : '')) : paragraph(c, 'li')) + inner.map(write).join('') + '</li>';
    }
    return out ? `<${t.toLowerCase()}${attrs(el)}>${out}</${t.toLowerCase()}>` : '';
  }
  if (t === 'TABLE') {
    let out = '';
    for (const row of el.querySelectorAll('tr')) {
      if (row.closest('table') !== el) continue;
      out += `<tr${attrs(row)}>`;
      for (const cell of row.children) out += `<td${attrs(cell)}>${writeAll(cell) || `<p style="margin-top:0px;margin-bottom:0px;line-height:115%;${MARK}"><br /></p>`}</td>`;
      out += '</tr>';
    }
    return `<table${attrs(el)}>${out}</table>`;
  }
  if (t === 'HR') return `<hr${attrs(el)} />`;
  return '';
}
function writeAll(root) {
  let out = '', loose = null;
  const flush = () => { if (loose) { out += write(loose); loose = null; } };
  for (const c of root.childNodes) {
    const isBlock = c.nodeType === 1 && (BLOCK.has(c.tagName) || /^(UL|OL|TABLE|HR)$/.test(c.tagName));
    if (isBlock) { flush(); out += write(c); }
    else if (c.nodeType === 1 || (c.nodeType === 3 && c.data.trim())) { if (!loose) { loose = document.createElement('p'); loose.setAttribute('style', PLAIN); } loose.appendChild(c.cloneNode(true)); }
  }
  flush();
  return out;
}
function output() {
  let out = '';
  for (const el of doc.children) {
    const norm = write(el), was = original.get(el.getAttribute('data-k'));
    out += was && was.norm === norm && was.src ? was.src : norm;
  }
  return out;
}

// ---------- layout ----------
function decorate(el) {
  const s = css(el.getAttribute('style'));
  const put = (name, value) => { if (value) { if (el.getAttribute(name) !== value) el.setAttribute(name, value); } else if (el.hasAttribute(name)) el.removeAttribute(name); };
  const m = (s['line-height'] || '').match(/^([\d.]+)%$/);
  put('data-lh', m && m[1]);
  put('data-bi', +s['-qt-block-indent'] > 0 ? s['-qt-block-indent'] : '');
  put('data-li', /^(UL|OL)$/.test(el.tagName) && +s['-qt-list-indent'] > 1 && !el.parentElement.closest('ul,ol') ? s['-qt-list-indent'] : '');
  put('data-pb', s['page-break-before'] === 'always' ? '1' : '');
}
/* Windows writes the widths of a table only in its first row. */
function columnWidth(cell) {
  const table = cell.closest('table'), first = table && table.querySelector('tr');
  if (!first || first === cell.parentElement || first.children.length !== cell.parentElement.children.length) return '';
  return first.children[[...cell.parentElement.children].indexOf(cell)].getAttribute('width') || '';
}
let timer = 0;
const later = () => { clearTimeout(timer); timer = setTimeout(layout, 120); };
function layout() {
  clearTimeout(timer);
  const all = doc.querySelectorAll('p,h1,h2,h3,h4,h5,h6,li,ul,ol');
  const lines = new Set(), blocks = new Set(), lists = new Set();
  all.forEach(el => { decorate(el); const a = el.dataset; if (a.lh) lines.add(a.lh); if (a.bi) blocks.add(a.bi); if (a.li) lists.add(a.li); });
  const widths = new Set(), shades = new Set();
  doc.querySelectorAll('td,th').forEach(c => {
    const w = c.getAttribute('width') || columnWidth(c), span = +c.getAttribute('colspan') || 1, bg = hex(c.getAttribute('bgcolor') || '');
    c.dataset.w = /^[\d.]+%$/.test(w) ? `0 0 ${w}` : /^\d+$/.test(w) ? `0 0 ${w}px` : `${span} 1 0`; widths.add(c.dataset.w);
    if (bg) { c.dataset.bg = bg; shades.add(bg); } else delete c.dataset.bg;
  });
  let rules = '';
  lines.forEach(v => rules += `#doc [data-lh="${v}"]{line-height:${(v / 100 * NATURAL).toFixed(4)}!important}`);
  blocks.forEach(v => rules += `#doc [data-bi="${v}"]{margin-left:${v * 28}px!important}`);
  lists.forEach(v => rules += `#doc [data-li="${v}"]{padding-left:${v * 28}px}`);
  widths.forEach(v => rules += `#doc [data-w="${v}"]{flex:${v}}`);
  shades.forEach(v => rules += `#doc [data-bg="${v}"]{background:${v}}`);
  const dyn = $('dyn');
  const [t, r, b, l] = setup.m;
  if (view === 'text') {
    dyn.textContent = rules; floats.replaceChildren(); stage.style.cssText = 'width:auto'; zoomer.style.cssText = wide ? 'max-width:760px' : ''; flow.style.cssText = 'padding:18px 18px 55vh';
    return;
  }
  const room = setup.h - t - b, step = setup.h + gap;
  const z = wide && gap ? zoom : 1;
  stage.style.cssText = `width:${setup.w}px;margin:0;` + (z === 1 ? '' : `transform:scale(${z})`);
  zoomer.style.cssText = `width:${setup.w * z}px;margin:${gap ? PAD : 0}px auto`;
  flow.style.cssText = `padding:${t}px ${r}px 0 ${l}px`;
  const breaks = [...doc.querySelectorAll('[data-pb]')];
  breaks.forEach((el, i) => el.setAttribute('data-pb', i + 1));
  const push = breaks.map(() => 0);
  const apply = () => dyn.textContent = rules + push.map((n, i) => `#doc [data-pb="${i + 1}"]{padding-top:${n}px!important}`).join('');
  const setFloats = n => { while (floats.children.length > n * 2) floats.lastChild.remove(); while (floats.children.length < n * 2) { const x = document.createElement('div'); x.className = floats.children.length % 2 ? 'g' : 'a'; floats.appendChild(x); } [...floats.children].forEach(x => x.style.height = (x.className === 'a' ? room : b + gap + t) + 'px'); };
  const top = el => (el.getBoundingClientRect().top - flow.getBoundingClientRect().top) / z - t;
  apply();
  let count = Math.max(1, pages);
  for (let pass = 0; pass < 12; pass++) {
    setFloats(count);
    breaks.forEach((el, i) => { push[i] = 0; apply(); const y = top(el); const inPage = ((y % step) + step) % step; if (inPage > 1 && y > 1) { push[i] = step - inPage; apply(); } });
    const end = (doc.getBoundingClientRect().bottom - flow.getBoundingClientRect().top) / z - t;
    const need = Math.max(1, Math.ceil((end - 1) / step));
    if (need <= count) { count = need; break; }
    count = need + (pass > 2 ? 2 : 0);
  }
  setFloats(count);
  pages = count;
  flow.style.height = `${pages * step - gap - (gap ? 0 : 3)}px`;     // on paper: never a last empty sheet
  zoomer.style.height = `${(pages * step - gap - (gap ? 0 : 3)) * z + (gap ? PAD : 0)}px`;
  while (sheets.children.length > pages) sheets.lastChild.remove();
  while (sheets.children.length < pages) { const s = document.createElement('div'); s.className = 'sheet'; sheets.appendChild(s); }
  const fill = (text, n) => text.replaceAll('{page}', n).replaceAll('{pages}', pages);
  [...sheets.children].forEach((s, i) => {
    s.style.cssText = `top:${i * step}px;width:${setup.w}px;height:${setup.h}px${gap ? '' : ';box-shadow:none'}`;
    s.replaceChildren();
    const put = (text, where, align) => { if (!text) return; const x = document.createElement('i'); x.textContent = text; x.style.cssText = `left:${l}px;width:${setup.w - l - r}px;text-align:${align};` + (where ? `top:${setup.h - Math.max(28, b / 2 + 10)}px` : `top:${Math.max(8, t / 2 - 10)}px`); s.appendChild(x); };
    const n = i + 1;
    put(fill(setup.header, n), 0, 'left'); put(fill(setup.footer, n), 1, 'left');
    if (setup.numbers === 'Bottom centre') put(String(n), 1, 'center');
    if (setup.numbers === 'Bottom right') put(String(n), 1, 'right');
    if (setup.numbers === 'Top right') put(String(n), 0, 'right');
  });
}
function viewport() { document.body.className = view; }

// ---------- selection and undo ----------
function path(node, offset) { const p = [offset]; while (node && node !== doc) { p.unshift([...node.parentNode.childNodes].indexOf(node)); node = node.parentNode; } return node ? p : null; }
function resolve(p) { let n = doc; for (const i of p.slice(0, -1)) { if (!n.childNodes[i]) break; n = n.childNodes[i]; } return [n, Math.min(p[p.length - 1], n.nodeType === 3 ? n.length : n.childNodes.length)]; }
function range() { const s = getSelection(); return s.rangeCount && doc.contains(s.anchorNode) ? s.getRangeAt(0) : null; }
function snap() { const r = range() || savedRange; return { html: doc.innerHTML, a: r && path(r.startContainer, r.startOffset), b: r && path(r.endContainer, r.endOffset) }; }
function push(kind) {
  const now = Date.now();
  if (kind === 'typing' && lastKind === 'typing' && now - lastPush < 1500) { lastPush = now; return; }
  undoStack.push(snap()); if (undoStack.length > 60) undoStack.shift();
  redoStack = []; lastPush = now; lastKind = kind;
}
function restore(state) {
  doc.innerHTML = state.html;
  doc.querySelectorAll('img').forEach(el => el.addEventListener('load', later));
  if (state.a) select(resolve(state.a), resolve(state.b));
  layout(); touched();
}
function select(a, b) { const r = document.createRange(); r.setStart(...a); r.setEnd(...(b || a)); const s = getSelection(); s.removeAllRanges(); s.addRange(r); savedRange = r.cloneRange(); }
function keepSelection() { if (!range() && savedRange) { try { const s = getSelection(); s.removeAllRanges(); s.addRange(savedRange); } catch (e) { /* the text it was in is gone */ } } }
const blockAt = node => { const el = node && (node.nodeType === 1 ? node : node.parentElement); return el && doc.contains(el) ? el.closest('p,h1,h2,h3,h4,h5,h6,li') : null; };
function chosen() {
  const r = range(); if (!r) return [];
  const list = leaves(doc).filter(el => r.intersectsNode(el) && !el.querySelector('p,h1,h2,h3,h4'));
  // A selection that ends at the very start of a paragraph does not include it.
  if (list.length > 1 && !r.collapsed) { const last = list[list.length - 1], probe = document.createRange(); probe.setStart(last, 0); probe.setEnd(r.endContainer, r.endOffset); if (last.contains(r.endContainer) && !probe.toString()) list.pop(); }
  return r.collapsed ? [blockAt(r.startContainer)].filter(Boolean) : list;
}
function touched() { host.changed(); report(); }

// ---------- commands ----------
function styleOf(el) {
  if (!el) return 'Normal text';
  if (/^H[1-4]$/.test(el.tagName)) return 'Heading ' + el.tagName[1];
  const span = el.querySelector('span'), s = css(span && span.getAttribute('style')), size = points(s['font-size']), bold = +s['font-weight'] >= 600 || s['font-weight'] === 'bold';
  const back = hex(css(el.getAttribute('style'))['background-color'] || css(el.getAttribute('style')).background);
  if (size === 28 && bold) return 'Title';
  if (size === 15 && hex(s.color) === '#6b717a') return 'Subtitle';
  if (back === '#f6f7f9') return 'Quote';
  if (back === '#f1f2f4') return 'Code';
  return 'Normal text';
}
function applyStyle(name) {
  const st = styles[name]; if (!st) return;
  const done = [];
  for (const el of chosen()) {
    const inList = el.tagName === 'LI' || el.closest('li');
    let target = el;
    if (!inList) {
      target = document.createElement(st.level ? 'h' + st.level : 'p');
      for (const a of [...el.attributes]) target.setAttribute(a.name, a.value);
      target.append(...el.childNodes); el.replaceWith(target);
      const s = css(target.getAttribute('style'));
      s['margin-top'] = st.above_px + 'px'; s['margin-bottom'] = st.below_px + 'px'; delete s['background-color']; delete s['margin-left']; delete s['margin-right'];
      if (name === 'Quote') Object.assign(s, { 'background-color': '#F6F7F9', 'margin-left': '16px', 'margin-right': '16px' });
      if (name === 'Code') s['background-color'] = '#F1F2F4';
      target.setAttribute('style', cssText(s));
    }
    target.querySelectorAll('span,b,strong,font').forEach(x => { if (x.closest('ul,ol') !== target.closest('ul,ol')) return; const s = css(x.getAttribute('style')); for (const k of ['font-size', 'font-weight', 'color', 'font-family']) delete s[k]; if (/^(B|STRONG|FONT)$/.test(x.tagName)) x.replaceWith(...x.childNodes); else x.setAttribute('style', cssText(s)); });
    const nested = [...target.children].filter(c => /^(UL|OL)$/.test(c.tagName));
    const wrap = document.createElement('span');
    wrap.setAttribute('style', (name === 'Code' ? "font-family:'Consolas','monospace';" : '') + `font-size:${st.points}pt;font-weight:${st.bold ? 700 : 400};` + (st.color ? `color:${st.color};` : ''));
    wrap.append(...[...target.childNodes].filter(c => !nested.includes(c)));
    if (!wrap.childNodes.length) wrap.appendChild(document.createElement('br'));
    target.prepend(wrap); done.push(target);
  }
  if (done.length) { const r = document.createRange(), last = done[done.length - 1]; r.setStart(done[0], 0); r.setEnd(last, last.childNodes.length); if (done.length === 1) { r.selectNodeContents(last); r.collapse(false); } const s = getSelection(); s.removeAllRanges(); s.addRange(r); }
}
const kindOf = li => !li ? '' : li.className ? 'checks' : li.parentElement.tagName === 'OL' ? 'numbers' : 'bullets';
function toggleList(kind) {
  const els = chosen(); if (!els.length) return;
  const items = els.map(e => e.closest('li')).filter(Boolean);
  const mark = li => { if (kind === 'checks') li.className = li.className || 'unchecked'; else li.removeAttribute('class'); };
  const tag = kind === 'numbers' ? 'ol' : 'ul';
  if (items.length === els.length && items.every(li => kindOf(li) === kind)) {        // back to normal text
    for (const li of items) {
      const list = li.parentElement, p = document.createElement('p'), after = list.cloneNode(false); after.removeAttribute('data-k');
      const nested = [...li.children].filter(c => /^(UL|OL)$/.test(c.tagName));
      p.setAttribute('style', PLAIN); p.append(...[...li.childNodes].filter(c => !nested.includes(c)));
      while (li.nextSibling) after.appendChild(li.nextSibling);
      li.remove();
      const top = list.closest('li') || list;
      if (top !== list) { const outer = top.parentElement; const n = document.createElement('li'); n.setAttribute('style', li.getAttribute('style') || ''); n.append(...p.childNodes, ...nested); if (after.children.length) n.appendChild(after); top.after(n); if (!list.children.length) list.remove(); caret(n); if (!outer) return; continue; }
      list.after(p, ...nested, ...(after.children.length ? [after] : []));
      if (!list.children.length) list.remove();
      caret(p);
    }
    return;
  }
  if (items.length) {
    for (const list of new Set(items.map(li => li.parentElement))) {
      const n = document.createElement(tag); for (const a of [...list.attributes]) if (a.name !== 'type') n.setAttribute(a.name, a.value);
      const keep = snap(); n.append(...list.childNodes); [...n.children].forEach(li => li.tagName === 'LI' && mark(li)); list.replaceWith(n);
      if (keep.a) select(resolve(keep.a), resolve(keep.b));
    }
    return;
  }
  let list = null, last = null;
  for (const el of els) {
    if (!list || list.nextElementSibling !== el) {
      const before = el.previousElementSibling;
      if (before && before.tagName.toLowerCase() === tag && kindOf(before.lastElementChild) === kind && !list) list = before; else { list = document.createElement(tag); el.before(list); }
    }
    const li = document.createElement('li'); li.setAttribute('style', 'margin-top:0px;margin-bottom:4px;line-height:115%;'); mark(li);
    li.append(...el.childNodes); if (!li.childNodes.length) li.appendChild(document.createElement('br')); list.appendChild(li); el.remove(); last = li;
  }
  caret(last);
}
function caret(el) { if (!el) return; const r = document.createRange(); let n = el; while (n.lastChild && n.lastChild.nodeType === 1 && !/^(BR|IMG|UL|OL)$/.test(n.lastChild.tagName)) n = n.lastChild; if (n.lastChild && n.lastChild.nodeType === 3) r.setStart(n.lastChild, n.lastChild.length); else r.setStart(n, n.lastChild && n.lastChild.tagName !== 'BR' ? n.childNodes.length : 0); select([r.startContainer, r.startOffset]); }
function indent(by) {
  for (const el of chosen()) {
    const li = el.closest('li');
    if (!li) { const now = +(css(el.getAttribute('style'))['-qt-block-indent'] || 0) + by; setStyle(el, '-qt-block-indent', now > 0 ? String(Math.min(now, 8)) : null); continue; }
    const now = range(), keep = now && [now.startContainer, now.startOffset, now.endContainer, now.endOffset];   // moving text moves a live range
    if (by > 0) {
      const prev = li.previousElementSibling; if (!prev) continue;
      let sub = [...prev.children].reverse().find(c => /^(UL|OL)$/.test(c.tagName));
      if (!sub) { sub = document.createElement(li.parentElement.tagName); prev.appendChild(sub); }
      sub.appendChild(li);
    } else {
      const list = li.parentElement, up = list.parentElement.closest('li'); if (!up) continue;
      const rest = document.createElement(list.tagName); while (li.nextSibling) rest.appendChild(li.nextSibling);
      if (rest.children.length) li.appendChild(rest);
      up.after(li); if (!list.children.length) list.remove();
    }
    if (keep) select([keep[0], keep[1]], [keep[2], keep[3]]);
  }
}
function insertBlock(el) {
  const here = blockAt(range() && range().startContainer); let top = here;
  while (top && top.parentElement !== doc) top = top.parentElement;
  if (top) top.after(el); else doc.appendChild(el);
  let after = el;
  if (el.tagName !== 'P') { after = document.createElement('p'); after.setAttribute('style', PLAIN); after.innerHTML = '<br>'; el.after(after); }
  if (top && top.tagName === 'P' && !inline(top).length && el.tagName !== 'P') top.remove();
  caret(after);
}
const COMMANDS = {
  bold: () => document.execCommand('bold'), italic: () => document.execCommand('italic'), underline: () => document.execCommand('underline'),
  strike: () => document.execCommand('strikeThrough'), superscript: () => document.execCommand('superscript'), subscript: () => document.execCommand('subscript'),
  color: v => document.execCommand('foreColor', false, v || '#16191D'), highlight: v => document.execCommand('hiliteColor', false, v || 'transparent'),
  size: v => { document.execCommand('styleWithCSS', false, false); document.execCommand('fontSize', false, '7'); document.execCommand('styleWithCSS', false, true); doc.querySelectorAll('font[size="7"]').forEach(f => { const s = document.createElement('span'); s.setAttribute('style', `font-size:${v}pt;`); f.querySelectorAll('span').forEach(x => setStyle(x, 'font-size', null)); const had = range(); const keep = had && [had.startContainer, had.startOffset, had.endContainer, had.endOffset]; s.append(...f.childNodes); f.replaceWith(s); if (keep && doc.contains(keep[0])) select([keep[0], keep[1]], [keep[2], keep[3]]); }); },
  clear: () => document.execCommand('removeFormat'),
  style: applyStyle,
  align: v => chosen().forEach(el => { setStyle(el, 'text-align', null); if (v === 'left') el.removeAttribute('align'); else el.setAttribute('align', v); }),
  spacing: v => chosen().forEach(el => setStyle(el, 'line-height', Math.round(v * 100) + '%')),
  bullets: () => toggleList('bullets'), numbers: () => toggleList('numbers'), checks: () => toggleList('checks'),
  indent: () => indent(1), outdent: () => indent(-1),
  link: v => { const r = range(); if (!r) return; if (r.collapsed) document.execCommand('insertHTML', false, `<a href="${esc(v.url)}">${esc(v.text || v.url)}</a>`); else document.execCommand('createLink', false, v.url); },
  unlink: () => { const a = range() && blockAt(range().startContainer) && range().startContainer.parentElement.closest('a'); if (a) a.replaceWith(...a.childNodes); else document.execCommand('unlink'); },
  image: v => { const el = document.createElement('img'), max = setup.w - setup.m[1] - setup.m[3], w = Math.min(v.w, max); el.setAttribute('width', Math.round(w)); el.setAttribute('height', Math.round(v.h * w / v.w)); picture(el, 'dw-image:' + v.sha); const p = document.createElement('p'); p.setAttribute('style', PLAIN); p.appendChild(el); insertBlock(p); const next = document.createElement('p'); next.setAttribute('style', PLAIN); next.innerHTML = '<br>'; p.after(next); caret(next); },
  line: () => insertBlock(document.createElement('hr')),
  pagebreak: () => { const p = document.createElement('p'); p.setAttribute('style', 'margin-top:0px;margin-bottom:8px;page-break-before:always;line-height:115%;'); p.innerHTML = '<br>'; insertBlock(p); },
  text: v => document.execCommand('insertText', false, v),
  table: v => { const t = document.createElement('table'); for (const [k, x] of Object.entries({ border: 1, width: '100%', cellspacing: 0, cellpadding: 6, style: 'border-collapse:collapse;border-color:#C9CDD3;' })) t.setAttribute(k, x); let h = '<tbody>'; for (let r = 0; r < v.rows; r++) { h += '<tr>'; for (let c = 0; c < v.cols; c++) h += `<td width="${Math.floor(100 / v.cols)}%"${r ? '' : ' bgcolor="#F1F2F4"'}><p style="margin-top:0px;margin-bottom:0px;line-height:115%;"><br></p></td>`; h += '</tr>'; } t.innerHTML = h + '</tbody>'; insertBlock(t); caret(t.querySelector('p')); }
};
const headings = () => [...doc.children].filter(el => /^H[1-4]$/.test(el.tagName) || (el.tagName === 'P' && styleOf(el) === 'Title')).filter(el => el.textContent.trim());
function report() {
  if (quiet) return;
  const r = range(), el = blockAt(r && r.startContainer), on = c => { try { return document.queryCommandState(c); } catch (e) { return false; } };
  const at = r && (r.startContainer.nodeType === 1 ? r.startContainer : r.startContainer.parentElement), a = at && doc.contains(at) && at.closest('a');
  host.state(JSON.stringify({ bold: on('bold'), italic: on('italic'), underline: on('underline'), strike: on('strikeThrough'), style: styleOf(el),
    align: el && el.getAttribute('align') || 'left', list: kindOf(el && el.closest('li')), size: at ? Math.round(parseFloat(getComputedStyle(at).fontSize) * .75 * 10) / 10 : 11,
    link: a ? a.getAttribute('href') : '', canUndo: undoStack.length > 0, canRedo: redoStack.length > 0, pages, words: countWords(plainText()),
    outline: wide ? headings().slice(0, 200).map(el => [/^H/.test(el.tagName) ? +el.tagName[1] : 1, el.textContent.trim().slice(0, 80)]) : [] }));
}

// ---------- events ----------
let wordsBefore = null;
doc.addEventListener('beforeinput', e => {
  if (e.inputType === 'historyUndo') { e.preventDefault(); DW.undo(); return; }
  if (e.inputType === 'historyRedo') { e.preventDefault(); DW.redo(); return; }
  if (/^format/.test(e.inputType) && !quiet) { e.preventDefault(); return; }
  if (quiet) return;
  push(/^(insertText|insertCompositionText|deleteContentBackward)$/.test(e.inputType) ? 'typing' : e.inputType);
  const b = blockAt(range() && range().startContainer);
  wordsBefore = /^insert(Text|CompositionText|ReplacementText)$/.test(e.inputType) && b ? [b, countWords(b.textContent)] : null;
});
doc.addEventListener('input', e => {
  if (quiet) return;
  if (wordsBefore && doc.contains(wordsBefore[0])) typed += Math.max(0, countWords(wordsBefore[0].textContent) - wordsBefore[1]);
  wordsBefore = null;
  if (e.inputType === 'insertParagraph') { const li = blockAt(range() && range().startContainer); if (li && li.className === 'checked' && !li.textContent) li.className = 'unchecked';
    // After a heading, a title or a quote the next paragraph is normal text.
    const prev = li && li.previousElementSibling;
    if (li && li.tagName !== 'LI' && !li.textContent && prev && styleOf(prev) !== 'Normal text' && styleOf(prev) !== 'Code') { const p = document.createElement('p'); p.setAttribute('style', PLAIN); p.innerHTML = '<br>'; li.replaceWith(p); caret(p); } }
  tidy(); later(); touched();
});
/* The browser sometimes makes blocks of its own. Give them the shape of a normal paragraph. */
function tidy() {
  for (const n of [...doc.childNodes]) {
    if (n.nodeType === 3 || (n.nodeType === 1 && !BLOCK.has(n.tagName) && !/^(UL|OL|TABLE|HR)$/.test(n.tagName))) { const s = snap(), p = document.createElement('p'); p.setAttribute('style', PLAIN); n.before(p); p.appendChild(n); if (s.a && s.a.length > 1) { s.a.splice(1, 0, 0); s.b.splice(1, 0, 0); select(resolve(s.a), resolve(s.b)); } }
    else if (n.tagName === 'DIV') { const p = document.createElement('p'); p.setAttribute('style', PLAIN); const r = range(), at = r && [r.startContainer, r.startOffset]; p.append(...n.childNodes); n.replaceWith(p); if (at) select([at[0] === n ? p : at[0], at[1]]); }
    else if (n.tagName !== 'HR' && BLOCK.has(n.tagName) && !n.getAttribute('style')) n.setAttribute('style', PLAIN);
  }
  if (!doc.children.length) { doc.innerHTML = `<p style="${PLAIN}"><br></p>`; caret(doc.firstChild); }
}
doc.addEventListener('paste', e => {
  e.preventDefault(); push('paste');
  const html = e.clipboardData.getData('text/html'), text = e.clipboardData.getData('text/plain');
  quiet = true;
  if (html) document.execCommand('insertHTML', false, blocksOf(html).map(([el]) => write(el)).join('').replace(/dw-image:/g, 'img/'));
  else document.execCommand('insertText', false, text);
  quiet = false;
  doc.querySelectorAll('img:not([data-sha])').forEach(el => { const m = (el.getAttribute('src') || '').match(/([0-9a-f]{40})$/); if (m) el.setAttribute('data-sha', m[1]); else el.remove(); });
  tidy(); layout(); touched();
});
doc.addEventListener('drop', e => e.preventDefault());
doc.addEventListener('click', e => {
  const li = e.target.closest && e.target.closest('li.checked,li.unchecked');
  if (li) { const box = li.getBoundingClientRect(); if (e.clientX < box.left + 2 && e.clientY < box.top + 30) { e.preventDefault(); push('check'); li.className = li.className === 'checked' ? 'unchecked' : 'checked'; touched(); return; } }
  const a = e.target.closest && e.target.closest('a');
  if (a && !editing) { e.preventDefault(); host.link(a.getAttribute('href')); }
});
document.addEventListener('selectionchange', () => { const r = range(); if (r) { savedRange = r.cloneRange(); if (editing) report(); } });

// ---------- what the app calls ----------
const DW = window.DW = {
  load(o) {
    setup = o.setup; styles = o.styles || styles; view = o.view || view; wide = !!o.wide; zoom = o.zoom || 1; pages = 1; typed = 0; original = new Map(); undoStack = []; redoStack = [];
    viewport(); doc.replaceChildren(); scrollTo(0, 0);
    const fresh = [];
    for (const [el, src] of blocksOf(o.html || '')) { const k = String(nextKey++); el.setAttribute('data-k', k); doc.appendChild(el); fresh.push([k, el, src]); }
    if (!doc.children.length) doc.innerHTML = `<p style="${PLAIN}"><br></p>`;
    for (const [k, el, src] of fresh) original.set(k, { src, norm: write(el) });
    document.execCommand('styleWithCSS', false, true); document.execCommand('defaultParagraphSeparator', false, 'p');
    DW.edit(!!o.edit); layout(); report(); host.ready();
    document.fonts.ready.then(() => { layout(); report(); });
  },
  edit(on) { editing = on; doc.contentEditable = on ? 'true' : 'false'; if (!on) { doc.blur(); getSelection().removeAllRanges(); } else { doc.focus(); if (!range()) caret(leaves(doc).pop()); } },
  view(v) { view = v; viewport(); layout(); },
  run(name, value) {
    if (!COMMANDS[name]) return;
    doc.focus({ preventScroll: true }); keepSelection(); push(name); quiet = true;
    try { COMMANDS[name](value); } finally { quiet = false; }
    tidy(); layout(); touched();
  },
  /* Keeps the text that is at the top of the screen where it is. */
  zoom(z) { const at = scrollY / zoom; zoom = z; layout(); scrollTo(0, at * z); },
  go(i) { const h = headings()[i]; if (h) h.scrollIntoView({ block: 'start', behavior: 'smooth' }); },
  undo() { if (undoStack.length) { redoStack.push(snap()); restore(undoStack.pop()); lastKind = ''; } },
  redo() { if (redoStack.length) { undoStack.push(snap()); restore(redoStack.pop()); lastKind = ''; } },
  collect() {
    layout();
    const html = output(), text = plainText(), t = typed; typed = 0;
    return JSON.stringify({ html, words: countWords(text), pages: view === 'text' ? 0 : pages, preview: text.split(/\s+/).filter(Boolean).join(' ').slice(0, 300), typed: t });
  },
  find(text, back) { if (!text) return false; quiet = true; const ok = window.find(text, false, !!back, true, false, false, false); quiet = false; return ok; },
  pictures() { doc.querySelectorAll('img[data-missing]').forEach(el => { el.src = 'img/' + el.dataset.sha + '?' + Date.now(); }); },
  /* For the PDF: sheets directly under each other. Returns the number of sheets and their size in px. */
print(on) {
    if (on && !DW._was) DW._was = view;
    if (on) { view = 'page'; gap = 0; } else { view = DW._was || view; DW._was = ''; gap = GAP; }
    viewport(); layout(); scrollTo(0, 0);
    return JSON.stringify({ pages, w: setup.w, h: setup.h, left: stage.getBoundingClientRect().left });
  }
};
})();
