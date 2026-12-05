// My Account page: dashboard (bids, listings, queue, history) and account settings.
// Needs js/api.js loaded first.

(function () {
  const DASHBOARD_REFRESH_MS = 30000;
  const PICTURE_SIZE = 128; // profile pictures are shrunk to 128x128 before upload
  const MAX_PICTURE_FILE_BYTES = 2 * 1024 * 1024; // Testing Plan: a 1 MB PNG is accepted, a 3 MB PNG is not

  let profile = null;

  document.addEventListener('DOMContentLoaded', async () => {
    try {
      showProfile(await api('api/account'));
      document.getElementById('account-signin').hidden = true;
      document.getElementById('account-logout').hidden = false;
      setUpTabs();
      setUpForms();
      await loadDashboard();
    } catch (error) {
      if (error.status !== 401) {
        showPageError(error.message);
      }
      return;
    } finally {
      document.getElementById('page-loading').hidden = true;
    }
    document.getElementById('page').hidden = false;
    setInterval(() => loadDashboard().catch(() => {}), DASHBOARD_REFRESH_MS);
    setInterval(tickCountdowns, 1000);
    // An outbid, win or sale changes the dashboard, so reload it when a notification arrives
    document.addEventListener('notification', () => {
      loadDashboard().catch(() => {});
      api('api/account').then(showProfile).catch(() => {});
    });
  });

  // ---------- profile ----------

  function showProfile(data) {
    profile = data;
    const fullName = data.firstName + ' ' + data.lastName;
    setText('profile-name', fullName);
    setText('profile-username', '@' + data.username);
    setText('profile-email', data.email);
    setText('profile-verification', data.verified ? 'USC verified' : 'USC email not verified');
    setText('balance', money(data.balance));
    setText('balance-available', money(data.availableBalance));
    setText('balance-held', money(data.heldForBids));
    document.getElementById('held-row').hidden = Number(data.heldForBids) === 0;
    document.getElementById('username-input').value = data.username;

    const avatar = document.getElementById('avatar');
    avatar.replaceChildren();
    const picture = data.profilePicUrl;
    if (picture && picture.startsWith('data:image/')) {
      const img = document.createElement('img');
      img.src = picture;
      img.alt = 'Profile picture of ' + fullName;
      avatar.appendChild(img);
    } else {
      avatar.textContent = (data.firstName.charAt(0) + data.lastName.charAt(0)).toUpperCase();
    }
    document.getElementById('remove-picture').hidden = !picture;
  }

  // ---------- dashboard ----------

  async function loadDashboard() {
    const data = await api('api/account/dashboard');
    const leading = data.bids.filter((b) => b.leading).length;
    const won = data.history.filter((h) => h.outcome === 'WON').length;
    setText('stat-bids', data.bids.length);
    setText('stat-listings', data.listings.length);
    setText('stat-queue', data.queue.length);
    setText('stat-won', won);
    setText('tab-count-bids', '(' + data.bids.length + ')');
    setText('tab-count-listings', '(' + data.listings.length + ')');
    setText('tab-count-queue', '(' + data.queue.length + ')');
    setText('tab-count-history', '(' + data.history.length + ')');

    fill('panel-bids', data.bids, bidCard,
      'You have no active bids. Find a game in the marketplace to start bidding.');
    fill('panel-listings', data.listings, listingCard, 'You have no active listings.');
    fill('panel-queue', data.queue, queueCard, 'You are not waiting in any queues.');
    fill('panel-history', data.history, historyCard, 'No finished auctions yet.');
    document.getElementById('stat-bids-note').textContent =
      data.bids.length === 0 ? '' : leading + ' leading';
  }

  function fill(panelId, rows, makeCard, emptyText) {
    const panel = document.getElementById(panelId);
    panel.replaceChildren();
    if (rows.length === 0) {
      panel.appendChild(el('p', 'empty', emptyText));
      return;
    }
    for (const row of rows) {
      panel.appendChild(makeCard(row));
    }
  }

  function card(title, subtitle) {
    const node = el('article', 'card');
    const main = el('div', 'card-main');
    main.append(el('h3', null, title), el('p', 'muted', subtitle));
    node.appendChild(main);
    return { node, main };
  }

  function side(node, bigText, smallText, row) {
    const box = el('div', 'card-side');
    box.append(el('p', 'price', bigText), el('p', 'muted', smallText));
    if (row.endTime && row.status === 'ACTIVE') {
      const timer = el('p', 'countdown', timeLeft(row.endTime));
      timer.dataset.endTime = row.endTime;
      box.appendChild(timer);
    }
    const link = el('a', 'button-link', row.status === 'ACTIVE' ? 'Open auction' : 'View listing');
    link.href = PAGES.listing(row.listingId);
    box.appendChild(link);
    node.appendChild(box);
  }

  function bidCard(row) {
    const { node, main } = card(row.gameName, seatText(row));
    const behind = Number(row.currentPrice) - Number(row.myBid);
    main.appendChild(el('span', 'pill ' + (row.leading ? 'pill-good' : 'pill-bad'),
      row.leading ? 'Leading' : 'Outbid'));
    main.appendChild(el('p', null, 'Your bid: ' + money(row.myBid)
      + (row.leading ? ' · You are the leader' : ' · ' + money(behind) + ' behind')));
    side(node, money(row.currentPrice), 'Current highest bid', row);
    return node;
  }

  function listingCard(row) {
    const { node, main } = card('Selling: ' + row.gameName, seatText(row));
    main.appendChild(el('p', null, 'Starting bid ' + money(row.startingPrice) + ' · '
      + (row.bidCount === 1 ? '1 bid' : row.bidCount + ' bids')));
    side(node, row.hasBids ? money(row.currentPrice) : 'No bids yet',
      row.hasBids ? 'Current bid' : '', row);
    return node;
  }

  function queueCard(row) {
    const { node, main } = card('Waiting: ' + row.gameName, seatText(row));
    main.appendChild(el('p', null, 'Bidding unlocks when you are admitted.'));
    side(node, '#' + row.position, 'Queue position', row);
    return node;
  }

  function historyCard(row) {
    const labels = { WON: 'Won', SOLD: 'Sold', LOST: 'Did not win', UNSOLD: 'Not sold' };
    const amountLabels = { WON: 'Winning bid', SOLD: 'Sale price', LOST: 'Your best bid', UNSOLD: '' };
    const { node, main } = card(row.gameName, seatText(row));
    const good = row.outcome === 'WON' || row.outcome === 'SOLD';
    main.appendChild(el('span', 'pill ' + (good ? 'pill-good' : 'pill-neutral'), labels[row.outcome]));
    if (row.paymentStatus) {
      main.appendChild(el('p', 'muted', 'Payment ' + row.paymentStatus.toLowerCase()));
    }
    const box = el('div', 'card-side');
    box.append(el('p', 'price', row.amount == null ? '' : money(row.amount)),
      el('p', 'muted', amountLabels[row.outcome]),
      el('p', 'muted', row.date ? new Date(row.date).toLocaleDateString() : ''));
    node.appendChild(box);
    return node;
  }

  function tickCountdowns() {
    for (const timer of document.querySelectorAll('.countdown')) {
      timer.textContent = timeLeft(timer.dataset.endTime);
    }
  }

  function setUpTabs() {
    const tabs = document.querySelectorAll('[role="tab"]');
    for (const tab of tabs) {
      tab.addEventListener('click', () => {
        for (const other of tabs) {
          const selected = other === tab;
          other.setAttribute('aria-selected', String(selected));
          document.getElementById(other.getAttribute('aria-controls')).hidden = !selected;
        }
      });
    }
  }

  // ---------- settings forms ----------

  function setUpForms() {
    onSubmit('username-form', async (form) => {
      showProfile(await api('api/account/username', {
        method: 'POST', body: { username: form.username.value },
      }));
      return 'Username updated.';
    });

    onSubmit('password-form', async (form) => {
      if (form.newPassword.value !== form.confirmPassword.value) {
        throw new Error('New passwords do not match');
      }
      await api('api/account/password', {
        method: 'POST',
        body: {
          currentPassword: form.currentPassword.value,
          newPassword: form.newPassword.value,
          confirmPassword: form.confirmPassword.value,
        },
      });
      form.reset();
      return 'Password updated.';
    });

    onSubmit('funds-form', async (form, submitter) => {
      const action = submitter && submitter.value === 'withdraw' ? 'withdraw' : 'add';
      const amount = form.amount.value;
      showProfile(await api('api/account/funds', { method: 'POST', body: { action, amount } }));
      form.reset();
      return action === 'add'
        ? money(amount) + ' added to your balance.'
        : money(amount) + ' withdrawn.';
    });

    const fileInput = document.getElementById('picture-input');
    document.getElementById('change-picture').addEventListener('click', () => fileInput.click());
    fileInput.addEventListener('change', async () => {
      const message = document.getElementById('picture-message');
      const file = fileInput.files[0];
      fileInput.value = '';
      if (!file) return;
      try {
        const picture = await shrinkImage(file);
        showProfile(await api('api/account/picture', { method: 'POST', body: { picture } }));
        showMessage(message, 'Profile photo updated.', false);
      } catch (error) {
        showMessage(message, error.message, true);
      }
    });
    document.getElementById('remove-picture').addEventListener('click', async () => {
      const message = document.getElementById('picture-message');
      try {
        showProfile(await api('api/account/picture', { method: 'POST', body: { picture: '' } }));
        showMessage(message, 'Profile photo removed.', false);
      } catch (error) {
        showMessage(message, error.message, true);
      }
    });
  }

  // Runs the handler when the form is submitted, shows its result or error under the form,
  // and disables the buttons meanwhile so a double click cannot send it twice.
  function onSubmit(formId, handler) {
    const form = document.getElementById(formId);
    const message = form.querySelector('.form-message');
    form.addEventListener('submit', async (event) => {
      event.preventDefault();
      const buttons = form.querySelectorAll('button');
      buttons.forEach((b) => { b.disabled = true; });
      try {
        showMessage(message, await handler(form, event.submitter), false);
      } catch (error) {
        showMessage(message, error.message, true);
      } finally {
        buttons.forEach((b) => { b.disabled = false; });
      }
    });
  }

  // Crops the chosen photo to a square and shrinks it to 128x128 JPEG, so what we store is a
  // few kilobytes no matter how big the original was. Returns a base64 data URL.
  function shrinkImage(file) {
    return new Promise((resolve, reject) => {
      if (!file.type.startsWith('image/')) {
        reject(new Error('Choose an image file.'));
        return;
      }
      if (file.size > MAX_PICTURE_FILE_BYTES) {
        reject(new Error('Profile picture must be 2 MB or smaller.'));
        return;
      }
      const url = URL.createObjectURL(file);
      const image = new Image();
      image.onload = () => {
        const square = Math.min(image.width, image.height);
        const canvas = document.createElement('canvas');
        canvas.width = PICTURE_SIZE;
        canvas.height = PICTURE_SIZE;
        canvas.getContext('2d').drawImage(image,
          (image.width - square) / 2, (image.height - square) / 2, square, square,
          0, 0, PICTURE_SIZE, PICTURE_SIZE);
        URL.revokeObjectURL(url);
        resolve(canvas.toDataURL('image/jpeg', 0.85));
      };
      image.onerror = () => {
        URL.revokeObjectURL(url);
        reject(new Error('That file could not be read as an image.'));
      };
      image.src = url;
    });
  }

  // ---------- small helpers ----------

  function setText(id, text) {
    document.getElementById(id).textContent = text;
  }

  function showMessage(node, text, isError) {
    node.textContent = text;
    node.className = 'form-message ' + (isError ? 'is-error' : 'is-success');
  }

  function showPageError(text) {
    const box = document.getElementById('page-error');
    box.textContent = text;
    box.hidden = false;
  }
})();
