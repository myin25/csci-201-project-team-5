// Run with node src/test/js/marketplace.test.cjs
const { test } = require('node:test');
const assert = require('node:assert/strict');
const { readFileSync } = require('node:fs');
const { runInNewContext } = require('node:vm');
const { join } = require('node:path');

const source = readFileSync(join(__dirname, '../../main/webapp/js/marketplace.js'), 'utf8');
const flush = () => new Promise(setImmediate);
const reply = (status, body) => ({ ok: status === 200, status, json: async () => body });

async function openMarketplace() {
  const nodes = new Map();
  const handlers = new Map();
  const pending = new Map();
  const page = { nodes, handlers, pending, address: '', reloaded: false, logoutStatus: 500 };
  runInNewContext(source, {
    URLSearchParams,
    setInterval() {},
    window: {
      location: { search: '', reload() { page.reloaded = true; } },
      history: { replaceState(_, __, url) { page.address = url; } },
    },
    document: {
      getElementById(id) {
        if (!nodes.has(id)) nodes.set(id, {
          value: '', textContent: '',
          addEventListener(event, callback) { handlers.set(id + ':' + event, callback); },
        });
        return nodes.get(id);
      },
    },
    fetch(url) {
      if (url.startsWith('api/listings')) {
        return new Promise(resolve => pending.set(url, resolve));
      }
      return Promise.resolve(url === 'api/logout'
        ? reply(page.logoutStatus, { message: 'Logged out' }) : reply(200, {}));
    },
  });
  await flush();
  pending.get('api/listings')(reply(200, { listings: [] }));
  await flush();
  return page;
}

test('slow search errors cannot replace the current results', async () => {
  const page = await openMarketplace();
  for (const term of ['first', 'second']) {
    page.nodes.get('keyword').value = term;
    page.handlers.get('filters:submit')({ preventDefault() {} });
  }
  page.pending.get('api/listings?q=second')(reply(200, { listings: [] }));
  await flush();
  page.pending.get('api/listings?q=first')(reply(500, { error: 'First request failed' }));
  await flush();

  assert.match(page.address, /q=second/);
  assert.equal(page.nodes.get('result-count').textContent, '0 active auctions');
  assert.match(page.nodes.get('status').textContent, /No auctions match/);
});

test('failed logout shows an error and can be retried', async () => {
  const page = await openMarketplace();
  await page.handlers.get('logout:click')();
  assert.equal(page.reloaded, false);
  assert.match(page.nodes.get('logout-error').textContent, /Could not log out/);
  assert.equal(page.nodes.get('logout').disabled, false);

  page.logoutStatus = 200;
  await page.handlers.get('logout:click')();
  assert.equal(page.reloaded, true);
});
