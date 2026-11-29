-- USC Ticket Auction: demo data for local development (MySQL 8)
-- Run after db/mysql/schema.sql. Safe to re-run: it empties every table first.
--
-- Dates are relative to when you run it (games 10-31 days out, auctions ending in
-- 30 minutes to 5 days), so the demo never goes stale. Re-run it whenever the
-- demo auctions have ended.
--
-- Every demo account's password is: Trojans2026!
--
--   username     role    notes
--   admin        ADMIN   can cancel listings and add games
--   tommy        USER    seller of most listings; already sold one and had one expire
--   hecuba       USER    currently winning listing 1; sells listing 3
--   traveler     USER    outbid on listing 1; won listing 6 earlier
--   newstudent   USER    NOT verified, so cannot bid or sell (tests the guard)
--
-- The Postgres copy for Supabase is db/postgres/sample-data.sql; keep the two in sync.

USE ticket_auction;

SET FOREIGN_KEY_CHECKS = 0;
TRUNCATE TABLE AuctionParticipants;
TRUNCATE TABLE AuctionQueue;
TRUNCATE TABLE Tickets;
TRUNCATE TABLE Notifications;
TRUNCATE TABLE Transactions;
TRUNCATE TABLE Bids;
TRUNCATE TABLE Listings;
TRUNCATE TABLE Games;
TRUNCATE TABLE LoginAttempts;
TRUNCATE TABLE EmailVerifications;
TRUNCATE TABLE Users;
SET FOREIGN_KEY_CHECKS = 1;

-- Users (ids 1-5). Balances reflect the completed sale of listing 6 below ($70).
INSERT INTO Users (username, email, password_hash, first_name, last_name, is_verified, role, balance, created_at) VALUES
  ('admin',      'admin.demo@usc.edu', '$2a$10$8Q1WBAHmPHHZEWDWyVjHceKw9pB2ecpiutcFwt9rDy4JS2r9o8N22', 'Ada',    'Admin',    TRUE,  'ADMIN', 1000.00, UTC_TIMESTAMP() - INTERVAL 30 DAY),
  ('tommy',      'ttrojan@usc.edu',    '$2a$10$8Q1WBAHmPHHZEWDWyVjHceKw9pB2ecpiutcFwt9rDy4JS2r9o8N22', 'Tommy',  'Trojan',   TRUE,  'USER',  1070.00, UTC_TIMESTAMP() - INTERVAL 20 DAY),
  ('hecuba',     'hbidder@usc.edu',    '$2a$10$8Q1WBAHmPHHZEWDWyVjHceKw9pB2ecpiutcFwt9rDy4JS2r9o8N22', 'Hecuba', 'Bidder',   TRUE,  'USER',  1000.00, UTC_TIMESTAMP() - INTERVAL 15 DAY),
  ('traveler',   'tdemo@usc.edu',      '$2a$10$8Q1WBAHmPHHZEWDWyVjHceKw9pB2ecpiutcFwt9rDy4JS2r9o8N22', 'Trav',   'Eler',     TRUE,  'USER',   930.00, UTC_TIMESTAMP() - INTERVAL 12 DAY),
  ('newstudent', 'nverify@usc.edu',    '$2a$10$8Q1WBAHmPHHZEWDWyVjHceKw9pB2ecpiutcFwt9rDy4JS2r9o8N22', 'Nora',   'Newcomer', FALSE, 'USER',  1000.00, UTC_TIMESTAMP() - INTERVAL 1 DAY);

-- Games (ids 1-5). Game 5 is in the past, so the calendar and search should hide it.
INSERT INTO Games (opponent, game_date, location, description) VALUES
  ('UCLA',       UTC_TIMESTAMP() + INTERVAL 10 DAY, 'LA Memorial Coliseum', 'Rivalry game for the Victory Bell'),
  ('Notre Dame', UTC_TIMESTAMP() + INTERVAL 17 DAY, 'LA Memorial Coliseum', 'Jeweled Shillelagh game'),
  ('Oregon',     UTC_TIMESTAMP() + INTERVAL 24 DAY, 'LA Memorial Coliseum', NULL),
  ('Washington', UTC_TIMESTAMP() + INTERVAL 31 DAY, 'LA Memorial Coliseum', NULL),
  ('Stanford',   UTC_TIMESTAMP() - INTERVAL 7 DAY,  'LA Memorial Coliseum', 'Already played');

-- Listings (ids 1-7)
--   1-5 ACTIVE with different end times (30 min to 5 days) for countdown and filter testing
--   1   has bidding history; hecuba leads at $55, traveler was outbid
--   2   ends in 30 minutes with no bids: watch AuctionCloser expire it
--   6   SOLD to traveler for $70 (has a transaction and transferred tickets)
--   7   EXPIRED with no bids (tickets returned to tommy)
INSERT INTO Listings (seller_id, game_id, section, seat_row, quantity, starting_price, current_price, highest_bidder_id, start_time, end_time, status) VALUES
  (2, 1, '112', '20', 2, 40.00, 55.00, 3,    UTC_TIMESTAMP() - INTERVAL 1 DAY,  UTC_TIMESTAMP() + INTERVAL 2 HOUR,    'ACTIVE'),
  (2, 1, '205', '8',  4, 25.00, 25.00, NULL, UTC_TIMESTAMP() - INTERVAL 3 HOUR, UTC_TIMESTAMP() + INTERVAL 30 MINUTE, 'ACTIVE'),
  (3, 2, '18',  '30', 1, 80.00, 80.00, NULL, UTC_TIMESTAMP() - INTERVAL 2 HOUR, UTC_TIMESTAMP() + INTERVAL 5 DAY,     'ACTIVE'),
  (2, 3, '101', '5',  2, 60.00, 60.00, NULL, UTC_TIMESTAMP() - INTERVAL 1 HOUR, UTC_TIMESTAMP() + INTERVAL 6 HOUR,    'ACTIVE'),
  (2, 4, '27',  '41', 3, 30.00, 30.00, NULL, UTC_TIMESTAMP() - INTERVAL 1 HOUR, UTC_TIMESTAMP() + INTERVAL 20 HOUR,   'ACTIVE'),
  (2, 1, '110', '12', 2, 50.00, 70.00, 4,    UTC_TIMESTAMP() - INTERVAL 4 DAY,  UTC_TIMESTAMP() - INTERVAL 1 DAY,     'SOLD'),
  (2, 2, '9',   '3',  1, 90.00, 90.00, NULL, UTC_TIMESTAMP() - INTERVAL 5 DAY,  UTC_TIMESTAMP() - INTERVAL 2 DAY,     'EXPIRED');

-- Bids: each one at least $1.00 above the previous price
INSERT INTO Bids (listing_id, bidder_id, amount, created_at) VALUES
  (1, 4, 45.00, UTC_TIMESTAMP(3) - INTERVAL 20 HOUR),
  (1, 3, 50.00, UTC_TIMESTAMP(3) - INTERVAL 10 HOUR),
  (1, 4, 51.00, UTC_TIMESTAMP(3) - INTERVAL 6 HOUR),
  (1, 3, 55.00, UTC_TIMESTAMP(3) - INTERVAL 1 HOUR),
  (6, 4, 70.00, UTC_TIMESTAMP(3) - INTERVAL 2 DAY);

INSERT INTO Transactions (listing_id, buyer_id, seller_id, amount, payment_status, created_at) VALUES
  (6, 4, 2, 70.00, 'COMPLETED', UTC_TIMESTAMP() - INTERVAL 1 DAY);

-- One Tickets row per seat
INSERT INTO Tickets (listing_id, owner_id, status) VALUES
  (1, 2, 'LISTED'), (1, 2, 'LISTED'),
  (2, 2, 'LISTED'), (2, 2, 'LISTED'), (2, 2, 'LISTED'), (2, 2, 'LISTED'),
  (3, 3, 'LISTED'),
  (4, 2, 'LISTED'), (4, 2, 'LISTED'),
  (5, 2, 'LISTED'), (5, 2, 'LISTED'), (5, 2, 'LISTED'),
  (6, 4, 'TRANSFERRED'), (6, 4, 'TRANSFERRED'),
  (7, 2, 'RETURNED');

INSERT INTO Notifications (user_id, message, type, is_read, created_at) VALUES
  (4, 'You were outbid on UCLA, Section 112 Row 20. Current bid: $55.00', 'OUTBID',  FALSE, UTC_TIMESTAMP() - INTERVAL 1 HOUR),
  (4, 'You won UCLA, Section 110 Row 12 for $70.00',                      'WON',     TRUE,  UTC_TIMESTAMP() - INTERVAL 1 DAY),
  (2, 'Your UCLA, Section 110 Row 12 tickets sold for $70.00',            'SOLD',    TRUE,  UTC_TIMESTAMP() - INTERVAL 1 DAY),
  (2, 'Your Notre Dame, Section 9 Row 3 listing ended with no bids',      'EXPIRED', FALSE, UTC_TIMESTAMP() - INTERVAL 2 DAY);
