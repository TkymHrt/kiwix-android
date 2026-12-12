// node tools/translation/test.cjs Animal.html Bird.html 地球.html 日本.html (requires jsdom)
const fs = require('node:fs');
const path = require('node:path');
const assert = require('node:assert/strict');
const { JSDOM } = require('jsdom');
const script = fs.readFileSync(path.join(__dirname, '../../core/src/main/res/raw/article_translation.js'), 'utf8');
const files = process.argv.slice(2);
assert(files.length > 0);
for (const file of files) {
  const { window } = new JSDOM(fs.readFileSync(file, 'utf8'), {
    runScripts: 'outside-only', url: 'https://kiwix.app/article'
  });
  const doc = window.document;
  window.scrollBy = () => {};
  const before = doc.body.innerHTML;
  const originals = [...doc.querySelectorAll('a, sup.reference, img, table')];
  const info = window.eval(script);
  const api = window.rodinReader;
  assert(info.size > 0);
  assert.equal(window.eval(script).id, info.id);
  const firstIndex = api.next(true).i;
  api.apply(firstIndex, '途中の文', 'ja', true);
  const preview = doc.querySelector('.rodin-translation[aria-busy=true]');
  assert.equal(preview.textContent, '途中の文');
  assert.equal(api.counts().done, 0);
  assert.equal(api.speech().length, 0);
  api.mode(true);
  api.apply(firstIndex, '途中の文を更新', 'ja', true);
  assert.equal(preview.textContent, '途中の文を更新');
  assert(!preview.previousElementSibling.hidden);
  api.mode(false);
  api.discard();
  assert(!preview.isConnected);
  assert.equal(api.next(true).i, firstIndex);
  assert.equal(doc.body.innerHTML === before, true);
  if (info.size > 10) {
    const blocks = [...doc.querySelectorAll('.mw-parser-output p')];
    const target = blocks.find(p => !p.closest('table,figure,nav') && p.textContent.length > 180 &&
      blocks.indexOf(p) > 10);
    for (const p of blocks) {
      const top = p === target ? 15 : window.innerHeight * 6;
      p.getBoundingClientRect = () => ({top, height: 80, bottom: top + 80});
    }
    assert(api.next().i > 0);
    assert(api.next().text.length > 100);
    for (const p of blocks) delete p.getBoundingClientRect;
  }
  for (let j = 0; j < info.size; j++) {
    const part = api.next(true);
    assert(part.text.length > 0);
    api.apply(part.i, '<a href="wrong">訳文</a>', 'ja');
  }
  assert.equal(api.next(), null);
  assert.equal(api.counts().done, info.size);
  assert.equal(api.speech().length, info.size);
  assert.equal(doc.querySelectorAll('.rodin-translation a').length, 0);
  const first = doc.querySelector('.rodin-translation[role=button]');
  assert(first.previousElementSibling.hidden);
  first.click();
  assert(!first.previousElementSibling.hidden);
  assert(first.previousElementSibling.querySelector('a'));
  api.mode(true);
  assert.equal(doc.querySelectorAll('[hidden] + .rodin-translation').length, 0);
  api.mode(false);
  assert(first.previousElementSibling.hidden);
  assert(originals.every(node => node.isConnected));
  api.clear();
  assert.equal(before === doc.body.innerHTML, true);
  console.log(file, info.size, 'paragraphs;', originals.length, 'original elements retained');
  window.close();
}

const html = '<article><p>One</p><p>Two</p><p>Three</p><table><tr><td><p>Ignored</p></td></tr></table></article>';
for (const host of ['example.org', 'kiwix.app']) {
  const { window } = new JSDOM(html, { runScripts: 'outside-only', url: 'https://' + host + '/test' });
  const original = window.document.body.innerHTML;
  const info = window.eval(script);
  if (host === 'example.org') {
    assert.equal(info, null);
  } else {
    assert.equal(info.size, 3);
    const api = window.rodinReader;
    const paragraphs = [...window.document.querySelectorAll('p')];
    paragraphs.forEach((p, i) => {
      const top = [7000, 1200, 80][i];
      p.getBoundingClientRect = () => ({ top, bottom: top + 40, height: 40 });
    });
    assert.equal(api.next().i, 2);
    api.apply(2, '仮', 'ja', true);
    const node = window.document.querySelector('.rodin-translation');
    api.apply(2, '<script>bad()</script>', 'ja', true);
    assert.equal(node.querySelector('script'), null);
    assert.equal(node.textContent, '<script>bad()</script>');
    api.apply(2, '三', 'ja');
    assert.equal(node.textContent, '三');
    assert(!node.hasAttribute('aria-busy'));
    api.discard();
    assert(node.isConnected);
    assert.equal(api.next().i, 1);
    api.apply(1, '一部', 'ja', true);
    api.apply(1, '', 'ja', true);
    assert.equal(api.next().i, 1);
    api.apply(1, '再試行', 'ja', true);
    api.apply(1, '', 'ja');
    assert(!paragraphs[1].hidden);
    assert(api.next().idle);
    assert.equal(api.next(true).i, 0);
    api.apply(0, '一', 'ja');
    assert.equal(api.counts().failed, 1);
    assert.equal(api.speech().join('/'), '一/三');
    api.clear();
    assert.equal(window.document.body.innerHTML, original);
  }
  window.close();
}
