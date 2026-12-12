(() => {
  if (location.origin !== 'https://kiwix.app') return null;
  if (window.rodinReader) return window.rodinReader.info;
  const root = document.querySelector('.mw-parser-output') || document.querySelector('article,main');
  if (!root) return null;
  const parts = [];
  for (const p of root.querySelectorAll('p')) {
    if (p.closest('table,figure,aside,nav,footer,sup,pre,code,[hidden],[translate=no]')) continue;
    const copy = p.cloneNode(true);
    copy.querySelectorAll('script,style,sup.reference,.mw-editsection,.noprint,rt,[hidden]').forEach(n => n.remove());
    const text = copy.textContent.trim();
    if (text) parts.push({p, text});
  }
  const info = {size: parts.length, lang: document.documentElement.lang, id: crypto.randomUUID()};
  let parallel = false;
  let draft = null;
  let last = scrollY;
  let direction = 1;
  function anchor() {
    // Keep the paragraph at the reading position stable when earlier blocks change height.
    const element = document.elementFromPoint?.(innerWidth / 2, 24);
    if (!element) return () => {};
    const item = parts.find(x => x.node === element || x.p.contains(element));
    const current = () => item ? (item.p.hidden ? item.node : item.p) : element;
    const top = current().getBoundingClientRect().top;
    return () => {
      if (current().isConnected) window.scrollBy(0, current().getBoundingClientRect().top - top);
      last = scrollY;
    };
  }
  function render(item) {
    if (!item.node) return;
    const fixed = parallel || item.p.querySelector('img,video,audio,math,svg,input,button');
    item.p.hidden = !fixed && !item.expanded;
    item.node.style.minHeight = item === draft && item.p.hidden ? item.originalHeight + 'px' : '';
    if (fixed) {
      item.node.removeAttribute('role');
      item.node.removeAttribute('tabindex');
      item.node.removeAttribute('aria-expanded');
    } else {
      item.node.tabIndex = 0;
      item.node.setAttribute('role', 'button');
      item.node.setAttribute('aria-expanded', String(!item.p.hidden));
    }
    item.node.style.borderInlineStart = item.p.hidden ? '' : '3px solid #528bc5';
    item.node.style.paddingInlineStart = item.p.hidden ? '' : '0.8em';
  }
  function translationNode(item, lang) {
    const node = document.createElement('p');
    node.className = 'rodin-translation';
    node.dir = 'auto';
    node.lang = lang;
    const toggle = () => {
      if (parallel || !node.hasAttribute('role') || !window.getSelection().isCollapsed) return;
      const top = (item.p.hidden ? node : item.p).getBoundingClientRect().top;
      item.expanded = !item.expanded;
      render(item);
      const current = (item.p.hidden ? node : item.p).getBoundingClientRect().top;
      window.scrollBy(0, current - Math.max(0, top));
    };
    node.addEventListener('click', toggle);
    node.addEventListener('keydown', e => {
      if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); toggle(); }
    });
    item.originalHeight = item.p.getBoundingClientRect().height;
    item.p.after(node);
    return node;
  }
  function discard(i) {
    if (!draft || (i !== undefined && draft !== parts[i])) return;
    const restore = anchor();
    draft.p.hidden = false;
    draft.node.remove();
    draft.node = null;
    draft.expanded = false;
    draft = null;
    restore();
  }
  function followReference() {
    const target = document.querySelector(':target');
    const item = target && parts.find(x => x.p.hidden && x.p.contains(target));
    if (item) {
      item.expanded = true;
      render(item);
      target.scrollIntoView();
    }
  }
  window.addEventListener('hashchange', followReference);
  window.rodinReader = {
    info,
    mode(value) {
      if (value === parallel) return;
      const restore = anchor();
      parallel = value;
      parts.forEach(item => {
        item.expanded = false;
        render(item);
      });
      restore();
    },
    next(all = false) {
      if (scrollY !== last) direction = Math.sign(scrollY - last);
      last = scrollY;
      let best = Infinity, i = -1, remaining = false;
      for (const [index, item] of parts.entries()) {
        if (item.node || item.failed || !item.p.isConnected) continue;
        remaining = true;
        const {top, bottom, height} = item.p.getBoundingClientRect();
        if (!height && !all) continue;
        const distance = Math.max(0, -bottom, top - innerHeight);
        const ahead = direction > 0 ? top >= innerHeight : bottom <= 0;
        if (!all && distance > innerHeight * (ahead ? 2 : 1)) continue;
        const score = distance === 0 ? Math.max(0, top) :
          innerHeight + distance + (ahead ? 0 : 2 * innerHeight);
        if (score < best) { best = score; i = index; }
      }
      if (i < 0 && remaining && !all && scrollY < 1 && !parts.some(x => x.node)) {
        i = parts.findIndex(x => !x.failed && x.p.isConnected && x.p.getClientRects().length);
      }
      if (i >= 0) return {i, text: parts[i].text};
      return remaining ? {idle: true} : null;
    },
    counts() {
      return {done: parts.filter(x => x.node && x !== draft).length, failed: parts.filter(x => x.failed).length};
    },
    speech() {
      return parts.filter(x => x !== draft).map(x => x.node?.textContent).filter(Boolean);
    },
    discard,
    apply(i, text, lang, preview = false) {
      const item = parts[i];
      if (!item || item.failed || (item.node && item !== draft) || !item.p.isConnected) return;
      if (draft && draft !== item) discard();
      if (!text) {
        discard(i);
        if (!preview) item.failed = true;
        return;
      }
      const restore = anchor();
      if (!item.node) item.node = translationNode(item, lang);
      draft = preview ? item : null;
      item.node.textContent = text;
      if (preview) {
        item.node.setAttribute('aria-busy', 'true');
        const caret = document.createElement('span');
        caret.style.cssText = 'border-inline-start:2px solid #528bc5;margin-inline-start:2px';
        item.node.append(caret);
      } else {
        item.node.removeAttribute('aria-busy');
      }
      render(item);
      restore();
    },
    clear() {
      const restore = anchor();
      window.removeEventListener('hashchange', followReference);
      parts.forEach(item => {
        if (item.node) {
          item.p.hidden = false;
          item.node.remove();
        }
      });
      delete window.rodinReader;
      restore();
    }
  };
  return info;
})()
