// Run with: node src/test/js/account.test.cjs
const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const webapp = path.resolve(__dirname, '../../main/webapp');

async function openAccount(status, data, { networkError = false, brokenForm = false } = {}) {
  const html = fs.readFileSync(path.join(webapp, 'account.html'), 'utf8');
  const nodes = new Map();
  for (const match of html.matchAll(/<[^>]+\bid="([^"]+)"[^>]*>/g)) {
    nodes.set(match[1], {
      hidden: /\bhidden\b/.test(match[0]),
      textContent: '', value: '',
      replaceChildren() {}, appendChild() {}, addEventListener() {},
      querySelector() { return {}; },
    });
  }
  if (brokenForm) nodes.delete('username-form');
  const events = new Map();
  const requests = [];
  const context = vm.createContext({
    document: {
      addEventListener(name, handler) { events.set(name, handler); },
      getElementById(id) { return nodes.get(id); },
      querySelectorAll() { return []; },
      createElement() { return { textContent: '' }; },
    },
    window: { location: { pathname: '/account.html', search: '', href: '' } },
    setInterval() {},
    async fetch(url) {
      requests.push(url);
      if (networkError) throw new Error('offline');
      return { status, ok: status === 200, async json() {
        return url.endsWith('/dashboard')
          ? { bids: [], listings: [], queue: [], history: [] } : data;
      } };
    },
  });
  for (const file of ['api.js', 'account.js']) {
    vm.runInContext(fs.readFileSync(path.join(webapp, 'js', file), 'utf8'), context);
  }
  await events.get('DOMContentLoaded')();
  return { nodes, requests, location: context.window.location };
}

test('guest is redirected before dashboard forms initialize, with no logout link', async () => {
  const { nodes, requests, location } = await openAccount(401, {}, { brokenForm: true });
  assert.equal(location.href, 'login.html?returnTo=account.html');
  assert.equal(nodes.get('account-logout').hidden, true);
  assert.equal(nodes.get('account-signin').hidden, false);
  assert.equal(nodes.get('page').hidden, true);
  assert.deepEqual(requests, ['api/account']);
});

test('network failure shows an error and keeps the sign-in link available', async () => {
  const { nodes } = await openAccount(0, {}, { networkError: true });
  assert.equal(nodes.get('page-error').hidden, false);
  assert.match(nodes.get('page-error').textContent, /Could not reach the server/);
  assert.equal(nodes.get('page-loading').hidden, true);
  assert.equal(nodes.get('account-logout').hidden, true);
});

const profile = { firstName: 'Test', lastName: 'Student', username: 'student',
  email: 'student@usc.edu', balance: 0, availableBalance: 0, heldForBids: 0 };

test('authenticated visitor gets dashboard and logout navigation', async () => {
  const { nodes, requests } = await openAccount(200, profile);
  assert.equal(nodes.get('page').hidden, false);
  assert.equal(nodes.get('account-signin').hidden, true);
  assert.equal(nodes.get('account-logout').hidden, false);
  assert.equal(nodes.get('page-loading').hidden, true);
  assert.deepEqual(requests, ['api/account', 'api/account/dashboard']);
});

test('form initialization failure is displayed instead of leaving a blank page', async () => {
  const { nodes } = await openAccount(200, profile, { brokenForm: true });
  assert.equal(nodes.get('page-error').hidden, false);
  assert.ok(nodes.get('page-error').textContent);
  assert.equal(nodes.get('page-loading').hidden, true);
});
