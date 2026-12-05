// Run with node src/test/js/auction.test.cjs
const { test } = require('node:test');
const assert = require('node:assert/strict');
const { readFileSync } = require('node:fs');
const { runInNewContext } = require('node:vm');
const { join } = require('node:path');

async function openAuction(viewer = {}) {
  const nodes = new Map();
  const fetches = [];
  const events = new Map();
  const beacons = [];
  const intervals = new Map();
  const timeouts = new Map();
  let nextTimer = 0;
  let now = Date.now();
  let bids = [];
  let snapshot = { currentPrice: '50.00', startingPrice: '50.00', minimumBid: '50.00',
    secondsLeft: 60, status: 'ACTIVE', active: true, admitted: true, ...viewer };
  let socket;
  class WebSocket {
    static OPEN = 1;
    readyState = WebSocket.OPEN;
    sent = [];
    constructor() { socket = this; }
    send(message) { this.sent.push(JSON.parse(message)); }
    close() { this.closed = true; }
  }
  function element() {
    return {
      dataset: {},
      children: [],
      addEventListener(name, handler) { this[name] = handler; },
      appendChild(child) { this.children.push(child); },
      insertBefore(child, next) {
        const position = next ? this.children.indexOf(next) : this.children.length;
        this.children.splice(position, 0, child);
      },
    };
  }
  runInNewContext(readFileSync(join(__dirname, '../../main/webapp/js/auction.js'), 'utf8'), {
    URLSearchParams,
    Date: class extends Date { static now() { return now; } },
    WebSocket,
    navigator: { sendBeacon: url => beacons.push(url) },
    document: {
      createElement: element,
      addEventListener(name, handler) { events.set(name, handler); },
      getElementById(id) {
        if (!nodes.has(id)) {
          nodes.set(id, element());
        }
        return nodes.get(id);
      },
    },
    window: {
      location: { search: '?listing=1', protocol: 'http:', host: 'localhost', pathname: '/auction.html' },
      setInterval(callback, delay) {
        intervals.set(++nextTimer, { callback, delay });
        return nextTimer;
      },
      clearInterval(id) { intervals.delete(id); },
      setTimeout(callback) {
        timeouts.set(++nextTimer, callback);
        return nextTimer;
      },
      clearTimeout(id) { timeouts.delete(id); },
      addEventListener(name, handler) { events.set(name, handler); },
    },
    async fetch(url, options) {
      fetches.push(url);
      if (url === 'api/listings/1') {
        assert.equal(options.method, 'DELETE');
        return { ok: true, json: async () => ({ removed: true }) };
      }
      return { ok: true, async json() {
        return url.startsWith('api/auctions/')
          ? snapshot
          : { bids };
      } };
    },
    console,
  });
  await new Promise(setImmediate);
  return {
    nodes, fetches, socket, events, beacons, intervals, timeouts,
    changeSnapshot(changes) { snapshot = { ...snapshot, ...changes }; },
    changeHistory(history) { bids = history; },
    advanceTime(ms) { now += ms; },
  };
}

test('the browser submits the first bid at the starting price after a socket snapshot', async () => {
  const { nodes, fetches, socket } = await openAuction();
  assert.equal(nodes.get('bid-hint').textContent, 'Next bid must be at least $50.00.');
  socket.onmessage({ data: JSON.stringify({
    type: 'STATE', currentPrice: '50.00', secondsLeft: 60, admitted: true,
  }) });
  nodes.get('amount').value = '50.00';
  nodes.get('bid-form').submit({ preventDefault() {} });

  assert.deepEqual(socket.sent, [{ action: 'bid', amount: '50.00' }]);
  assert.deepEqual(fetches, ['api/auctions/1', 'api/bids?listingId=1']);
});

for (const viewer of [{ isSeller: true }, { verified: false }]) {
  test(`socket updates cannot enable bidding for ${viewer.isSeller ? 'the seller' : 'an unverified viewer'}`, async () => {
    const { nodes, socket } = await openAuction(viewer);
    const reason = nodes.get('bid-hint').textContent;
    socket.onmessage({ data: JSON.stringify({
      type: 'STATE', currentPrice: '50.00', secondsLeft: 60, admitted: true,
    }) });
    socket.onmessage({ data: JSON.stringify({ type: 'QUEUE_UPDATE', admitted: true }) });

    assert.equal(nodes.get('bid-button').disabled, true);
    assert.equal(nodes.get('amount').disabled, true);
    assert.equal(nodes.get('bid-hint').textContent, reason);
    nodes.get('amount').value = '50.00';
    nodes.get('bid-form').submit({ preventDefault() {} });
    assert.deepEqual(socket.sent, []);
  });
}

test('closing a tab closes its socket without leaving the account’s queue or seat', async () => {
  const { events, socket, beacons } = await openAuction();

  events.get('pagehide')();

  assert.equal(socket.closed, true);
  assert.deepEqual(beacons, []);
});

test('a late bid event or snapshot cannot roll back the displayed auction', async () => {
  const { nodes, socket } = await openAuction();
  const send = message => socket.onmessage({ data: JSON.stringify(message) });
  send({ type: 'BID_PLACED', currentPrice: '60.00', highestBidderId: 7, secondsLeft: 180 });
  send({ type: 'BID_PLACED', currentPrice: '55.00', highestBidderId: 4, secondsLeft: 30 });
  send({ type: 'STATE', currentPrice: '55.00', highestBidderId: 4, secondsLeft: 28, watchers: 8 });

  assert.equal(nodes.get('price').textContent, '$60.00');
  assert.equal(nodes.get('leader').textContent, 'Highest bid by user #7.');
  assert.equal(nodes.get('countdown').textContent, '3:00');
  assert.equal(nodes.get('watchers').textContent, '8 watching');
  assert.equal(nodes.get('feed').children.length, 1);

  send({ type: 'AUCTION_ENDED' });
  send({ type: 'BID_PLACED', currentPrice: '65.00', highestBidderId: 9, secondsLeft: 180 });
  assert.equal(nodes.get('countdown').textContent, 'Ended');
  assert.equal(nodes.get('price').textContent, '$60.00');
});

test('a disconnected viewer sees a missed auction ending and stops reconnecting', async () => {
  const page = await openAuction();
  page.changeSnapshot({ status: 'SOLD', active: false, secondsLeft: 0 });

  page.socket.onclose();
  await new Promise(setImmediate);

  assert.equal(page.nodes.get('countdown').textContent, 'Ended');
  assert.equal(page.nodes.get('connection').textContent, 'Auction ended');
  assert.equal(page.nodes.get('bid-button').disabled, true);
  assert.equal(page.timeouts.size, 0);
});

test('the waiting page picks up a promotion without a WebSocket message', async () => {
  const page = await openAuction({ admitted: false, queuePosition: 1, queueLength: 3 });
  assert.equal(page.nodes.get('bid-button').disabled, true);
  page.socket.onopen();
  page.changeSnapshot({ admitted: true, queuePosition: 0, queueLength: 2 });

  page.advanceTime(20000);
  const check = [...page.intervals.values()].find(timer => timer.delay === 5000);
  check.callback();
  await new Promise(setImmediate);

  assert.equal(page.nodes.get('queue-banner').hidden, true);
  assert.equal(page.nodes.get('bid-button').disabled, false);
});

test('a connected viewer catches up on bids accepted by a different server', async () => {
  const page = await openAuction();
  page.socket.onopen();
  page.changeSnapshot({ currentPrice: '65.00', highestBidderId: 9, secondsLeft: 170 });
  page.changeHistory([{ amount: '65.00', bidderId: 9 }, { amount: '55.00', bidderId: 4 }]);
  const check = [...page.intervals.values()].find(timer => timer.delay === 5000);
  check.callback();
  await new Promise(setImmediate);

  assert.ok(page.fetches.includes('api/auctions/1?view=summary'));
  assert.equal(page.nodes.get('connection').textContent, 'Live');
  assert.equal(page.nodes.get('price').textContent, '$65.00');
  assert.equal(page.nodes.get('leader').textContent, 'Highest bid by user #9.');
  assert.equal(page.nodes.get('countdown').textContent, '2:50');
  assert.deepEqual(page.nodes.get('feed').children.map(row => row.dataset.price), ['65.00', '55.00']);

  page.socket.onmessage({ data: JSON.stringify({
    type: 'BID_PLACED', currentPrice: '65.00', highestBidderId: 9, secondsLeft: 168,
  }) });
  assert.equal(page.nodes.get('feed').children.length, 2);
});

test('confirmed admin removal ends the auction and disconnects its socket', async () => {
  const page = await openAuction({ isAdmin: true });
  assert.equal(page.nodes.get('admin-panel').hidden, false);

  page.nodes.get('remove-button').click();
  page.nodes.get('remove-confirm').click();
  await new Promise(setImmediate);

  assert.equal(page.nodes.get('countdown').textContent, 'Ended');
  assert.equal(page.nodes.get('admin-panel').hidden, true);
  assert.equal(page.socket.closed, true);
});
