package edu.usc.team5.dao;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Read-only queries for the My Dashboard page: the user's current bids, current listings,
 * queue positions and auction history. Every row is a map that goes straight to JSON, and
 * every row starts with the same listing fields (see {@link #mapRow}).
 *
 * These queries read Listings, Bids, Transactions and AuctionQueue but never write to them.
 */
public class DashboardDAO extends BaseDAO<Map<String, Object>> {

    /** Shared FROM clause: l = the listing, g = its game. */
    private static final String LISTING_COLUMNS =
        "l.listing_id, l.section, l.seat_row, l.quantity, l.starting_price, l.current_price, "
        + "l.highest_bidder_id, l.end_time, l.status, g.opponent, g.game_date";

    /** Each listing the user has bid on, with their own best bid. Takes one ? (the user id). */
    private static final String MY_BIDS =
        "(SELECT listing_id, MAX(amount) AS my_bid FROM Bids WHERE bidder_id = ? GROUP BY listing_id) mine";

    public DashboardDAO() {
        super("Listings", "listing_id");
    }

    /** The listing fields every dashboard row has. */
    @Override
    protected Map<String, Object> mapRow(ResultSet rs) throws SQLException {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("listingId", rs.getInt("listing_id"));
        row.put("gameName", "USC vs " + rs.getString("opponent"));
        row.put("gameDate", getInstant(rs, "game_date"));
        row.put("section", rs.getString("section"));
        row.put("row", rs.getString("seat_row"));
        row.put("quantity", rs.getInt("quantity"));
        row.put("startingPrice", rs.getBigDecimal("starting_price"));
        row.put("currentPrice", rs.getBigDecimal("current_price"));
        row.put("endTime", getInstant(rs, "end_time"));
        row.put("status", rs.getString("status"));
        return row;
    }

    /** Active auctions the user is selling, ending soonest first. */
    public List<Map<String, Object>> getCurrentListings(int userId) throws SQLException {
        try (Connection conn = getConnection()) {
            return getCurrentListings(conn, userId);
        }
    }

    public List<Map<String, Object>> getCurrentListings(Connection conn, int userId) throws SQLException {
        String sql = "SELECT " + LISTING_COLUMNS + ", "
            + "(SELECT COUNT(*) FROM Bids b WHERE b.listing_id = l.listing_id) AS bid_count "
            + "FROM Listings l JOIN Games g ON g.game_id = l.game_id "
            + "WHERE l.seller_id = ? AND l.status = 'ACTIVE' ORDER BY l.end_time";
        return query(conn, sql, rs -> {
            Map<String, Object> row = mapRow(rs);
            row.put("bidCount", rs.getInt("bid_count"));
            row.put("hasBids", getNullableInt(rs, "highest_bidder_id") != null);
            return row;
        }, userId);
    }

    /** Active auctions the user has bid on. "leading" is true if they are the highest bidder. */
    public List<Map<String, Object>> getCurrentBids(int userId) throws SQLException {
        try (Connection conn = getConnection()) {
            return getCurrentBids(conn, userId);
        }
    }

    public List<Map<String, Object>> getCurrentBids(Connection conn, int userId) throws SQLException {
        String sql = "SELECT " + LISTING_COLUMNS + ", mine.my_bid "
            + "FROM " + MY_BIDS + " JOIN Listings l ON l.listing_id = mine.listing_id "
            + "JOIN Games g ON g.game_id = l.game_id "
            + "WHERE l.status = 'ACTIVE' ORDER BY l.end_time";
        return query(conn, sql, rs -> {
            Map<String, Object> row = mapRow(rs);
            Integer leader = getNullableInt(rs, "highest_bidder_id");
            row.put("myBid", rs.getBigDecimal("my_bid"));
            row.put("leading", leader != null && leader == userId);
            return row;
        }, userId);
    }

    /** Active auctions where the user is waiting in line for one of the 100 bidder spots. */
    public List<Map<String, Object>> getQueueStatus(int userId) throws SQLException {
        try (Connection conn = getConnection()) {
            return getQueueStatus(conn, userId);
        }
    }

    public List<Map<String, Object>> getQueueStatus(Connection conn, int userId) throws SQLException {
        String sql = "SELECT " + LISTING_COLUMNS + ", q.position, q.joined_at "
            + "FROM AuctionQueue q JOIN Listings l ON l.listing_id = q.listing_id "
            + "JOIN Games g ON g.game_id = l.game_id "
            + "WHERE q.user_id = ? AND q.status = 'WAITING' AND l.status = 'ACTIVE' ORDER BY q.position";
        return query(conn, sql, rs -> {
            Map<String, Object> row = mapRow(rs);
            row.put("position", rs.getInt("position"));
            row.put("joinedAt", getInstant(rs, "joined_at"));
            return row;
        }, userId);
    }

    /**
     * Finished auctions the user took part in, newest first. Each row has an "outcome":
     * WON (bought the tickets), SOLD (their listing sold), LOST (bid but did not win),
     * UNSOLD (their listing ended with no sale).
     */
    public List<Map<String, Object>> getAuctionHistory(int userId) throws SQLException {
        try (Connection conn = getConnection()) {
            return getAuctionHistory(conn, userId);
        }
    }

    public List<Map<String, Object>> getAuctionHistory(Connection conn, int userId) throws SQLException {
        List<Map<String, Object>> rows = new ArrayList<>();

        // WON and SOLD: a completed transaction transferred the ticket.
        rows.addAll(query(conn,
            "SELECT " + LISTING_COLUMNS + ", t.buyer_id, t.amount, t.payment_status, t.created_at "
            + "FROM Transactions t JOIN Listings l ON l.listing_id = t.listing_id "
            + "JOIN Games g ON g.game_id = l.game_id WHERE t.payment_status = 'COMPLETED' "
            + "AND (t.buyer_id = ? OR t.seller_id = ?)",
            rs -> historyRow(rs, rs.getInt("buyer_id") == userId ? "WON" : "SOLD",
                rs.getBigDecimal("amount"), rs.getString("payment_status"), getInstant(rs, "created_at")),
            userId, userId));

        // LOST: bid on a listing that is no longer active, and did not buy it
        rows.addAll(query(conn,
            "SELECT " + LISTING_COLUMNS + ", mine.my_bid "
            + "FROM " + MY_BIDS + " JOIN Listings l ON l.listing_id = mine.listing_id "
            + "JOIN Games g ON g.game_id = l.game_id WHERE l.status <> 'ACTIVE' "
            + "AND NOT EXISTS (SELECT 1 FROM Transactions t WHERE t.listing_id = l.listing_id "
            + "AND t.buyer_id = ? AND t.payment_status = 'COMPLETED')",
            rs -> historyRow(rs, "LOST", rs.getBigDecimal("my_bid"), null, getInstant(rs, "end_time")),
            userId, userId));

        // UNSOLD: the user's own listing ended without a sale
        rows.addAll(query(conn,
            "SELECT " + LISTING_COLUMNS + " FROM Listings l JOIN Games g ON g.game_id = l.game_id "
            + "WHERE l.seller_id = ? AND l.status <> 'ACTIVE' "
            + "AND NOT EXISTS (SELECT 1 FROM Transactions t WHERE t.listing_id = l.listing_id "
            + "AND t.payment_status = 'COMPLETED')",
            rs -> historyRow(rs, "UNSOLD", null, null, getInstant(rs, "end_time")),
            userId));

        rows.sort(Comparator.comparing((Map<String, Object> row) -> (Instant) row.get("date")).reversed());
        return rows;
    }

    private Map<String, Object> historyRow(ResultSet rs, String outcome, BigDecimal amount,
                                           String paymentStatus, Instant date) throws SQLException {
        Map<String, Object> row = mapRow(rs);
        row.put("outcome", outcome);
        row.put("amount", amount);
        row.put("paymentStatus", paymentStatus);
        row.put("date", date);
        return row;
    }
}
