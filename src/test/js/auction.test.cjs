// Run with node src/test/js/auction.test.cjs
const { test } = require('node:test');
const assert = require('node:assert/strict');
const { readFileSync } = require('node:fs');
const { runInNewContext } = require('node:vm');
const { join } = require('node:path');

test('the browser submits the first bid at the starting price after a socket snapshot', async () => {
  const nodes = new Map();
  const fetches = [];
  let socket;
  class WebSocket {
    static OPEN = 1;
    readyState = WebSocket.OPEN;
    sent = [];
    constructor() { socket = this; }
    send(message) { this.sent.push(JSON.parse(message)); }
  }
  runInNewContext(readFileSync(join(__dirname, '../../main/webapp/js/auction.js'), 'utf8'), {
    URLSearchParams,
    WebSocket,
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
      addEventListener() {},
    },
    async fetch(url) {
      fetches.push(url);
      return { ok: true, async json() {
        return url.startsWith('api/auctions/')
          ? { currentPrice: '50.00', startingPrice: '50.00', minimumBid: '50.00',
              secondsLeft: 60, status: 'ACTIVE', active: true, admitted: true }
          : { bids: [] };
      } };
    },
    console,
  });
  await new Promise(setImmediate);
  assert.equal(nodes.get('bid-hint').textContent, 'Next bid must be at least $50.00.');
  socket.onmessage({ data: JSON.stringify({
    type: 'STATE', currentPrice: '50.00', secondsLeft: 60, admitted: true,
  }) });
  nodes.get('amount').value = '50.00';
  nodes.get('bid-form').submit({ preventDefault() {} });

  assert.deepEqual(socket.sent, [{ action: 'bid', amount: '50.00' }]);
  assert.deepEqual(fetches, ['api/auctions/1', 'api/bids?listingId=1']);
});
