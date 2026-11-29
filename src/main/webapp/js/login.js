// Sign-in page. Needs js/api.js loaded first.
//
// login.html?returnTo=auction.html%3Flisting%3D3 sends the user back to that page after signing
// in (api.js adds it when a guest hits a page that needs an account). Without it, they go to
// the marketplace. "Continue as guest" always goes to the marketplace without signing in.

(function () {
  document.addEventListener('DOMContentLoaded', async () => {
    const form = document.getElementById('login-form');
    const message = form.querySelector('.form-message');
    const destination = safeReturnTo(new URLSearchParams(window.location.search).get('returnTo'));
    // Not `destination`: api.js only sends people here from pages that need an account, so a
    // guest going back there would just bounce to this page again.
    document.getElementById('guest-link').href = PAGES.marketplace;
    document.getElementById('signup-link').href = PAGES.signup;

    // Already signed in (for example, pressed Back after logging in): skip the form.
    try {
      const me = await api('api/login', { redirectOnGuest: false });
      if (me.loggedIn) {
        window.location.replace(destination);
        return;
      }
    } catch (error) {
      // The server is down or unreachable; show the form anyway so the error appears on submit.
    }

    form.username.focus();
    form.addEventListener('submit', async (event) => {
      event.preventDefault();
      const button = form.querySelector('button[type="submit"]');
      button.disabled = true;
      message.textContent = '';
      try {
        await api('api/login', {
          method: 'POST',
          redirectOnGuest: false, // a wrong password is 401 too, and we are already on this page
          body: { username: form.username.value.trim(), password: form.password.value },
        });
        window.location.href = destination;
      } catch (error) {
        message.textContent = error.status === 401 ? 'Invalid username or password' : error.message;
        form.password.value = '';
        form.password.focus();
        button.disabled = false;
      }
    });
  });

  // Only follow returnTo if it is a page on this site. Otherwise a link like
  // login.html?returnTo=https://evil.example could send a freshly signed-in user to a fake site.
  function safeReturnTo(value) {
    if (!value || !/^[A-Za-z0-9_\-]+\.html([?#].*)?$/.test(value)) {
      return PAGES.marketplace;
    }
    return value;
  }
})();
