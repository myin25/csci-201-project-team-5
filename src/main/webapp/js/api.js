// Shared helpers for the account pages and the notification bell.
// All URLs are relative (no leading slash), so they work whether the app is deployed at
// localhost:8080/ticket-auction/ (Eclipse) or at the site root (production). Pages must sit in the webapp root.

// File names of pages owned by other teammates. Change these to match the real ones.
const PAGES = {
  login: 'login.html',
  signup: 'signup.html',
  marketplace: 'marketplace.html',
  listing: (listingId) => 'auction.html?listing=' + encodeURIComponent(listingId),
};

// Calls the backend and returns the parsed JSON. Throws an Error with the server's message
// if the request fails. Guests are sent to the login page unless redirectOnGuest is false.
async function api(path, { method = 'GET', body = null, redirectOnGuest = true } = {}) {
  const options = { method, credentials: 'same-origin', headers: {} };
  if (body !== null) {
    options.headers['Content-Type'] = 'application/json';
    options.body = JSON.stringify(body);
  }
  let response;
  try {
    response = await fetch(path, options);
  } catch (networkError) {
    throw new Error('Could not reach the server. Check your connection and try again.');
  }
  let data = null;
  try {
    data = await response.json();
  } catch (notJson) {
    // leave data as null
  }
  if (response.status === 401) {
    if (redirectOnGuest) {
      // Come back to this page after signing in (login.js checks it is a page on this site)
      const here = window.location.pathname.split('/').pop() + window.location.search;
      window.location.href = here ? PAGES.login + '?returnTo=' + encodeURIComponent(here) : PAGES.login;
    }
    const error = new Error('Please log in');
    error.status = 401;
    throw error;
  }
  if (!response.ok) {
    const error = new Error((data && data.error) || 'Something went wrong. Please try again.');
    error.status = response.status;
    throw error;
  }
  return data;
}

// 85 -> "$85.00". Returns a dash if there is no amount.
function money(amount) {
  if (amount === null || amount === undefined) {
    return '-';
  }
  return '$' + Number(amount).toFixed(2);
}

// "03:42" until the given ISO time, or "Ended".
function timeLeft(isoTime) {
  const seconds = Math.floor((new Date(isoTime).getTime() - Date.now()) / 1000);
  if (!(seconds > 0)) {
    return 'Ended';
  }
  const hours = Math.floor(seconds / 3600);
  const minutes = Math.floor((seconds % 3600) / 60);
  const two = (n) => String(n).padStart(2, '0');
  return hours > 0
    ? hours + ':' + two(minutes) + ':' + two(seconds % 60)
    : two(minutes) + ':' + two(seconds % 60);
}

// "Just now", "5 min ago", "2 hours ago", or a date.
function timeAgo(isoTime) {
  const seconds = Math.floor((Date.now() - new Date(isoTime).getTime()) / 1000);
  if (seconds < 60) return 'Just now';
  if (seconds < 3600) return Math.floor(seconds / 60) + ' min ago';
  if (seconds < 86400) {
    const hours = Math.floor(seconds / 3600);
    return hours + (hours === 1 ? ' hour ago' : ' hours ago');
  }
  return new Date(isoTime).toLocaleDateString();
}

// Builds an element. Text always goes in through textContent, never innerHTML, so usernames
// and messages that contain HTML are shown as plain text instead of being run.
function el(tag, className, text) {
  const node = document.createElement(tag);
  if (className) node.className = className;
  if (text !== undefined && text !== null) node.textContent = text;
  return node;
}

// "Section 123 · Row 18 · 1 ticket"
function seatText(row) {
  const tickets = row.quantity === 1 ? '1 ticket' : row.quantity + ' tickets';
  return 'Section ' + row.section + ' · Row ' + row.row + ' · ' + tickets;
}

// Logout controls navigate only after the server confirms the session ended.
document.addEventListener('click', async (event) => {
  const button = event.target.closest('[data-logout]');
  if (!button) return;
  event.preventDefault();
  if (button.getAttribute('aria-disabled') === 'true') return;
  const status = document.getElementById('logout-error');
  button.setAttribute('aria-disabled', 'true');
  status.hidden = true;
  status.textContent = '';
  try {
    const result = await api('api/logout', { method: 'POST', redirectOnGuest: false });
    if (result?.message !== 'Logged out') {
      throw new Error('Logout was not confirmed');
    }
  } catch (error) {
    status.textContent = 'Could not log out. Please try again.';
    status.hidden = false;
    button.removeAttribute('aria-disabled');
    return;
  }
  window.location.href = button.dataset.logout || PAGES.login;
});
