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
  let socket;
  class WebSocket {
    static OPEN = 1;
    readyState = WebSocket.OPEN;
    sent = [];
    constructor() { socket = this; }
    send(message) { this.sent.push(JSON.parse(message)); }
    close() { this.closed = true; }
  }
  runInNewContext(readFileSync(join(__dirname, '../../main/webapp/js/auction.js'), 'utf8'), {
    URLSearchParams,
    WebSocket,
    navigator: { sendBeacon: url => beacons.push(url) },
    document: {
      getElementById(id) {
        if (!nodes.has(id)) {
          nodes.set(id, { dataset: {}, addEventListener(name, handler) { this[name] = handler; } });
        }
        return nodes.get(id);
      },
    },
    window: {
      location: { search: '?listing=1', protocol: 'http:', host: 'localhost', pathname: '/auction.html' },
      setInterval() { return 1; },
      addEventListener(name, handler) { events.set(name, handler); },
    },
    async fetch(url) {
      fetches.push(url);
      return { ok: true, async json() {
        return url.startsWith('api/auctions/')
          ? { currentPrice: '50.00', startingPrice: '50.00', minimumBid: '50.00',
              secondsLeft: 60, status: 'ACTIVE', active: true, admitted: true, ...viewer }
          : { bids: [] };
      } };
    },
    console,
  });
  await new Promise(setImmediate);
  return { nodes, fetches, socket, events, beacons };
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
