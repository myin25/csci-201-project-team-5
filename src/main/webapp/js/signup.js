// Uses the same relative API URLs and session cookie as Melody's login page.
const signupForm = document.getElementById('signup-form');
const sendCode = document.getElementById('send-code');
const createAccount = document.getElementById('create-account');
const codeStatus = document.getElementById('code-status');
const signupError = document.getElementById('signup-error');
const input = (name) => document.getElementById(name);
let waitUntil = 0;
let sending = false;
let creating = false;
function emailValue() { return input('email').value.trim().toLowerCase(); }
function updateSendButton() {
  const remaining = Math.max(0, Math.ceil((waitUntil - Date.now()) / 1000));
  sendCode.disabled = sending || creating || remaining > 0;
  sendCode.textContent = sending ? 'Sending…' : remaining ? `Resend in ${remaining}s` : 'Send verification code';
}
setInterval(updateSendButton, 1000);
sendCode.addEventListener('click', async () => {
  signupError.textContent = '';
  if (!/^[A-Za-z0-9._%+-]+@usc\.edu$/i.test(emailValue())) {
    signupError.textContent = 'Enter a valid @usc.edu email address.'; return;
  }
  sending = true; updateSendButton();
  try {
    const result = await api('api/signup/request-code', {
      method: 'POST', body: {email: emailValue()}, redirectOnGuest: false
    });
    codeStatus.textContent = result.message;
    waitUntil = Date.now() + 60000;
  } catch (error) {
    signupError.textContent = error.message;
    if (error.status === 429) waitUntil = Date.now() + 60000;
  } finally { sending = false; updateSendButton(); }
});
input('email').addEventListener('input', () => {
  input('code').value = ''; codeStatus.textContent = '';
});
signupForm.addEventListener('submit', async (event) => {
  event.preventDefault();
  if (creating || sending) return;
  signupError.textContent = '';
  if (!signupForm.reportValidity()) return;
  if (input('password').value !== input('confirmPassword').value) {
    signupError.textContent = 'Passwords do not match.'; return;
  }
  if (new TextEncoder().encode(input('password').value).length > 72) {
    signupError.textContent = 'Password must not exceed 72 UTF-8 bytes.'; return;
  }
  const body = Object.fromEntries(['firstName','lastName','username','password','confirmPassword','code']
    .map(name => [name, input(name).value]));
  body.email = emailValue();
  creating = true; createAccount.disabled = true; updateSendButton();
  try {
    await api('api/signup', {method: 'POST', body, redirectOnGuest: false});
    input('password').value = ''; input('confirmPassword').value = '';
    window.location.href = PAGES.marketplace;
  } catch (error) { signupError.textContent = error.message; }
  finally { creating = false; createAccount.disabled = false; updateSendButton(); }
});
