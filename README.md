# USC Ticket Auction (CSCI 201 Team 5)

A real-time marketplace where verified USC students auction football tickets. Java 21,
Jakarta Servlets and WebSockets on Tomcat 10.1, MySQL locally, PostgreSQL (Supabase) in
production, plain HTML/CSS/JS on the front end. The full design is in our Detailed Design doc.

## Project layout

```
pom.xml                         Maven build and every library we use
db/mysql/schema.sql             local database (MySQL 8)
db/mysql/sample-data.sql        demo games, accounts, listings, and bids (local)
db/postgres/schema.sql          production database (Supabase); keep in sync with the MySQL one
db/postgres/sample-data.sql     the same demo data for Supabase
Dockerfile.vercel               production container for Vercel
src/main/java/edu/usc/team5/
  model/      plain objects for database rows (User, Listing, Bid, ...) and enums
  servlet/    HTTP endpoints under /api; every servlet extends BaseApiServlet
  service/    business rules; servlets call services, services call DAOs
  dao/        the only classes that run SQL; every DAO extends BaseDAO
  realtime/   WebSocket endpoint and auction rooms
  scheduler/  background jobs (closing auctions, sweeping idle bidders)
  util/       Db (connection pool), Json, Validator, Clock
src/main/resources/db.properties.example   template for your local DB settings
src/main/webapp/                pages (HTML, CSS, JS)
src/test/java/                  JUnit 5 tests
```

## First-time setup

You need JDK 21, MySQL 8, Eclipse IDE for Enterprise Java and Web Developers, and Tomcat 10.1
(or 11).

1. **Clone:** `git clone https://github.com/myin25/csci-201-project-team-5.git`
2. **Import into Eclipse:** File > Import > Maven > Existing Maven Projects, pick the cloned
   folder, Finish. Eclipse downloads every library from `pom.xml` automatically. If anything is
   red, right-click the project > Maven > Update Project.
3. **Create the database:** open `db/mysql/schema.sql` in MySQL Workbench and run it (lightning
   bolt). It creates the `ticket_auction` database with all 11 tables. Re-running it wipes and
   recreates everything. Then run `db/mysql/sample-data.sql` the same way to load the demo data
   (see [Demo data](#demo-data)).
4. **Point the app at your database:** copy `src/main/resources/db.properties.example` to
   `db.properties` in the same folder and put in your MySQL password. `db.properties` is
   gitignored, so it stays on your machine.
5. **Run it:** right-click the project > Run As > Run on Server > pick your Tomcat. Then open
   <http://localhost:8080/ticket-auction/api/health>. You should see
   `{"status":"ok","database":"MySQL"}`. If you see `"status":"down"`, re-check step 4.

## Demo data

`sample-data.sql` empties every table and loads a small, consistent demo. Dates are relative to
when you run it: games are 10–31 days out, and the active auctions end between 30 minutes and
5 days from then. Re-run it whenever the demo auctions have ended.

Every demo account's password is `Trojans2026!`

| Username | Role | Use it to test |
|---|---|---|
| `admin` | ADMIN | Cancelling listings, adding games |
| `tommy` | USER | Selling: owns most listings, already sold one, had one expire |
| `hecuba` | USER | Bidding: currently winning listing 1, sells listing 3 |
| `traveler` | USER | Bidding: was outbid on listing 1, won listing 6 earlier, has an unread notification |
| `newstudent` | USER | Not verified, so bidding and selling must be refused |

| Listing | State | Why it's there |
|---|---|---|
| 1 | Active, ends in 2 hours | Has bid history (hecuba leads at $55, traveler was outbid) |
| 2 | Active, ends in 30 minutes, no bids | Watch the closing thread mark it EXPIRED |
| 3–5 | Active, end in 6 hours to 5 days | Countdown and "time remaining" filter |
| 6 | Sold to traveler for $70 | Transaction, transferred tickets, My Account history |
| 7 | Expired with no bids | Tickets returned to the seller |

The games include one that was already played, which the calendar and search should hide.
For the two-browser bidding test, log in as `hecuba` in one browser and `traveler` in another
(or a private window) and bid on listing 1.

## The live auction (bidding lifecycle)

Open a listing's auction at `/auction.html?listing=42`. The page gets its first state over
HTTP, then opens a WebSocket and from that point only reacts to what the server pushes.

| Endpoint | What it does |
| --- | --- |
| `ws /ws/auctions/{id}` | live bidding. Send `{"action":"bid","amount":"55.50"}`, `{"action":"heartbeat"}` or `{"action":"state"}` |
| `GET /api/auctions/{id}` | price, leader, countdown, bidder count, your seat or queue place |
| `POST /api/auctions/{id}/join` | claim a bidding seat, or join the queue if the auction is full |
| `POST /api/auctions/{id}/leave` | give the seat up, letting the next person in |
| `POST /api/auctions/{id}/heartbeat` | keep the seat from being swept |
| `POST /api/bids` | place a bid over HTTP instead (`{"listingId":42,"amount":"55.50"}`) |
| `GET /api/bids?listingId=42` | bid history for one auction |
| `GET /api/bids/mine` | the logged-in user's bids |

Four rules worth knowing before you touch this code:

- **One winner, always.** Every bid locks the listing row (`SELECT ... FOR UPDATE`) before it
  reads the price, so two bids in the same instant are decided one after the other and the
  second one is correctly refused. Never decide a bid from a price read outside that lock.
- **Late bids give others time to respond.** When less than three minutes remain, a bid sets the
  deadline up to three minutes from acceptance, capped at kickoff.
- **An auction holds 100 bidders** (`AuctionRoomService.MAX_PARTICIPANTS`). Number 101 waits in
  a queue and is let in when a seat frees. Watching is never capped.
- **Auctions close on a timer**, not on a click: `AuctionJobs` runs every two seconds, settles
  anything whose end time has passed, and the settlement (charge the winner, pay the seller,
  move the tickets) is one transaction that either all happens or none of it does.

Amounts travel as JSON **strings**, not numbers. A JSON number goes through a `double`, where
`55.50` becomes `55.499999999999996` and the cent is gone before the server sees it.

Before merging changes to auction rules, reconcile these differences in the project documents:

- The High Level Requirements allow 3–5 minutes. Code Responsibilities calls for three minutes,
  Detailed Design describes a two-minute extension, and the Deployment Document and Testing Plan
  call for a five-minute reset after each accepted bid. The code currently uses the late-bid rule above.
- The Deployment Document and the Testing Plan's listing cases call for one ticket per listing.
  The Technical Specifications show a ticket count, and the code accepts 1–10. The Testing Plan
  also lists 0 and 11 as its invalid quantity cases.
- The High Level Requirements require a card on file before bidding or selling. The Testing Plan
  uses a simulated card. The code currently uses a simulated balance and has no card-on-file check.

Code Responsibilities requires unit, white-box, black-box, and regression tests, plus two reviewers
before merging.

## Running tests

- In Eclipse: right-click `src/test/java` > Run As > JUnit Test.
- Database tests are skipped unless you ask for them. They roll back everything they write, so
  they never leave rows behind: `RUN_DB_TESTS=true mvn test`
- `BidConcurrencyIntegrationTest` is the exception: it has to commit, because two transactions
  cannot race rows neither can see. It creates its own game, users and listing, tags them with
  the run's timestamp, and deletes them in a `finally`.

## How to add code (read before writing your first class)

**A DAO** extends `BaseDAO<YourModel>`, passes its table name and id column to `super(...)`, and
implements `mapRow`. Use the helpers (`queryList`, `queryOne`, `insert`, `update`, `queryLong`)
instead of writing JDBC boilerplate. There's a full example in the `BaseDAO` comment.

**A servlet** extends `BaseApiServlet` and is mapped with `@WebServlet("/api/...")`. Use
`readJson`, `writeJson`, `requireUserId`, and `pathId`. For an expected error, throw
`new ApiException(status, "message the user sees")`.

**Several writes that must all succeed or all fail** (placing a bid, closing an auction) go
inside `Db.inTransaction(conn -> { ... })`, passing `conn` to every DAO call.

**Rules that keep MySQL and Postgres both working:**

- Always use `?` placeholders. Never paste user input into SQL.
- Pass times as `Clock.now()` parameters. Never write `UTC_TIMESTAMP()` or `NOW()` in SQL.
- Write table names exactly as in the schema (`Users`, `Listings`).
- Stick to plain SQL both databases understand. `SELECT ... FOR UPDATE` works on both.
- Store money as `BigDecimal`, never `double`.
- Validate input with `Validator` on the server, even if the frontend already checked.

**To notify a user,** call `NotificationService`. It saves the notification, then pushes it to
the user's bell if they are online and emails them if they are not. The auction code already
does this through `AuctionNotifier`, which `NotificationService` implements. Anything else
(a listing removed by an admin, an auction starting) calls it directly:

```java
NotificationService.getInstance().trySend(sellerId, NotificationType.LISTING_REMOVED, listingId,
        "An admin removed your listing for USC vs UCLA.");
```

**To put the notification bell on a page,** add `<div id="notification-bell"></div>` to its nav
and load `css/bell.css`, `js/api.js` and `js/notifications.js`. `js/api.js` also has the
`api()` fetch helper and the `PAGES` list of page file names.

**Email** (password reset codes, notifications for offline users) prints to the Tomcat console unless `SMTP_HOST`, `SMTP_PORT`,
`SMTP_USERNAME`, `SMTP_PASSWORD` and `SMTP_FROM` are set as environment variables.

**Who is logged in:** `LoginServlet` puts `userId` and `role` in the session, so call
`requireUserId(req)` (401 for guests) or `currentUserId(req)` (null for guests). There is no
separate guest object: a guest is a visitor with no session, and anything that needs an account
answers 401. On the front end, `api()` in `js/api.js` sends a 401 to `login.html?returnTo=<this
page>`, and any element with a `data-logout` attribute works as a Log out button.

| Endpoint | What it does |
|---|---|
| `POST /api/login` `{username, password}` | Logs in. 401 "Invalid username or password" for a wrong password or unknown user (same message on purpose), 429 after 5 failures in 10 minutes |
| `GET /api/login` | `{"loggedIn": false}`, or `loggedIn: true` with userId, username, names, role, verified |
| `POST /api/logout` | Ends the session |

**Git:** work on your own branch (`git checkout -b yourname/feature`) and open a pull request
into `main`. Don't push straight to `main`.

## Production database (Supabase)

For an existing database, apply the queue heartbeat migration before deploying the auction
seat changes. Use [PostgreSQL](db/postgres/migrations/auction-queue-activity.sql) on Supabase
or [MySQL](db/mysql/migrations/auction-queue-activity.sql) locally. Fresh schemas already include it.

One person sets this up once, then shares the connection details privately (never in the repo).

1. Sign in at <https://supabase.com> and create a new project. Pick the US West region and save
   the database password it asks you to choose.
2. In the project, open **SQL Editor** > New query, paste all of `db/postgres/schema.sql`, and
   click **Run**. **Table Editor** should now list 11 tables. The script also turns on Row Level
   Security, which blocks Supabase's public REST API from touching our tables. Our Java backend
   connects with the database password, so it isn't affected. To load the demo data, run
   `db/postgres/sample-data.sql` the same way. The demo password is public in this repo, so
   after deploying, log in as `admin` and change its password.
3. Click **Connect** at the top of the project and copy the **Session pooler** connection details.
   Don't use the Direct connection, which Vercel may not be able to reach. Don't use the
   Transaction pooler either, because it breaks Java prepared statements. Turn them into these
   three values:

   ```
   DB_URL=jdbc:postgresql://<host from Supabase>:5432/postgres?sslmode=require
   DB_USERNAME=postgres.<your project ref>
   DB_PASSWORD=<the database password from step 1>
   ```

4. To test from your laptop, set those three as environment variables in your Tomcat run
   configuration (Run Configurations > Environment) and open `/api/health`. It should say
   `"database":"PostgreSQL"`.
5. In Vercel, add the same three variables plus `PORT=8080` and `DB_POOL_SIZE=3` under Project > Settings >
   Environment Variables.
