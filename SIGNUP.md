# Signup and USC email verification — Adam

## Branch and merge order
This change is based on `melody/login`, which already includes Tommy's account/password-reset work. Open the signup PR with base `melody/login` so the diff shows only signup changes. Merge the existing account and login PRs in the team’s agreed order; retarget signup after its dependencies merge. Do not merge a teammate’s PR just to upload these files.

## Endpoints
- `POST api/signup/request-code`: JSON `{"email":"name@usc.edu"}`. Returns 200 with a message; 400 for invalid USC email, 409 if registered, 429 during the 60-second resend wait, 503 if email delivery fails.
- `POST api/signup`: JSON containing `firstName`, `lastName`, `username`, `email`, `password`, `confirmPassword`, and `code`. Returns 201 with the same safe user fields as login, rotates the session ID, and sets `userId`/`role`.
- Unknown subroutes return 404. Passwords and verification codes never appear in signup JSON responses.

## Behavior
- Exact @usc.edu addresses, normalized to lower case; required names; usernames follow existing Validator rules.
- Passwords use existing BCrypt and must contain at least 8 characters and at most 72 UTF-8 bytes.
- Random six-digit codes are stored as SHA-256 hashes with type SIGNUP, expire after 10 minutes, and permit five failed guesses. Password-reset codes remain separate.
- Resending after 60 seconds replaces the previous unused signup code. The resend guard is per SignupService instance, not a distributed rate limiter.
- Verification consumption and user insertion share a transaction. Duplicate usernames/emails remain protected by database constraints; a failed insert rolls back code consumption.
- New accounts use the schema’s existing starting balance; this change does not alter the team’s auction/payment implementation.

## Email and database configuration
Reuse the existing database setup and schema; no migration is required. Existing EmailService uses SMTP_HOST, SMTP_PORT (default 587), SMTP_USERNAME, SMTP_PASSWORD, and SMTP_FROM. Without SMTP_HOST it prints the code to the Tomcat console for local demonstration. Configure real SMTP before making email-ownership claims in production.

## Verification
Run `mvn test` and `mvn package` from the project root with JDK 21 and Maven installed. Added 18 service and 5 servlet tests. They were written but NOT executed in the preparation environment because Maven was unavailable and dependency downloads were blocked. JavaScript syntax was checked with Node.

Manual check on Tomcat 10.1: open signup.html, request a USC email code, read email or demo console, submit it with valid details, and verify GET api/login reports the new verified user. Log out and log in with the new credentials. Also test duplicate registration, wrong/expired code, resend, and password-reset regression. Database transactions and SMTP delivery still require a configured runtime check.

## Files
New: SignupDAO.java, SignupService.java, SignupServlet.java, signup.html, js/signup.js, SignupServiceTest.java, SignupServletTest.java, SIGNUP.md.
Modified: PasswordResetDAO.java (purpose-specific reuse; original public method signatures preserved), UserDAO.java (transaction-aware verified user creation).
