# Signup and USC email verification — Adam

## Endpoints
- `POST api/signup/request-code`: JSON `{"email":"name@usc.edu"}`. Returns 200 with a message; 400 for invalid USC email, 409 if registered, 429 during the 60-second resend wait, 503 if email delivery fails.
- `POST api/signup`: JSON containing `firstName`, `lastName`, `username`, `email`, `password`, `confirmPassword`, and `code`. Returns 201 with the same safe user fields as login, rotates the session ID, and sets `userId`/`role`.
- Unknown subroutes return 404. Passwords and verification codes never appear in signup JSON responses.

## Behavior
- Exact @usc.edu addresses, normalized to lower case; required names; usernames follow existing Validator rules.
- Passwords use existing BCrypt and must contain at least 8 characters and at most 72 UTF-8 bytes.
- Random six-digit codes are stored as SHA-256 hashes with type SIGNUP, expire after 10 minutes, and allow five guesses. Each guess is counted in one UPDATE before the code is checked, so simultaneous guesses cannot get past the limit. Password-reset codes remain separate.
- Resending after 60 seconds replaces the previous unused signup code. The resend guard is per SignupService instance, not a distributed rate limiter.
- Verification consumption and user insertion share a transaction. Duplicate usernames/emails remain protected by database constraints; a failed insert rolls back code consumption.
- New accounts use the schema’s existing starting balance; this change does not alter the team’s auction/payment implementation.

## Email and database configuration
Reuse the existing database setup and schema; no migration is required. Existing EmailService uses SMTP_HOST, SMTP_PORT (default 587), SMTP_USERNAME, SMTP_PASSWORD, and SMTP_FROM. Without SMTP_HOST it prints the code to the Tomcat console for local demonstration. Configure real SMTP before making email-ownership claims in production.

## Verification
Run `mvn test` and `mvn package` from the project root with JDK 21. The service and servlet tests pass, and the signup flow (request code, wrong guesses, create account, log in, password reset afterwards) was also run against a real MySQL database.

Manual check on Tomcat 10.1: open signup.html, request a USC email code, read email or demo console, submit it with valid details, and verify GET api/login reports the new verified user. Log out and log in with the new credentials. Also test duplicate registration, wrong/expired code, resend, and password-reset regression. Database transactions and SMTP delivery still require a configured runtime check.

## Files
New: SignupDAO.java, SignupService.java, SignupServlet.java, signup.html, js/signup.js, SignupServiceTest.java, SignupServletTest.java, SIGNUP.md.
Modified: PasswordResetDAO.java (purpose-specific reuse; original public method signatures preserved), UserDAO.java (transaction-aware verified user creation).
