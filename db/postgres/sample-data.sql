-- USC Ticket Auction: demo data for Supabase (PostgreSQL)
-- Paste into the Supabase SQL Editor after db/postgres/schema.sql and click Run.
-- Safe to re-run: it empties every table and restarts the ids at 1.
--
-- Same rows as db/mysql/sample-data.sql (generated from it); keep the two in sync.
-- Dates are relative to when you run it, so re-run it whenever the demo auctions have ended.
--
-- Every demo account's password is: Trojans2026!
-- This file is public in our repo, so anyone can read that password. After loading it on
-- the deployed site, log in as admin and change its password (or delete the admin row).
--
--   username     role    notes
--   admin        ADMIN   can cancel listings and add games
--   tommy        USER    seller of most listings; already sold one and had one expire
--   hecuba       USER    currently winning listing 1; sells listing 3
--   traveler     USER    outbid on listing 1; won listing 6 earlier
--   newstudent   USER    NOT verified, so cannot bid or sell (tests the guard)

-- Work in UTC so LOCALTIMESTAMP is the current UTC time, matching how every timestamp is stored
SET TIME ZONE 'UTC';

TRUNCATE TABLE auctionparticipants, auctionqueue, tickets, notifications, transactions,
               bids, listings, games, loginattempts, emailverifications, users
               RESTART IDENTITY CASCADE;

-- Users (ids 1-5). Balances reflect the completed sale of listing 6 below ($70).
INSERT INTO Users (username, email, password_hash, first_name, last_name, is_verified, role, balance, created_at) VALUES
  ('admin',      'admin.demo@usc.edu', '$2a$10$8Q1WBAHmPHHZEWDWyVjHceKw9pB2ecpiutcFwt9rDy4JS2r9o8N22', 'Ada',    'Admin',    TRUE,  'ADMIN', 1000.00, LOCALTIMESTAMP - INTERVAL '30 days'),
  ('tommy',      'ttrojan@usc.edu',    '$2a$10$8Q1WBAHmPHHZEWDWyVjHceKw9pB2ecpiutcFwt9rDy4JS2r9o8N22', 'Tommy',  'Trojan',   TRUE,  'USER',  1070.00, LOCALTIMESTAMP - INTERVAL '20 days'),
  ('hecuba',     'hbidder@usc.edu',    '$2a$10$8Q1WBAHmPHHZEWDWyVjHceKw9pB2ecpiutcFwt9rDy4JS2r9o8N22', 'Hecuba', 'Bidder',   TRUE,  'USER',  1000.00, LOCALTIMESTAMP - INTERVAL '15 days'),
  ('traveler',   'tdemo@usc.edu',      '$2a$10$8Q1WBAHmPHHZEWDWyVjHceKw9pB2ecpiutcFwt9rDy4JS2r9o8N22', 'Trav',   'Eler',     TRUE,  'USER',   930.00, LOCALTIMESTAMP - INTERVAL '12 days'),
  ('newstudent', 'nverify@usc.edu',    '$2a$10$8Q1WBAHmPHHZEWDWyVjHceKw9pB2ecpiutcFwt9rDy4JS2r9o8N22', 'Nora',   'Newcomer', FALSE, 'USER',  1000.00, LOCALTIMESTAMP - INTERVAL '1 day');

-- Games (ids 1-5). Game 5 is in the past, so the calendar and search should hide it.
INSERT INTO Games (opponent, game_date, location, description) VALUES
  ('UCLA',       LOCALTIMESTAMP + INTERVAL '10 days', 'LA Memorial Coliseum', 'Rivalry game for the Victory Bell'),
  ('Notre Dame', LOCALTIMESTAMP + INTERVAL '17 days', 'LA Memorial Coliseum', 'Jeweled Shillelagh game'),
  ('Oregon',     LOCALTIMESTAMP + INTERVAL '24 days', 'LA Memorial Coliseum', NULL),
  ('Washington', LOCALTIMESTAMP + INTERVAL '31 days', 'LA Memorial Coliseum', NULL),
  ('Stanford',   LOCALTIMESTAMP - INTERVAL '7 days',  'LA Memorial Coliseum', 'Already played');

-- Listings (ids 1-7)
--   1-5 ACTIVE with different end times (30 min to 5 days) for countdown and filter testing
--   1   has bidding history; hecuba leads at $55, traveler was outbid
--   2   ends in 30 minutes with no bids: watch AuctionCloser expire it
--   6   SOLD to traveler for $70 (has a transaction and transferred tickets)
--   7   EXPIRED with no bids (tickets returned to tommy)
INSERT INTO Listings (seller_id, game_id, section, seat_row, quantity, starting_price, current_price, highest_bidder_id, start_time, end_time, status) VALUES
  (2, 1, '112', '20', 2, 40.00, 55.00, 3,    LOCALTIMESTAMP - INTERVAL '1 day',  LOCALTIMESTAMP + INTERVAL '2 hours',    'ACTIVE'),
  (2, 1, '205', '8',  4, 25.00, 25.00, NULL, LOCALTIMESTAMP - INTERVAL '3 hours', LOCALTIMESTAMP + INTERVAL '30 minutes', 'ACTIVE'),
  (3, 2, '18',  '30', 1, 80.00, 80.00, NULL, LOCALTIMESTAMP - INTERVAL '2 hours', LOCALTIMESTAMP + INTERVAL '5 days',     'ACTIVE'),
  (2, 3, '101', '5',  2, 60.00, 60.00, NULL, LOCALTIMESTAMP - INTERVAL '1 hour', LOCALTIMESTAMP + INTERVAL '6 hours',    'ACTIVE'),
  (2, 4, '27',  '41', 3, 30.00, 30.00, NULL, LOCALTIMESTAMP - INTERVAL '1 hour', LOCALTIMESTAMP + INTERVAL '20 hours',   'ACTIVE'),
  (2, 1, '110', '12', 2, 50.00, 70.00, 4,    LOCALTIMESTAMP - INTERVAL '4 days',  LOCALTIMESTAMP - INTERVAL '1 day',     'SOLD'),
  (2, 2, '9',   '3',  1, 90.00, 90.00, NULL, LOCALTIMESTAMP - INTERVAL '5 days',  LOCALTIMESTAMP - INTERVAL '2 days',     'EXPIRED');

-- Bids: each one at least $1.00 above the previous price
INSERT INTO Bids (listing_id, bidder_id, amount, created_at) VALUES
  (1, 4, 45.00, LOCALTIMESTAMP - INTERVAL '20 hours'),
  (1, 3, 50.00, LOCALTIMESTAMP - INTERVAL '10 hours'),
  (1, 4, 51.00, LOCALTIMESTAMP - INTERVAL '6 hours'),
  (1, 3, 55.00, LOCALTIMESTAMP - INTERVAL '1 hour'),
  (6, 4, 70.00, LOCALTIMESTAMP - INTERVAL '2 days');

INSERT INTO Transactions (listing_id, buyer_id, seller_id, amount, payment_status, created_at) VALUES
  (6, 4, 2, 70.00, 'COMPLETED', LOCALTIMESTAMP - INTERVAL '1 day');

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
  (4, 'You were outbid on UCLA, Section 112 Row 20. Current bid: $55.00', 'OUTBID',  FALSE, LOCALTIMESTAMP - INTERVAL '1 hour'),
  (4, 'You won UCLA, Section 110 Row 12 for $70.00',                      'WON',     TRUE,  LOCALTIMESTAMP - INTERVAL '1 day'),
  (2, 'Your UCLA, Section 110 Row 12 tickets sold for $70.00',            'SOLD',    TRUE,  LOCALTIMESTAMP - INTERVAL '1 day'),
  (2, 'Your Notre Dame, Section 9 Row 3 listing ended with no bids',      'EXPIRED', FALSE, LOCALTIMESTAMP - INTERVAL '2 days');
