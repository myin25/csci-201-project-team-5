// Forgot password page. Step 1 emails a 6-digit code, step 2 sets the new password.
// Needs js/api.js loaded first.

(function () {
  document.addEventListener('DOMContentLoaded', () => {
    const requestForm = document.getElementById('request-form');
    const confirmForm = document.getElementById('confirm-form');
    const done = document.getElementById('done');
    document.getElementById('login-link').href = PAGES.login;
    document.getElementById('back-link').href = PAGES.login;

    requestForm.addEventListener('submit', (event) => {
      event.preventDefault();
      send(requestForm, async () => {
        const data = await api('api/password-reset/request', {
          method: 'POST', body: { email: requestForm.email.value.trim() }, redirectOnGuest: false,
        });
        document.getElementById('sent-note').textContent = data.message
          + ' Enter the 6-digit code below. It expires in 10 minutes.';
        requestForm.hidden = true;
        confirmForm.hidden = false;
        confirmForm.code.focus();
      });
    });

    confirmForm.addEventListener('submit', (event) => {
      event.preventDefault();
      send(confirmForm, async () => {
        if (confirmForm.newPassword.value !== confirmForm.confirmPassword.value) {
          throw new Error('New passwords do not match');
        }
        await api('api/password-reset/confirm', {
          method: 'POST',
          redirectOnGuest: false,
          body: {
            email: requestForm.email.value.trim(),
            code: confirmForm.code.value.trim(),
            newPassword: confirmForm.newPassword.value,
            confirmPassword: confirmForm.confirmPassword.value,
          },
        });
        confirmForm.hidden = true;
        done.hidden = false;
      });
    });

    document.getElementById('start-over').addEventListener('click', () => {
      confirmForm.hidden = true;
      confirmForm.reset();
      confirmForm.querySelector('.form-message').textContent = '';
      requestForm.hidden = false;
    });
  });

  async function send(form, action) {
    const message = form.querySelector('.form-message');
    const buttons = form.querySelectorAll('button');
    buttons.forEach((b) => { b.disabled = true; });
    message.textContent = '';
    try {
      await action();
    } catch (error) {
      message.textContent = error.message;
      message.className = 'form-message is-error';
    } finally {
      buttons.forEach((b) => { b.disabled = false; });
    }
  }
})();
