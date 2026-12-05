/*
 * The live auction page.
 *
 * WebSocket updates arrive immediately from the server this browser is connected to.
 * The page also checks the shared auction state for updates from other servers.
 *
 * Three things here are less obvious than they look, and each has a comment where it happens:
 *   - the countdown runs off a server-sent "seconds left", not off the browser clock
 *   - bid amounts are sent as strings, so cents are not lost to floating point
 *   - a dropped socket reconnects with a growing delay, and asks for fresh state when it does
 *
 * Vanilla JS, no framework, per the Detailed Design.
 */
(function () {
  'use strict';

  // ---------------------------------------------------------------- setup

  var listingId = Number(new URLSearchParams(window.location.search).get('listing'));
  if (!Number.isInteger(listingId) || listingId <= 0) {
    document.getElementById('title').textContent = 'No auction selected';
    return;
  }

  var el = {
    title: document.getElementById('title'),
    seatDetail: document.getElementById('seat-detail'),
    connection: document.getElementById('connection'),
    price: document.getElementById('price'),
    leader: document.getElementById('leader'),
    countdown: document.getElementById('countdown'),
    extended: document.getElementById('extended-note'),
    form: document.getElementById('bid-form'),
    amount: document.getElementById('amount'),
    button: document.getElementById('bid-button'),
    hint: document.getElementById('bid-hint'),
    error: document.getElementById('bid-error'),
    feed: document.getElementById('feed'),
    feedEmpty: document.getElementById('feed-empty'),
    queue: document.getElementById('queue-banner'),
    queueHeadline: document.getElementById('queue-headline'),
    queueDetail: document.getElementById('queue-detail'),
    ended: document.getElementById('ended-banner'),
    endedDetail: document.getElementById('ended-detail'),
    watchers: document.getElementById('watchers'),
    bidders: document.getElementById('bidders'),
    adminPanel: document.getElementById('admin-panel'),
    removeButton: document.getElementById('remove-button'),
    removeConfirm: document.getElementById('remove-confirm'),
    removeCancel: document.getElementById('remove-cancel'),
    removeError: document.getElementById('remove-error')
  };

  var state = {
    // Seconds remaining, counted down locally and reset by every server message. The server's
    // clock is the only one that decides when an auction ends, so the page never computes the
    // remaining time from the browser clock: a laptop whose clock is ten minutes out would
    // otherwise show a countdown that disagrees with the auction.
    secondsLeft: 0,
    endedLocally: false,
    admitted: false,
    bidBlockReason: null,
    minimumBid: null,
    currentPrice: null,
    hasBid: false,
    // Distinct bidder ids seen on this page, plus the count the server reported at load, so
    // "N bidders" matches the server's COUNT(DISTINCT bidder_id).
    bidderIds: new Set(),
    bidderCount: 0,
    antiSnipeSeconds: 180,
    heartbeatSeconds: 20,
    socket: null,
    connected: false,
    reconnectAttempts: 0,
    reconnectTimer: null,
    refreshTimer: null,
    refreshing: false,
    seatVersion: 0,
    tickTimer: null,
    heartbeatTimer: null
  };

  var FEED_LIMIT = 40;
  var SUMMARY_INTERVAL_MS = 5000;

  // ---------------------------------------------------------------- first paint over HTTP

  function fetchAuction(summaryOnly) {
    var url = 'api/auctions/' + listingId + (summaryOnly ? '?view=summary' : '');
    return fetch(url, { credentials: 'same-origin', cache: 'no-store' });
  }

  fetchAuction()
    .then(function (res) {
      if (!res.ok) { throw new Error('Could not load auction ' + listingId); }
      return res.json();
    })
    .then(function (data) {
      state.antiSnipeSeconds = data.antiSnipeSeconds || state.antiSnipeSeconds;
      state.heartbeatSeconds = data.heartbeatSeconds || state.heartbeatSeconds;
      el.title.textContent = 'Section ' + data.section + ', row ' + data.row + ' - '
        + data.quantity + (data.quantity === 1 ? ' ticket' : ' tickets');
      el.seatDetail.textContent = 'Starting price $' + data.startingPrice
        + '. Up to ' + data.maxBidders + ' bidders at a time.';

      setPrice(data.currentPrice, data.highestBidderId, data.isHighestBidder);
      setSecondsLeft(data.secondsLeft);
      setWatchers(data.watchers);
      state.bidderCount = data.bidderCount || 0;
      setBidders(state.bidderCount);

      if (data.status !== 'ACTIVE' || !data.active) {
        showEnded('This auction has already ended.');
      } else if (data.quantity > 1) {
        state.bidBlockReason = 'This listing contains multiple tickets and cannot accept bids.';
        lockBidding(state.bidBlockReason);
      } else if (data.isSeller) {
        // The server rejects a seller bidding on their own listing. Saying so up front is
        // kinder than letting them type an amount and be refused.
        state.bidBlockReason = 'This is your listing. Sellers cannot bid on their own tickets.';
        lockBidding(state.bidBlockReason);
      } else if (data.verified === false) {
        state.bidBlockReason = 'Verify your USC email before bidding.';
        lockBidding(state.bidBlockReason);
      } else if (typeof data.admitted === 'boolean') {
        setSeat(data.admitted, data.queuePosition, data.queueLength);
      } else {
        state.bidBlockReason = 'Log in to place a bid.';
        lockBidding(state.bidBlockReason);
      }

      if (data.isAdmin && data.status === 'ACTIVE' && data.active) {
        el.adminPanel.hidden = false;
      }

      loadHistory();
      if (!state.endedLocally) {
        connect();
        startStatusChecks();
      }
    })
    .catch(function (err) {
      el.title.textContent = 'Could not load this auction';
      el.seatDetail.textContent = 'Refresh the page to try again.';
      console.error(err);
    });

  /** Add recent bids, including any missed while watching on another server. */
  function loadHistory() {
    fetch('api/bids?listingId=' + listingId, { credentials: 'same-origin', cache: 'no-store' })
      .then(function (res) { return res.ok ? res.json() : { bids: [] }; })
      .then(function (data) {
        (data.bids || []).forEach(function (bid) {
          addFeedRow(bid.amount, bid.bidderId, bid.createdAt, false);
          state.bidderIds.add(bid.bidderId);
        });
        state.bidderCount = Math.max(state.bidderCount, data.bidderCount || 0);
        setBidders(Math.max(state.bidderIds.size, state.bidderCount));
      })
      .catch(function () { /* The feed is a nicety; the price and clock matter more. */ });
  }

  // ---------------------------------------------------------------- the socket

  function connect() {
    if (state.endedLocally) { return; }
    var scheme = window.location.protocol === 'https:' ? 'wss://' : 'ws://';
    var base = window.location.pathname.replace(/\/[^/]*$/, '');
    var socket = new WebSocket(scheme + window.location.host + base + '/ws/auctions/' + listingId);
    state.socket = socket;

    socket.onopen = function () {
      if (state.socket !== socket) { return; }
      state.connected = true;
      state.reconnectAttempts = 0;
      setConnection('live', 'Live');
      startHeartbeat();
    };

    socket.onmessage = function (event) {
      if (state.socket !== socket) { return; }
      var message;
      try {
        message = JSON.parse(event.data);
      } catch (e) {
        return;
      }
      handle(message);
    };

    socket.onclose = function () {
      if (state.socket !== socket) { return; }
      state.socket = null;
      state.connected = false;
      stopHeartbeat();
      if (state.endedLocally) {
        // The server closes the room when the auction ends. That is not a dropped
        // connection, so do not reconnect: there is nothing left to watch.
        setConnection('offline', 'Auction ended');
        return;
      }
      setConnection('offline', 'Reconnecting...');
      refreshAuction();
      scheduleReconnect();
    };

    socket.onerror = function () {
      if (state.socket === socket) { setConnection('offline', 'Reconnecting...'); }
    };
  }

  /**
   * Reconnects with a delay that grows (1s, 2s, 4s ... up to 15s). A flat retry would mean
   * every browser watching a restarted server hammering it at the same instant.
   */
  function scheduleReconnect() {
    var delay = Math.min(15000, 1000 * Math.pow(2, state.reconnectAttempts));
    state.reconnectAttempts += 1;
    state.reconnectTimer = window.setTimeout(function () {
      state.reconnectTimer = null;
      connect();
    }, delay);
  }

  function startStatusChecks() {
    var lastFullCheck = Date.now();
    state.refreshTimer = window.setInterval(function () {
      if (document.hidden) { return; }
      var now = Date.now();
      var needsSeatCheck = !state.connected || (!state.bidBlockReason && !state.admitted);
      var full = needsSeatCheck && now - lastFullCheck >= state.heartbeatSeconds * 1000;
      if (full) {
        lastFullCheck = now;
      }
      refreshAuction(!full);
    }, SUMMARY_INTERVAL_MS);
  }

  async function refreshAuction(summaryOnly) {
    if (state.endedLocally || state.refreshing) { return; }
    state.refreshing = true;
    var seatVersion = state.seatVersion;
    try {
      var response = await fetchAuction(summaryOnly);
      if (state.endedLocally || !state.refreshTimer) { return; }
      if (response.status === 404) {
        showEnded('This auction is no longer available.');
        return;
      }
      if (!response.ok) { return; }
      var data = await response.json();
      if (state.endedLocally || !state.refreshTimer) { return; }
      var priorPrice = state.currentPrice;
      var hadBid = state.hasBid;
      if (setPrice(data.currentPrice, data.highestBidderId, data.isHighestBidder)) {
        setSecondsLeft(data.secondsLeft);
        if (state.hasBid && (!hadBid || state.currentPrice > priorPrice)) {
          loadHistory();
        }
      }
      if (data.status !== 'ACTIVE' || !data.active) {
        showEnded(data.status === 'CANCELLED' ? 'An admin removed this listing.' : 'This auction has ended.');
        return;
      }
      if (seatVersion === state.seatVersion && typeof data.admitted === 'boolean'
          && (!state.admitted || !data.admitted)) {
        setSeat(data.admitted, data.queuePosition, data.queueLength);
      }
    } catch (error) {
      // The connection can still be down. A later status check will retry.
    } finally {
      state.refreshing = false;
    }
  }

  function send(payload) {
    if (state.socket && state.socket.readyState === WebSocket.OPEN) {
      state.socket.send(JSON.stringify(payload));
      return true;
    }
    return false;
  }

  /** Tells the server this browser is still here, so the bidding seat is not swept. */
  function startHeartbeat() {
    stopHeartbeat();
    if (state.bidBlockReason || state.endedLocally) { return; }
    state.heartbeatTimer = window.setInterval(function () {
      send({ action: 'heartbeat' });
    }, state.heartbeatSeconds * 1000);
  }

  function stopHeartbeat() {
    if (state.heartbeatTimer) {
      window.clearInterval(state.heartbeatTimer);
      state.heartbeatTimer = null;
    }
  }

  // ---------------------------------------------------------------- messages in

  function handle(message) {
    switch (message.type) {
      case 'STATE':
        if (setPrice(message.currentPrice, message.highestBidderId)) {
          setSecondsLeft(message.secondsLeft);
        }
        setWatchers(message.watchers);
        if (typeof message.admitted === 'boolean') {
          state.seatVersion += 1;
          setSeat(message.admitted, message.queuePosition, message.queueLength);
        }
        break;

      case 'BID_PLACED':
        if (!setPrice(message.currentPrice, message.highestBidderId)) { break; }
        setSecondsLeft(message.secondsLeft);
        addFeedRow(message.currentPrice, message.highestBidderId, null, true);
        countBidder(message.highestBidderId);
        clearError();
        el.button.disabled = !state.admitted;
        // A late bid pushed the end time out. Saying so explains a countdown that just jumped
        // up, which otherwise looks like a bug.
        el.extended.hidden = !message.extended;
        break;

      case 'BID_REJECTED':
        showError(message.message || 'That bid was not accepted.');
        el.button.disabled = !state.admitted;
        break;

      case 'QUEUE_UPDATE':
        state.seatVersion += 1;
        setSeat(message.admitted, message.queuePosition, message.queueLength);
        if (message.message) { el.queueDetail.textContent = message.message; }
        break;

      case 'AUCTION_ENDED':
        showEnded(message.message || 'This auction has ended.');
        break;

      case 'WATCHERS':
        setWatchers(message.watchers);
        break;

      default:
        break;
    }
  }

  // ---------------------------------------------------------------- placing a bid

  el.form.addEventListener('submit', function (event) {
    event.preventDefault();
    if (state.endedLocally || !state.admitted) { return; }
    clearError();

    var text = el.amount.value.trim();
    if (!/^[0-9]+(\.[0-9]{1,2})?$/.test(text)) {
      showError('Enter an amount like 55.50.');
      return;
    }
    if (state.minimumBid && Number(text) < Number(state.minimumBid)) {
      // Checked here only to save a round trip. The server checks it again against the locked
      // row, which is the check that actually decides the bid.
      showError('The minimum bid is $' + state.minimumBid + '.');
      return;
    }

    // The amount travels as a string. A JSON number goes through a double, where 55.50 becomes
    // 55.499999999999996 and the cent is gone before the server sees it.
    el.button.disabled = true;
    if (!send({ action: 'bid', amount: text })) {
      postBid(text);
    }
  });

  /** Fallback for a browser whose WebSocket is blocked or still reconnecting. */
  function postBid(amount) {
    fetch('api/bids', {
      method: 'POST',
      credentials: 'same-origin',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ listingId: listingId, amount: amount })
    })
      .then(function (res) {
        return res.json().then(function (body) { return { ok: res.ok, body: body }; });
      })
      .then(function (result) {
        if (!result.ok) {
          showError(result.body.error || 'That bid was not accepted.');
          return;
        }
        if (setPrice(result.body.currentPrice, null, true)) {
          setSecondsLeft(result.body.secondsLeft);
          el.extended.hidden = !result.body.extended;
        }
      })
      .catch(function () { showError('We could not reach the server. Try again.'); })
      .then(function () {
        // Whatever happened, the button has to come back, or one failed bid locks the user out
        // of bidding for the rest of the auction.
        el.button.disabled = !state.admitted;
      });
  }

  // ---------------------------------------------------------------- the countdown

  /**
   * Resets the countdown from a server-sent figure and keeps it ticking.
   *
   * The tick only subtracts a second from a number the server gave us, so a browser with a
   * wrong clock still shows the right time left, and every message from the server pulls the
   * page back into step.
   */
  function setSecondsLeft(seconds) {
    if (typeof seconds !== 'number') { return; }
    state.secondsLeft = Math.max(0, Math.floor(seconds));
    renderCountdown();
    if (!state.tickTimer) {
      state.tickTimer = window.setInterval(tick, 1000);
    }
  }

  function tick() {
    if (state.secondsLeft > 0) {
      state.secondsLeft -= 1;
    }
    renderCountdown();
    // Reaching zero does not end the auction: the server closes it and says so. The page shows
    // "ending..." until that message arrives, because a last-second bid may have extended it.
  }

  function renderCountdown() {
    var seconds = state.secondsLeft;
    if (seconds <= 0) {
      el.countdown.textContent = state.endedLocally ? 'Ended' : 'Ending...';
      el.countdown.dataset.state = 'ended';
      return;
    }
    var hours = Math.floor(seconds / 3600);
    var minutes = Math.floor((seconds % 3600) / 60);
    var secs = seconds % 60;
    el.countdown.textContent = hours > 0
      ? hours + ':' + pad(minutes) + ':' + pad(secs)
      : minutes + ':' + pad(secs);
    el.countdown.dataset.state = seconds <= state.antiSnipeSeconds ? 'soon' : 'normal';
  }

  function pad(value) { return value < 10 ? '0' + value : String(value); }

  // ---------------------------------------------------------------- rendering

  function setPrice(amount, leaderId, isMine) {
    if (state.endedLocally || amount === null || amount === undefined) { return false; }
    var price = Number(amount);
    var hasBid = !!(leaderId || isMine);
    // Accepted prices only rise. The first bid can match the starting price.
    if (state.currentPrice !== null
        && (price < state.currentPrice || (price === state.currentPrice && state.hasBid && !hasBid))) {
      return false;
    }
    state.currentPrice = price;
    state.hasBid = hasBid;
    el.price.textContent = '$' + amount;
    state.minimumBid = hasBid ? nextCent(amount) : price.toFixed(2);
    el.hint.textContent = state.bidBlockReason || 'Next bid must be at least $' + state.minimumBid + '.';
    if (isMine) {
      el.leader.textContent = 'You are the highest bidder.';
    } else if (leaderId) {
      el.leader.textContent = 'Highest bid by user #' + leaderId + '.';
    } else {
      el.leader.textContent = 'No bids yet.';
    }
    return true;
  }

  /** "55.50" becomes "55.51". Done on strings so no cent is lost to floating point. */
  function nextCent(amount) {
    var cents = Math.round(Number(amount) * 100) + 1;
    return (cents / 100).toFixed(2);
  }

  function setSeat(admitted, position, queueLength) {
    if (state.endedLocally) { return; }
    if (state.bidBlockReason) {
      el.queue.hidden = true;
      lockBidding(state.bidBlockReason);
      return;
    }
    state.admitted = !!admitted;

    if (state.admitted) {
      el.queue.hidden = true;
      el.amount.disabled = false;
      el.button.disabled = false;
      el.button.textContent = 'Place bid';
      return;
    }

    el.queue.hidden = false;
    if (position > 0) {
      el.queueHeadline.textContent = 'This auction is full.';
      el.queueDetail.textContent = 'You are number ' + position + ' of ' + queueLength
        + ' waiting. You can bid as soon as a spot opens up.';
    } else {
      el.queueHeadline.textContent = 'Waiting for a bidding seat.';
      el.queueDetail.textContent = 'You can watch the auction while waiting for a seat.';
    }
    lockBidding(null);
  }

  /** Turns the bid form off, optionally explaining why. */
  function lockBidding(reason) {
    state.admitted = false;
    el.amount.disabled = true;
    el.button.disabled = true;
    if (reason) { el.hint.textContent = reason; }
  }

  function showEnded(message) {
    state.endedLocally = true;
    el.adminPanel.hidden = true;
    state.secondsLeft = 0;
    renderCountdown();
    el.ended.hidden = false;
    el.endedDetail.textContent = message;
    el.queue.hidden = true;
    lockBidding(null);
    el.button.textContent = 'Auction closed';
    if (state.tickTimer) {
      window.clearInterval(state.tickTimer);
      state.tickTimer = null;
    }
    disconnect();
    setConnection('offline', 'Auction ended');
  }

  function disconnect() {
    stopHeartbeat();
    if (state.reconnectTimer !== null) {
      window.clearTimeout(state.reconnectTimer);
      state.reconnectTimer = null;
    }
    if (state.refreshTimer !== null) {
      window.clearInterval(state.refreshTimer);
      state.refreshTimer = null;
    }
    var socket = state.socket;
    state.socket = null;
    state.connected = false;
    if (socket) { socket.close(); }
  }

  function addFeedRow(amount, bidderId, isoTime, fresh) {
    var price = Number(amount);
    var rows = Array.from(el.feed.children);
    if (rows.some(function (row) { return Number(row.dataset.price) === price; })) { return; }
    el.feedEmpty.hidden = true;
    var row = document.createElement('li');
    row.dataset.price = amount;
    if (fresh) { row.className = 'fresh'; }

    var who = document.createElement('span');
    who.textContent = bidderId ? 'User #' + bidderId : 'A bidder';

    var value = document.createElement('span');
    value.className = 'amount';
    value.textContent = '$' + amount;

    var when = document.createElement('span');
    when.className = 'muted';
    when.textContent = formatTime(isoTime);

    row.appendChild(who);
    row.appendChild(when);
    row.appendChild(value);
    // Bid amounts increase strictly, so sorting by price keeps delayed updates in order.
    var next = rows.find(function (item) { return Number(item.dataset.price) < price; });
    el.feed.insertBefore(row, next || null);

    // A busy auction would otherwise grow the list without limit.
    while (el.feed.children.length > FEED_LIMIT) {
      el.feed.removeChild(el.feed.lastChild);
    }
  }

  function formatTime(isoTime) {
    var date = isoTime ? new Date(isoTime) : new Date();
    return date.toLocaleTimeString([], { hour: 'numeric', minute: '2-digit' });
  }

  function setWatchers(count) {
    if (typeof count !== 'number') { return; }
    el.watchers.textContent = count + ' watching';
  }

  function setBidders(count) {
    el.bidders.textContent = count + (count === 1 ? ' bidder' : ' bidders');
  }

  /**
   * Counts distinct bidders the way the server does. Keeping the ids seen, rather than adding
   * one per bid, means a bidding war between two people does not read as "14 bidders".
   */
  function countBidder(bidderId) {
    if (bidderId) { state.bidderIds.add(bidderId); }
    setBidders(Math.max(state.bidderIds.size, state.bidderCount));
  }

  function setConnection(stateName, label) {
    el.connection.dataset.state = stateName;
    el.connection.textContent = label;
  }

  function showError(message) {
    el.error.hidden = false;
    el.error.textContent = message;
  }

  function clearError() {
    el.error.hidden = true;
    el.error.textContent = '';
  }

  // ---------------------------------------------------------------- admin: remove listing

  function showRemoveConfirm(asking) {
    el.removeButton.hidden = asking;
    el.removeConfirm.hidden = !asking;
    el.removeCancel.hidden = !asking;
  }

  el.removeButton.addEventListener('click', function () {
    el.removeError.hidden = true;
    showRemoveConfirm(true);
  });

  el.removeCancel.addEventListener('click', function () {
    showRemoveConfirm(false);
  });

  el.removeConfirm.addEventListener('click', function () {
    el.removeConfirm.disabled = true;
    fetch('api/listings/' + listingId, { method: 'DELETE', credentials: 'same-origin' })
      .then(function (res) {
        return res.json().catch(function () { return {}; }).then(function (body) {
          return { ok: res.ok, body: body };
        });
      })
      .then(function (result) {
        if (result.ok) {
          showEnded('You removed this listing. The seller and affected participants were notified.');
        } else {
          var message = 'Could not remove this listing.';
          if (result.body && result.body.error) {
            message = result.body.error;
          }
          el.removeError.textContent = message;
          el.removeError.hidden = false;
          showRemoveConfirm(false);
        }
      })
      .catch(function () {
        el.removeError.textContent = 'We could not reach the server. Try again.';
        el.removeError.hidden = false;
        showRemoveConfirm(false);
      })
      .then(function () {
        el.removeConfirm.disabled = false;
      });
  });

  // Close this tab's socket. The account keeps its seat while another tab sends heartbeats.
  window.addEventListener('pagehide', disconnect);
  document.addEventListener('visibilitychange', function () {
    if (!document.hidden && state.refreshTimer !== null) { refreshAuction(); }
  });
  window.addEventListener('pageshow', function (event) {
    if (event.persisted && !state.endedLocally) {
      connect();
      startStatusChecks();
      refreshAuction();
    }
  });
})();
