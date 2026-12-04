/*
 * The home page (index.html).
 *
 * - "Upcoming games": a small month calendar from GET api/events?month=YYYY-MM. Days with a game
 *   are highlighted and link to that game on the full calendar (calendar.html?month=..&game=..).
 * - "Ending soon": the open auction that ends soonest. GET api/events lists every upcoming game;
 *   for the games that have open listings, GET api/events/{gameId} gives their listings, and the
 *   one with the earliest end time is shown with a live countdown.
 * - Nav bar: GET api/login says whether someone is signed in. Guests see Sign in / Create
 *   account; signed-in users see their name and Log out (POST api/logout).
 *
 * Times are shown in USC time (America/Los_Angeles), like the calendar page. Text from the server
 * is always set with textContent, never innerHTML, so it can't run as a script (XSS).
 */
(function () {
  'use strict';

  var ZONE = 'America/Los_Angeles';
  var MONTH_NAMES = ['JANUARY', 'FEBRUARY', 'MARCH', 'APRIL', 'MAY', 'JUNE', 'JULY',
                     'AUGUST', 'SEPTEMBER', 'OCTOBER', 'NOVEMBER', 'DECEMBER'];
  var MAX_GAMES_TO_CHECK = 10;   // how many upcoming games to look through for "Ending soon"

  var state = { year: 0, month: 0, endTime: null, timer: null };
  var el = {};

  // ------------------------------------------------------------------ helpers

  var partsFormat = new Intl.DateTimeFormat('en-US', {
    timeZone: ZONE, year: 'numeric', month: '2-digit', day: '2-digit'
  });

  /** {year, month, day} of an instant, in USC time. */
  function uscParts(date) {
    var parts = {};
    partsFormat.formatToParts(date).forEach(function (p) {
      if (p.type !== 'literal') {
        parts[p.type] = parseInt(p.value, 10);
      }
    });
    return { year: parts.year, month: parts.month, day: parts.day };
  }

  function pad(n) {
    if (n < 10) {
      return '0' + n;
    }
    return String(n);
  }

  function money(value) {
    if (value === null || value === undefined) {
      return '';
    }
    return '$' + Number(value).toFixed(2);
  }

  function getJson(url) {
    return fetch(url, { credentials: 'same-origin' }).then(function (res) {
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

  // ------------------------------------------------------------------ nav bar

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
      }
    }).catch(function () {
      // No login endpoint or no session: keep showing Sign in / Create account.
    });
  }

  function logOut() {
    fetch('api/logout', { method: 'POST', credentials: 'same-origin' }).then(function () {
      window.location.reload();
    });
  }

  // ------------------------------------------------------------------ upcoming games

  function showMonth(year, month) {
    state.year = year;
    state.month = month;
    el.monthName.textContent = MONTH_NAMES[month - 1] + ' ' + year;
    el.gamesStatus.textContent = 'Loading games...';
    var key = year + '-' + pad(month);
    getJson('api/events?month=' + key).then(function (body) {
      if (state.year !== year || state.month !== month) {
        return;   // the user already moved to another month
      }
      var events = body.events || [];
      drawMonth(year, month, events);
      if (events.length === 0) {
        el.gamesStatus.textContent = 'No games this month.';
      } else {
        el.gamesStatus.textContent = '';
      }
    }).catch(function (err) {
      drawMonth(year, month, []);
      el.gamesStatus.textContent = 'Could not load games: ' + err.message;
    });
  }

  function drawMonth(year, month, events) {
    var gamesByDay = {};
    events.forEach(function (event) {
      var p = uscParts(new Date(event.gameDate));
      if (p.year === year && p.month === month && !gamesByDay[p.day]) {
        gamesByDay[p.day] = event;   // one box per day; the full calendar shows every game
      }
    });

    var today = uscParts(new Date());
    var firstWeekday = new Date(Date.UTC(year, month - 1, 1)).getUTCDay();   // 0 = Sunday
    var blanks = (firstWeekday + 6) % 7;                                       // weeks start on Monday
    var daysInMonth = new Date(Date.UTC(year, month, 0)).getUTCDate();

    el.grid.textContent = '';
    for (var i = 0; i < blanks; i++) {
      var blank = document.createElement('div');
      blank.className = 'day empty';
      el.grid.appendChild(blank);
    }
    for (var day = 1; day <= daysInMonth; day++) {
      el.grid.appendChild(dayBox(year, month, day, gamesByDay[day], today));
    }
  }

  function dayBox(year, month, day, event, today) {
    var box;
    if (event) {
      box = document.createElement('a');
      box.className = 'day game';
      box.href = 'calendar.html?month=' + year + '-' + pad(month) + '&game=' + event.gameId;
      box.title = 'USC vs ' + event.opponent;
      if (new Date(event.gameDate).getTime() < Date.now()) {
        box.className += ' past';
      }
    } else {
      box = document.createElement('div');
      box.className = 'day';
    }
    if (today.year === year && today.month === month && today.day === day) {
      box.className += ' today';
    }

    var num = document.createElement('span');
    num.className = 'num';
    num.textContent = String(day);
    box.appendChild(num);

    if (event) {
      var opp = document.createElement('span');
      opp.className = 'opp';
      opp.textContent = event.opponent;
      box.appendChild(opp);
    }
    return box;
  }

  function moveMonth(step) {
    var month = state.month + step;
    var year = state.year;
    if (month < 1) {
      month = 12;
      year = year - 1;
    } else if (month > 12) {
      month = 1;
      year = year + 1;
    }
    showMonth(year, month);
  }

  // ------------------------------------------------------------------ ending soon

  function loadEndingSoon() {
    getJson('api/events').then(function (body) {
      var games = (body.events || []).filter(function (event) {
        return event.activeListingCount > 0;
      }).slice(0, MAX_GAMES_TO_CHECK);

      if (games.length === 0) {
        showNoAuction('No live auctions right now. Check back soon!');
        return null;
      }
      return Promise.all(games.map(function (game) {
        return getJson('api/events/' + game.gameId).catch(function () { return null; });
      }));
    }).then(function (details) {
      if (!details) {
        return;
      }
      var best = null;
      var now = Date.now();
      details.forEach(function (game) {
        if (!game || !game.listings) {
          return;
        }
        game.listings.forEach(function (listing) {
          var ends = new Date(listing.endTime).getTime();
          if (ends > now) {
            if (best === null || ends < best.ends) {
              best = { ends: ends, listing: listing, game: game };
            }
          }
        });
      });
      if (best === null) {
        showNoAuction('No live auctions right now. Check back soon!');
      } else {
        showAuction(best.game, best.listing);
      }
    }).catch(function () {
      showNoAuction('Could not load live auctions right now.');
    });
  }

  function showAuction(game, listing) {
    el.endingTitle.textContent = 'USC vs ' + game.opponent;

    var ticketWord = 'tickets';
    if (listing.quantity === 1) {
      ticketWord = 'ticket';
    }
    el.endingSeats.textContent = 'Section ' + listing.section + ' · Row ' + listing.row
        + ' · ' + listing.quantity + ' ' + ticketWord;
    el.endingPrice.textContent = money(listing.currentPrice);
    el.endingLink.href = 'auction.html?listing=' + listing.listingId;

    state.endTime = new Date(listing.endTime).getTime();
    tick();
    if (state.timer !== null) {
      clearInterval(state.timer);
    }
    state.timer = setInterval(tick, 1000);

    el.endingEmpty.hidden = true;
    el.endingLive.hidden = false;
  }

  function showNoAuction(message) {
    el.endingMessage.textContent = message;
    el.endingLive.hidden = true;
    el.endingEmpty.hidden = false;
  }

  /** Updates the countdown once a second; when it ends, looks for the next auction. */
  function tick() {
    var seconds = Math.floor((state.endTime - Date.now()) / 1000);
    if (seconds <= 0) {
      clearInterval(state.timer);
      state.timer = null;
      el.endingCountdown.textContent = 'Ended';
      setTimeout(loadEndingSoon, 3000);
      return;
    }
    var hours = Math.floor(seconds / 3600);
    var minutes = Math.floor((seconds % 3600) / 60);
    var secs = seconds % 60;
    if (hours >= 48) {
      el.endingCountdown.textContent = Math.floor(hours / 24) + ' days';
    } else if (hours > 0) {
      el.endingCountdown.textContent = hours + ':' + pad(minutes) + ':' + pad(secs);
    } else {
      el.endingCountdown.textContent = pad(minutes) + ':' + pad(secs);
    }
  }

  // ------------------------------------------------------------------ start

  function start() {
    el.navGuest = document.getElementById('nav-guest');
    el.navUser = document.getElementById('nav-user');
    el.greeting = document.getElementById('nav-greeting');
    el.monthName = document.getElementById('month-name');
    el.grid = document.getElementById('mini-grid');
    el.gamesStatus = document.getElementById('games-status');
    el.endingLive = document.getElementById('ending-live');
    el.endingEmpty = document.getElementById('ending-empty');
    el.endingMessage = document.getElementById('ending-message');
    el.endingTitle = document.getElementById('ending-title');
    el.endingSeats = document.getElementById('ending-seats');
    el.endingPrice = document.getElementById('ending-price');
    el.endingCountdown = document.getElementById('ending-countdown');
    el.endingLink = document.getElementById('ending-link');

    document.getElementById('prev-month').addEventListener('click', function () { moveMonth(-1); });
    document.getElementById('next-month').addEventListener('click', function () { moveMonth(1); });
    document.getElementById('logout').addEventListener('click', logOut);

    var today = uscParts(new Date());
    showMonth(today.year, today.month);
    loadEndingSoon();
    loadUser();
  }

  start();
}());