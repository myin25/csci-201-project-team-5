/*
 * The marketplace page (marketplace.html).
 *
 * - Fills the Game dropdown from GET api/events (every upcoming game).
 * - Searches with GET api/listings using whatever filters are set, and draws one card per
 *   open auction, ending soonest first. Each card counts down every second and links to the
 *   live auction page.
 * - Keeps the filters in the address bar (marketplace.html?gameId=3&maxPrice=100), so a search
 *   can be shared and the calendar can link straight to one game's tickets.
 *
 * Text from the server is always set with textContent, never innerHTML, so it can't run as a
 * script (XSS). Times are shown in USC time (America/Los_Angeles), like the rest of the site.
 */
(function () {
  'use strict';

  var ZONE = 'America/Los_Angeles';
  var FILTERS = ['q', 'gameId', 'minPrice', 'maxPrice', 'endsWithinMinutes'];

  var el = {};
  var cards = [];          // [{endTime, clock}] for the once-a-second countdown
  var timer = null;
  var latestSearch = 0;

  // ------------------------------------------------------------------ helpers

  function getJson(url, method = 'GET') {
    return fetch(url, { method: method, credentials: 'same-origin' }).then(function (res) {
      return res.json().catch(function () { return {}; }).then(function (body) {
        if (!res.ok) {
          var message = 'Something went wrong (' + res.status + ')';
          if (body && body.error) {
            message = body.error;
          }
          throw new Error(message);
        }
        return body;
      });
    });
  }

  function pad(n) {
    if (n < 10) {
      return '0' + n;
    }
    return String(n);
  }

  function money(value) {
    return '$' + Number(value).toFixed(2);
  }

  function gameLine(iso, location) {
    var date = new Date(iso).toLocaleDateString('en-US', {
      timeZone: ZONE, weekday: 'short', month: 'short', day: 'numeric'
    });
    var time = new Date(iso).toLocaleTimeString('en-US', {
      timeZone: ZONE, hour: 'numeric', minute: '2-digit'
    });
    var text = date + ' · ' + time;
    if (location) {
      text += ' · ' + location;
    }
    return text;
  }

  function timeLeftText(endTime) {
    var seconds = Math.floor((endTime - Date.now()) / 1000);
    if (seconds <= 0) {
      return 'Ended';
    }
    var hours = Math.floor(seconds / 3600);
    var minutes = Math.floor((seconds % 3600) / 60);
    var secs = seconds % 60;
    if (hours >= 48) {
      return Math.floor(hours / 24) + ' days';
    }
    if (hours > 0) {
      return hours + ':' + pad(minutes) + ':' + pad(secs);
    }
    return pad(minutes) + ':' + pad(secs);
  }

  // ------------------------------------------------------------------ filters <-> address bar

  /** The filters currently in the form, as {name: value}, leaving out empty ones. */
  function readForm() {
    var values = {
      q: el.keyword.value.trim(),
      gameId: el.game.value,
      minPrice: el.minPrice.value.trim().replace('$', ''),
      maxPrice: el.maxPrice.value.trim().replace('$', ''),
      endsWithinMinutes: el.timeLeft.value
    };
    var filters = {};
    FILTERS.forEach(function (name) {
      if (values[name]) {
        filters[name] = values[name];
      }
    });
    return filters;
  }

  function fillForm(params) {
    el.keyword.value = params.get('q') || '';
    el.game.value = params.get('gameId') || '';
    el.minPrice.value = params.get('minPrice') || '';
    el.maxPrice.value = params.get('maxPrice') || '';
    el.timeLeft.value = params.get('endsWithinMinutes') || '';
  }

  function toQuery(filters) {
    var params = new URLSearchParams();
    FILTERS.forEach(function (name) {
      if (filters[name]) {
        params.set(name, filters[name]);
      }
    });
    return params.toString();
  }

  // ------------------------------------------------------------------ search

  function search() {
    var searchId = ++latestSearch;
    var filters = readForm();

    // Catch the obvious mistake before asking the server (the server checks it too)
    if (filters.minPrice && filters.maxPrice && Number(filters.minPrice) > Number(filters.maxPrice)) {
      drawCards([]);
      showStatus('Minimum price can\'t be more than the maximum price.', true);
      return;
    }

    var query = toQuery(filters);
    var address = 'marketplace.html';
    if (query) {
      address += '?' + query;
    }
    window.history.replaceState(null, '', address);

    showStatus('', false);
    el.count.textContent = 'Searching...';
    var url = 'api/listings';
    if (query) {
      url += '?' + query;
    }
    getJson(url).then(function (body) {
      if (searchId !== latestSearch) { return; }
      drawCards(body.listings || []);
    }).catch(function (err) {
      if (searchId !== latestSearch) { return; }
      drawCards([]);
      el.count.textContent = 'No results';
      showStatus(err.message, true);
    });
  }

  function showStatus(message, isError) {
    el.status.textContent = message;
    if (isError) {
      el.status.className = 'status error';
    } else {
      el.status.className = 'status';
    }
  }

  function drawCards(listings) {
    el.cards.textContent = '';
    cards = [];
    if (listings.length === 1) {
      el.count.textContent = '1 active auction';
    } else {
      el.count.textContent = listings.length + ' active auctions';
    }
    if (listings.length === 0) {
      showStatus('No auctions match these filters. Try clearing some.', false);
    }
    listings.forEach(function (listing) {
      el.cards.appendChild(card(listing));
    });
    tick();
  }

  function card(listing) {
    var box = document.createElement('article');
    box.className = 'listing';

    var head = document.createElement('div');
    head.className = 'listing-head';
    var title = document.createElement('h3');
    title.textContent = 'USC vs ' + listing.opponent;
    head.appendChild(title);
    box.appendChild(head);

    var body = document.createElement('div');
    body.className = 'listing-body';

    var game = document.createElement('span');
    game.className = 'game-line';
    game.textContent = gameLine(listing.gameDate, listing.location);
    body.appendChild(game);

    var seats = document.createElement('span');
    seats.className = 'seats';
    seats.textContent = 'Section ' + listing.section + ' · Row ' + listing.row;
    body.appendChild(seats);

    var count = document.createElement('span');
    count.className = 'muted small';
    var ticketWord = 'tickets';
    if (listing.quantity === 1) {
      ticketWord = 'ticket';
    }
    count.textContent = listing.quantity + ' ' + ticketWord;
    body.appendChild(count);

    var row = document.createElement('div');
    row.className = 'bid-row';
    var priceBox = document.createElement('div');
    var label = document.createElement('span');
    label.className = 'bid-label';
    if (listing.hasBids) {
      label.textContent = 'CURRENT BID';
    } else {
      label.textContent = 'STARTING PRICE';
    }
    var price = document.createElement('span');
    price.className = 'bid-price';
    price.textContent = money(listing.currentPrice);
    priceBox.appendChild(label);
    priceBox.appendChild(price);
    var clock = document.createElement('span');
    clock.className = 'bid-clock';
    row.appendChild(priceBox);
    row.appendChild(clock);
    body.appendChild(row);

    var link = document.createElement('a');
    link.className = 'btn btn-primary btn-block';
    link.href = 'auction.html?listing=' + listing.listingId;
    link.textContent = 'View auction';
    body.appendChild(link);

    box.appendChild(body);
    cards.push({ endTime: new Date(listing.endTime).getTime(), clock: clock });
    return box;
  }

  function tick() {
    cards.forEach(function (c) {
      var text = timeLeftText(c.endTime);
      c.clock.textContent = text;
      if (text === 'Ended') {
        c.clock.className = 'bid-clock ended';
      }
    });
  }

  // ------------------------------------------------------------------ games dropdown + nav

  function loadGames() {
    return getJson('api/events').then(function (body) {
      (body.events || []).forEach(function (event) {
        var option = document.createElement('option');
        option.value = String(event.gameId);
        var date = new Date(event.gameDate).toLocaleDateString('en-US', {
          timeZone: ZONE, month: 'short', day: 'numeric'
        });
        option.textContent = 'USC vs ' + event.opponent + ' (' + date + ')';
        el.game.appendChild(option);
      });
    }).catch(function () {
      // The search still works without the dropdown
    });
  }

  function loadUser() {
    getJson('api/login').then(function (user) {
      if (user && user.loggedIn) {
        var name = user.firstName;
        if (!name) {
          name = user.username;
        }
        el.greeting.textContent = 'Hi, ' + name;
        el.navGuest.hidden = true;
        el.navUser.hidden = false;
        el.guestNote.hidden = true;
      }
    }).catch(function () {
      // Not signed in: keep Sign in / Create account and the guest note
    });
  }

  // ------------------------------------------------------------------ start

  function start() {
    el.form = document.getElementById('filters');
    el.keyword = document.getElementById('keyword');
    el.game = document.getElementById('game');
    el.minPrice = document.getElementById('min-price');
    el.maxPrice = document.getElementById('max-price');
    el.timeLeft = document.getElementById('time-left');
    el.count = document.getElementById('result-count');
    el.status = document.getElementById('status');
    el.cards = document.getElementById('cards');
    el.guestNote = document.getElementById('guest-note');
    el.navGuest = document.getElementById('nav-guest');
    el.navUser = document.getElementById('nav-user');
    el.greeting = document.getElementById('nav-greeting');

    el.form.addEventListener('submit', function (event) {
      event.preventDefault();
      search();
    });
    el.game.addEventListener('change', search);
    el.timeLeft.addEventListener('change', search);
    document.getElementById('clear').addEventListener('click', function () {
      fillForm(new URLSearchParams(''));
      search();
    });
    var logout = document.getElementById('logout');
    var logoutError = document.getElementById('logout-error');
    logout.addEventListener('click', async function () {
      logout.disabled = true;
      logoutError.textContent = '';
      try {
        var response = await getJson('api/logout', 'POST');
        if (response?.message !== 'Logged out') {
          throw new Error('Logout was not confirmed');
        }
        window.location.reload();
      } catch (error) {
        logoutError.textContent = 'Could not log out. Please try again.';
        logout.disabled = false;
      }
    });

    loadUser();
    // Fill the dropdown first, so a ?gameId= in the address bar can be selected in it
    loadGames().then(function () {
      fillForm(new URLSearchParams(window.location.search));
      search();
    });
    timer = setInterval(tick, 1000);
  }

  start();
}());
