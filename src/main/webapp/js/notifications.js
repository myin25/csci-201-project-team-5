// Notification bell ("Alerts") with an unread count.
//
// To add it to any page:
//   1. Put <div id="notification-bell"></div> in the nav bar.
//   2. Load css/bell.css.
//   3. Load js/api.js and then this file.
// Guests and logged-out visitors get no bell.
//
// New notifications arrive over a WebSocket. The bell also re-checks the server every 30
// seconds, so it still works if the socket cannot connect, just less instantly.

(function () {
  const POLL_MS = 30000;
  const TYPE_LABELS = {
    OUTBID: 'BID',
    WON: 'WIN',
    SOLD: 'SOLD',
    EXPIRED: 'ENDED',
    QUEUE_ADMITTED: 'QUEUE',
    AUCTION_STARTED: 'LIVE',
    LISTING_REMOVED: 'ADMIN',
  };

  let root, badge, panel, list, emptyMessage, showAllButton;
  let notifications = [];
  let unreadCount = 0;
  let showingAll = false;
  let socket = null;
  let reconnectDelay = 1000;
  let pollTimer = null;

  document.addEventListener('DOMContentLoaded', () => {
    root = document.getElementById('notification-bell');
    if (root) {
      start();
    }
  });

  async function start() {
    try {
      await load();
    } catch (error) {
      return; // guest or logged out: no bell
    }
    build();
    render();
    connect();
    // Safety net: also re-check every 30 seconds, in case the socket is down or a push was missed
    pollTimer = setInterval(() => {
      load().then(render).catch(() => {});
    }, POLL_MS);
  }

  async function load() {
    const data = await api('api/notifications' + (showingAll ? '?all=true' : ''), { redirectOnGuest: false });
    notifications = data.notifications;
    unreadCount = data.unreadCount;
  }

  function build() {
    root.classList.add('bell');

    const button = el('button', 'bell-button', 'Alerts');
    button.type = 'button';
    button.setAttribute('aria-haspopup', 'true');
    badge = el('span', 'bell-badge');
    button.appendChild(badge);
    button.addEventListener('click', (event) => {
      event.stopPropagation();
      panel.hidden = !panel.hidden;
    });

    panel = el('div', 'bell-panel');
    panel.hidden = true;
    panel.addEventListener('click', (event) => event.stopPropagation());

    const header = el('div', 'bell-header');
    showAllButton = el('button', 'link-button');
    showAllButton.type = 'button';
    showAllButton.addEventListener('click', async () => {
      showingAll = !showingAll;
      await refresh();
    });
    const markAll = el('button', 'link-button', 'Mark all as read');
    markAll.type = 'button';
    markAll.addEventListener('click', async () => {
      try {
        await api('api/notifications/read-all', { method: 'POST' });
        await refresh();
      } catch (error) {
        // leave the list as it is
      }
    });
    header.append(showAllButton, markAll);

    list = el('ul', 'bell-list');
    emptyMessage = el('p', 'bell-empty');
    panel.append(header, list, emptyMessage);
    root.append(button, panel);

    document.addEventListener('click', () => { panel.hidden = true; });
    document.addEventListener('keydown', (event) => {
      if (event.key === 'Escape') panel.hidden = true;
    });
  }

  async function refresh() {
    try {
      await load();
      render();
    } catch (error) {
      // keep showing what we have
    }
  }

  function render() {
    badge.textContent = unreadCount > 99 ? '99+' : String(unreadCount);
    badge.hidden = unreadCount === 0;
    root.querySelector('.bell-button').setAttribute('aria-label',
      'Alerts, ' + unreadCount + ' unread');
    showAllButton.textContent = showingAll ? 'Show unread only' : 'Show all';

    list.replaceChildren();
    for (const n of notifications) {
      const item = el('li', 'bell-item' + (n.read ? ' is-read' : ''));
      const tag = el('span', 'bell-tag', TYPE_LABELS[n.type] || 'INFO');
      const text = el('div', 'bell-text');
      text.append(el('p', 'bell-message', n.message), el('p', 'bell-time', timeAgo(n.createdAt)));
      item.append(tag, text);
      item.tabIndex = 0;
      item.setAttribute('role', 'button');
      const open = () => openNotification(n);
      item.addEventListener('click', open);
      item.addEventListener('keydown', (event) => {
        if (event.key === 'Enter') open();
      });
      list.appendChild(item);
    }
    emptyMessage.textContent = showingAll ? 'No notifications yet.' : "You're all caught up.";
    emptyMessage.hidden = notifications.length > 0;
  }

  // Clicking a notification marks it read and, if it is about a listing, goes to that listing.
  async function openNotification(n) {
    if (!n.read) {
      try {
        await api('api/notifications/' + n.notificationId + '/read', { method: 'POST' });
      } catch (error) {
        // still follow the link below
      }
    }
    if (n.listingId !== null && n.listingId !== undefined && n.type !== 'LISTING_REMOVED') {
      window.location.href = PAGES.listing(n.listingId);
    } else {
      await refresh();
    }
  }

  function connect() {
    // account.html at http://host/app/account.html -> ws://host/app/ws/notifications
    const url = new URL('ws/notifications', window.location.href);
    url.protocol = url.protocol === 'https:' ? 'wss:' : 'ws:';
    try {
      socket = new WebSocket(url.href);
    } catch (error) {
      return; // polling covers it
    }
    socket.addEventListener('open', () => {
      reconnectDelay = 1000;
      refresh(); // catch anything that arrived while disconnected
    });
    socket.addEventListener('message', (event) => {
      let data;
      try {
        data = JSON.parse(event.data);
      } catch (error) {
        return;
      }
      if (data.event !== 'notification') {
        return;
      }
      unreadCount = data.unreadCount;
      notifications = [data.notification, ...notifications.filter((n) => n.notificationId !== data.notification.notificationId)];
      render();
      // Lets the page react too. The account page reloads its dashboard on this.
      document.dispatchEvent(new CustomEvent('notification', { detail: data.notification }));
    });
    socket.addEventListener('close', () => {
      // Try again, waiting longer each time, up to 30 seconds
      setTimeout(connect, reconnectDelay);
      reconnectDelay = Math.min(reconnectDelay * 2, 30000);
    });
  }
})();
