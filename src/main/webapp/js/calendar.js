/*
 * The USC game calendar (calendar.html).
 *
 * Loads one month of games from GET api/events?month=YYYY-MM and draws them on a month grid.
 * Clicking a game loads GET api/events/{gameId} and shows its open listings, each linking to
 * the live auction page. Admins also get a form that POSTs a new game to api/events.
 *
 * Times: the server sends UTC ISO strings ("2026-12-06T03:30:00Z"). Everything shown here is
 * converted to USC time (America/Los_Angeles) with Intl, NOT the browser's own time zone, so a
 * 7:30 pm Pacific kickoff reads 7:30 pm and lands on the right day for everyone.
 *
 * Text from the server is always put on the page with textContent, never innerHTML, so a game
 * named "<script>..." shows up as text instead of running (see the web intrusion lecture: XSS).
 */
(function () {
  'use strict';

  var ZONE = 'America/Los_Angeles';
  var MONTH_NAMES = ['January', 'February', 'March', 'April', 'May', 'June', 'July',
                     'August', 'September', 'October', 'November', 'December'];

  var state = {
    year: 0,
    month: 0,          // 1-12
    events: [],
    canCreate: false,
    selectedGameId: null
  };

  var el = {};

  // ------------------------------------------------------------------ time helpers

  var partsFormat = new Intl.DateTimeFormat('en-US', {
    timeZone: ZONE, year: 'numeric', month: '2-digit', day: '2-digit',
    hour: '2-digit', minute: '2-digit', hourCycle: 'h23'
  });

  /** {year, month, day, hour, minute} of an instant, in USC time. */
  function uscParts(date) {
    var parts = {};
    partsFormat.formatToParts(date).forEach(function (p) {
      if (p.type !== 'literal') {
        parts[p.type] = parseInt(p.value, 10);
      }
    });
    return { year: parts.year, month: parts.month, day: parts.day, hour: parts.hour, minute: parts.minute };
  }

  /** "2026-12-05" for the USC calendar day an ISO time falls on. */
  function uscDayKey(iso) {
    var p = uscParts(new Date(iso));
    return p.year + '-' + pad(p.month) + '-' + pad(p.day);
  }

  function pad(n) {
    if (n < 10) {
      return '0' + n;
    }
    return String(n);
  }

  function formatTime(iso) {
    return new Date(iso).toLocaleTimeString('en-US', { timeZone: ZONE, hour: 'numeric', minute: '2-digit' });
  }

  function formatLongDate(iso) {
    return new Date(iso).toLocaleDateString('en-US', {
      timeZone: ZONE, weekday: 'long', month: 'long', day: 'numeric', year: 'numeric'
    });
  }

  function formatShortDateTime(iso) {
    return new Date(iso).toLocaleString('en-US', {
      timeZone: ZONE, month: 'short', day: 'numeric', hour: 'numeric', minute: '2-digit'
    });
  }

  /**
   * Turns what an admin typed into the datetime-local box ("2026-12-05T19:30", meaning USC
   * time) into a real UTC instant, even if their laptop is set to another time zone.
   * Works by guessing, measuring how far off the guess is in Los Angeles, and correcting.
   */
  function uscWallTimeToIso(value) {
    var m = /^(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2})$/.exec(value);
    if (!m) {
      return null;
    }
    var wanted = Date.UTC(+m[1], +m[2] - 1, +m[3], +m[4], +m[5]);
    var guess = wanted;
    for (var i = 0; i < 2; i++) {
      var p = uscParts(new Date(guess));
      var shown = Date.UTC(p.year, p.month - 1, p.day, p.hour, p.minute);
      guess = guess + (wanted - shown);
    }
    return new Date(guess).toISOString();
  }

  function money(value) {
    if (value === null || value === undefined) {
      return '';
    }
    return '$' + value;
  }

  // ------------------------------------------------------------------ talking to the server

  function getJson(url) {
    return fetch(url, { credentials: 'same-origin' }).then(readJson);
  }

  function readJson(res) {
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
  }

  // ------------------------------------------------------------------ month view

  function monthParam() {
    return state.year + '-' + pad(state.month);
  }

  function loadMonth() {
    el.title.textContent = MONTH_NAMES[state.month - 1] + ' ' + state.year;
    setStatus('Loading games…', false);
    updateUrl();
    return getJson('api/events?month=' + monthParam())
      .then(function (body) {
        state.events = body.events || [];
        state.canCreate = body.canCreate === true;
        el.admin.hidden = !state.canCreate;
        renderGrid();
        if (state.events.length === 1) {
          setStatus('1 game this month', false);
        } else {
          setStatus(state.events.length + ' games this month', false);
        }
      })
      .catch(function (err) {
        state.events = [];
        renderGrid();
        setStatus('Could not load the calendar: ' + err.message, true);
      });
  }

  function renderGrid() {
    el.grid.textContent = '';

    // which games fall on which USC day
    var byDay = {};
    state.events.forEach(function (event) {
      var key = uscDayKey(event.gameDate);
      if (!byDay[key]) {
        byDay[key] = [];
      }
      byDay[key].push(event);
    });

    var first = new Date(Date.UTC(state.year, state.month - 1, 1));
    var daysInMonth = new Date(Date.UTC(state.year, state.month, 0)).getUTCDate();
    var leading = first.getUTCDay();                       // 0 = Sunday
    var totalCells = Math.ceil((leading + daysInMonth) / 7) * 7;
    var today = uscParts(new Date());
    var todayKey = today.year + '-' + pad(today.month) + '-' + pad(today.day);
    var now = Date.now();

    for (var i = 0; i < totalCells; i++) {
      var date = new Date(Date.UTC(state.year, state.month - 1, 1 + i - leading));
      var key = date.getUTCFullYear() + '-' + pad(date.getUTCMonth() + 1) + '-' + pad(date.getUTCDate());

      var cell = document.createElement('div');
      cell.className = 'day';
      if (date.getUTCMonth() + 1 !== state.month) {
        cell.className += ' outside';
      }
      if (key === todayKey) {
        cell.className += ' today';
      }

      var number = document.createElement('span');
      number.className = 'day-number';
      number.textContent = String(date.getUTCDate());
      number.setAttribute('data-label', date.toLocaleDateString('en-US', { timeZone: 'UTC', weekday: 'long', month: 'short', day: 'numeric' }));
      cell.appendChild(number);

      var games = byDay[key] || [];
      if (games.length > 0 && date.getUTCMonth() + 1 === state.month) {
        cell.className += ' has-games';
        games.forEach(function (event) {
          cell.appendChild(gameButton(event, now));
        });
      }
      el.grid.appendChild(cell);
    }

    el.emptyMonth.hidden = state.events.length > 0;
  }

  function gameButton(event, now) {
    var button = document.createElement('button');
    button.type = 'button';
    button.className = 'game';
    if (new Date(event.gameDate).getTime() < now) {
      button.className += ' past';
    }
    if (event.gameId === state.selectedGameId) {
      button.className += ' selected';
    }
    button.setAttribute('data-game-id', String(event.gameId));

    var opponent = document.createElement('span');
    opponent.className = 'opponent';
    opponent.textContent = 'vs ' + event.opponent;
    button.appendChild(opponent);

    var meta = document.createElement('span');
    meta.className = 'meta';
    var text = formatTime(event.gameDate) + ' · ';
    if (event.activeListingCount === 0) {
      text += 'no tickets yet';
    } else if (event.activeListingCount === 1) {
      text += '1 listing from ' + money(event.lowestPrice);
    } else {
      text += event.activeListingCount + ' listings from ' + money(event.lowestPrice);
    }
    meta.textContent = text;
    button.appendChild(meta);

    button.addEventListener('click', function () {
      openGame(event.gameId);
    });
    return button;
  }

  function changeMonth(delta) {
    var month = state.month + delta;
    var year = state.year;
    if (month < 1) {
      month = 12;
      year = year - 1;
    } else if (month > 12) {
      month = 1;
      year = year + 1;
    }
    state.year = year;
    state.month = month;
    closeDetail();
    loadMonth();
  }

  function goToThisMonth() {
    var today = uscParts(new Date());
    state.year = today.year;
    state.month = today.month;
    closeDetail();
    loadMonth();
  }

  // ------------------------------------------------------------------ one game

  function openGame(gameId) {
    state.selectedGameId = gameId;
    highlightSelected();
    updateUrl();
    el.detail.hidden = false;
    el.layout.classList.add('with-detail');
    el.opponent.textContent = 'Loading…';
    el.when.textContent = '';
    el.where.textContent = '';
    el.description.textContent = '';
    el.listings.textContent = '';
    el.noListings.hidden = true;

    getJson('api/events/' + gameId)
      .then(renderDetail)
      .catch(function (err) {
        el.opponent.textContent = 'Game not found';
        el.when.textContent = err.message;
      });
  }

  function renderDetail(event) {
    el.opponent.textContent = event.opponent;
    el.when.textContent = formatLongDate(event.gameDate) + ' · ' + formatTime(event.gameDate);
    el.where.textContent = event.location;
    el.description.textContent = event.description || '';

    var listings = event.listings || [];
    el.listingsHeading.textContent = 'Tickets (' + listings.length + ')';
    el.noListings.hidden = listings.length > 0;
    el.listings.textContent = '';
    listings.forEach(function (listing) {
      el.listings.appendChild(listingRow(listing));
    });
  }

  function listingRow(listing) {
    var li = document.createElement('li');
    li.className = 'listing';

    var left = document.createElement('div');
    var seats = document.createElement('span');
    seats.className = 'seats';
    var ticketWord = 'tickets';
    if (listing.quantity === 1) {
      ticketWord = 'ticket';
    }
    seats.textContent = 'Section ' + listing.section + ', Row ' + listing.row + ' · ' + listing.quantity + ' ' + ticketWord;
    left.appendChild(seats);
    var ends = document.createElement('span');
    ends.className = 'ends';
    ends.textContent = 'Auction ends ' + formatShortDateTime(listing.endTime);
    left.appendChild(ends);
    li.appendChild(left);

    var right = document.createElement('div');
    right.className = 'price';
    var label = 'starting price';
    if (listing.hasBids) {
      label = 'current bid';
    }
    right.appendChild(document.createTextNode(money(listing.currentPrice)));
    var small = document.createElement('span');
    small.className = 'ends';
    small.textContent = label;
    right.appendChild(small);
    var link = document.createElement('a');
    link.className = 'view-auction';
    link.href = 'auction.html?listing=' + encodeURIComponent(listing.listingId);
    link.textContent = 'View auction';
    right.appendChild(link);
    li.appendChild(right);
    return li;
  }

  function closeDetail() {
    state.selectedGameId = null;
    el.detail.hidden = true;
    el.layout.classList.remove('with-detail');
    highlightSelected();
    updateUrl();
  }

  function highlightSelected() {
    var buttons = el.grid.querySelectorAll('.game');
    for (var i = 0; i < buttons.length; i++) {
      var id = parseInt(buttons[i].getAttribute('data-game-id'), 10);
      if (id === state.selectedGameId) {
        buttons[i].classList.add('selected');
      } else {
        buttons[i].classList.remove('selected');
      }
    }
  }

  // ------------------------------------------------------------------ admin: add a game

  function submitGame(e) {
    e.preventDefault();
    el.formError.textContent = '';

    var opponent = el.form.opponent.value.trim();
    var location = el.form.location.value.trim();
    var description = el.form.description.value.trim();
    var gameDate = uscWallTimeToIso(el.form.gameDate.value);

    // quick checks for fast feedback; the server checks the same rules again
    if (opponent === '') {
      el.formError.textContent = 'Opponent is required';
      return;
    }
    if (location === '') {
      el.formError.textContent = 'Location is required';
      return;
    }
    if (gameDate === null) {
      el.formError.textContent = 'Game date and time are required';
      return;
    }
    if (new Date(gameDate).getTime() <= Date.now()) {
      el.formError.textContent = 'The game must be in the future';
      return;
    }

    var body = { opponent: opponent, gameDate: gameDate, location: location };
    if (description !== '') {
      body.description = description;
    }

    el.addButton.disabled = true;
    fetch('api/events', {
      method: 'POST',
      credentials: 'same-origin',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(body)
    })
      .then(readJson)
      .then(function (created) {
        el.form.reset();
        var p = uscParts(new Date(created.gameDate));
        state.year = p.year;
        state.month = p.month;
        return loadMonth().then(function () {
          openGame(created.gameId);
          setStatus('Added USC vs ' + created.opponent, false);
        });
      })
      .catch(function (err) {
        el.formError.textContent = err.message;
      })
      .then(function () {
        el.addButton.disabled = false;
      });
  }

  // ------------------------------------------------------------------ create listing

  function submitListing(e) {
      e.preventDefault();

      el.listingError.textContent = '';

      var gameId = state.selectedGameId;

      if (gameId === null) {
          el.listingError.textContent = 'Please select a game';
          return;
      }

      var section = document.getElementById('listing-section').value.trim();
      var seatRow = document.getElementById('listing-row').value.trim();
      var quantity = Number(document.getElementById('listing-quantity').value);
      var startingPrice = document.getElementById('listing-price').value;
      var endTime = uscWallTimeToIso(
          document.getElementById('listing-end').value
      );

      if (section === '' || seatRow === '') {
          el.listingError.textContent = 'Section and seat row are required';
          return;
      }

      if (endTime === null || new Date(endTime).getTime() <= Date.now()) {
          el.listingError.textContent = 'Auction must end in the future';
          return;
      }

      var body = {
          gameId: gameId,
          section: section,
          seatRow: seatRow,
          quantity: quantity,
          startingPrice: startingPrice,
          endTime: endTime
      };

      el.listingButton.disabled = true;

      fetch('api/listings', {
          method: 'POST',
          credentials: 'same-origin',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify(body)
      })
          .then(readJson)
          .then(function (created) {
              if (state.selectedGameId === gameId) {
                  el.listingForm.reset();
              }

              return loadMonth().then(function () {
                  if (state.selectedGameId === gameId) {
                      openGame(gameId);
                  }

                  setStatus('Listing created successfully', false);
              });
          })
          .catch(function (err) {
              el.listingError.textContent = err.message;
          })
          .then(function () {
              el.listingButton.disabled = false;
          });
  }
  
  // ------------------------------------------------------------------ page setup

  function setStatus(message, isError) {
    el.status.textContent = message;
    if (isError) {
      el.status.classList.add('error');
    } else {
      el.status.classList.remove('error');
    }
  }

  /** Keeps ?month= and ?game= in the address bar so a link or refresh comes back here. */
  function updateUrl() {
    var url = '?month=' + monthParam();
    if (state.selectedGameId !== null) {
      url += '&game=' + state.selectedGameId;
    }
    history.replaceState(null, '', url);
  }

  function readStartingPoint() {
    var params = new URLSearchParams(window.location.search);
    var month = /^(\d{4})-(\d{2})$/.exec(params.get('month') || '');
    if (month && +month[2] >= 1 && +month[2] <= 12) {
      state.year = +month[1];
      state.month = +month[2];
    } else {
      var today = uscParts(new Date());
      state.year = today.year;
      state.month = today.month;
    }
    var game = parseInt(params.get('game'), 10);
    if (!isNaN(game)) {
      return game;
    }
    return null;
  }

  document.addEventListener('DOMContentLoaded', function () {
    el.title = document.getElementById('month-title');
    el.status = document.getElementById('status');
    el.layout = document.querySelector('.layout');
    el.grid = document.getElementById('grid');
    el.emptyMonth = document.getElementById('empty-month');
    el.detail = document.getElementById('detail');
    el.opponent = document.getElementById('detail-opponent');
    el.when = document.getElementById('detail-when');
    el.where = document.getElementById('detail-where');
    el.description = document.getElementById('detail-description');
    el.listingsHeading = document.getElementById('listings-heading');
    el.listings = document.getElementById('listings');
    el.noListings = document.getElementById('no-listings');
    el.admin = document.getElementById('admin');
    el.form = document.getElementById('add-game');
    el.formError = document.getElementById('form-error');
    el.addButton = document.getElementById('add-button');
	el.listingForm = document.getElementById('add-listing');
	el.listingError = document.getElementById('listing-error');
	el.listingButton = document.getElementById('listing-button');

    document.getElementById('prev-month').addEventListener('click', function () { changeMonth(-1); });
    document.getElementById('next-month').addEventListener('click', function () { changeMonth(1); });
    document.getElementById('this-month').addEventListener('click', goToThisMonth);
    document.getElementById('close-detail').addEventListener('click', closeDetail);
    el.form.addEventListener('submit', submitGame);
	el.listingForm.addEventListener('submit', submitListing);

    var startGame = readStartingPoint();
    loadMonth().then(function () {
      if (startGame !== null) {
        openGame(startGame);
      }
    });
  });
})();
