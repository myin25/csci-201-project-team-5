// Run with node src/test/js/logout.test.cjs
const { test } = require('node:test');
const assert = require('node:assert/strict');
const { readFileSync } = require('node:fs');
const { runInNewContext } = require('node:vm');
const { join } = require('node:path');

function openPage(fetch, destination) {
  const status = { hidden: true, textContent: '' };
  const location = { href: 'current-page.html' };
  const attributes = new Map();
  const control = {
    dataset: { logout: destination },
    getAttribute: key => attributes.get(key),
    setAttribute: (key, value) => attributes.set(key, value),
    removeAttribute: key => attributes.delete(key),
  };
  let click;
  runInNewContext(readFileSync(join(__dirname, '../../main/webapp/js/api.js'), 'utf8'), {
    document: {
      addEventListener(type, handler) { if (type === 'click') click = handler; },
      getElementById() { return status; },
    },
    window: { location },
    fetch,
  });
  return {
    status, location, attributes,
    logOut() { return click({ target: { closest: () => control }, preventDefault() {} }); },
  };
}

test('failed logout stays on the page and allows a retry', async () => {
  let requests = 0;
  const page = openPage(async (url, options) => {
    assert.equal(url, 'api/logout');
    assert.equal(options.method, 'POST');
    if (++requests === 1) throw new Error('offline');
    return { ok: false, status: 500, json: async () => ({ error: 'Server down' }) };
  });

  await page.logOut();
  await page.logOut();
  assert.equal(requests, 2);
  assert.equal(page.location.href, 'current-page.html');
  assert.equal(page.status.hidden, false);
  assert.match(page.status.textContent, /Could not log out/);
  assert.equal(page.attributes.has('aria-disabled'), false);
});

test('only a confirmed logout returns home', async () => {
  let confirm = false;
  const page = openPage(async () => ({
    ok: true, status: 200, json: async () => confirm ? { message: 'Logged out' } : {},
  }), 'index.html');

  await page.logOut();
  assert.equal(page.location.href, 'current-page.html');
  confirm = true;
  await page.logOut();
  assert.equal(page.location.href, 'index.html');
  assert.equal(page.status.hidden, true);
});
