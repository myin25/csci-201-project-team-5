package edu.usc.team5.servlet;

import edu.usc.team5.dao.DashboardDAO;
import edu.usc.team5.service.AccountService;
import jakarta.servlet.ServletException;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;
import java.math.BigDecimal;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The account and dashboard API. Every route needs a logged-in user and only ever touches that
 * user's own account: the id comes from the session, never from the request.
 *
 * <pre>
 * GET  /api/account            profile and balance
 * GET  /api/account/dashboard  current bids, current listings, queue status, auction history
 * POST /api/account/username   {"username": "..."}
 * POST /api/account/picture    {"picture": "data:image/jpeg;base64,..."}   ("" removes it)
 * POST /api/account/password   {"currentPassword": "...", "newPassword": "...", "confirmPassword": "..."}
 * POST /api/account/funds      {"action": "add" or "withdraw", "amount": "25.00"}
 * </pre>
 *
 * Every POST answers with the updated profile, so the page can redraw without a second request.
 */
@WebServlet("/api/account/*")
public class AccountServlet extends BaseApiServlet {

    record UsernameRequest(String username) {}
    record PictureRequest(String picture) {}
    record PasswordRequest(String currentPassword, String newPassword, String confirmPassword) {}
    record FundsRequest(String action, String amount) {}

    private final transient AccountService accounts;
    private final transient DashboardDAO dashboard;

    public AccountServlet() {
        this(new AccountService(), new DashboardDAO());
    }

    AccountServlet(AccountService accounts, DashboardDAO dashboard) {
        this.accounts = accounts;
        this.dashboard = dashboard;
    }

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse res) throws ServletException, IOException {
        int userId = requireUserId(req);
        String route = String.join("/", pathParts(req));
        try {
            switch (route) {
                case "" -> writeJson(res, accounts.getProfile(userId));
                case "dashboard" -> writeJson(res, loadDashboard(userId));
                default -> throw new ApiException(404, "Not found");
            }
        } catch (SQLException e) {
            throw dbError(e);
        }
    }

    @Override
    protected void doPost(HttpServletRequest req, HttpServletResponse res) throws ServletException, IOException {
        int userId = requireUserId(req);
        String route = String.join("/", pathParts(req));
        try {
            switch (route) {
                case "username" -> accounts.changeUsername(userId, readJson(req, UsernameRequest.class).username());
                case "picture" -> accounts.changeProfilePicture(userId, readJson(req, PictureRequest.class).picture());
                case "password" -> {
                    PasswordRequest body = readJson(req, PasswordRequest.class);
                    accounts.changePassword(userId, body.currentPassword(), body.newPassword(), body.confirmPassword());
                }
                case "funds" -> changeFunds(userId, readJson(req, FundsRequest.class));
                default -> throw new ApiException(404, "Not found");
            }
            writeJson(res, accounts.getProfile(userId));
        } catch (SQLException e) {
            throw dbError(e);
        }
    }

    private void changeFunds(int userId, FundsRequest body) throws SQLException {
        BigDecimal amount;
        try {
            amount = new BigDecimal(String.valueOf(body.amount()).trim());
        } catch (NumberFormatException e) {
            throw new ApiException(400, "Enter a dollar amount, for example 25.00");
        }
        if ("add".equals(body.action())) {
            accounts.addFunds(userId, amount);
        } else if ("withdraw".equals(body.action())) {
            accounts.withdrawFunds(userId, amount);
        } else {
            throw new ApiException(400, "action must be add or withdraw");
        }
    }

    private Map<String, Object> loadDashboard(int userId) throws SQLException {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("bids", dashboard.getCurrentBids(userId));
        result.put("listings", dashboard.getCurrentListings(userId));
        result.put("queue", dashboard.getQueueStatus(userId));
        result.put("history", dashboard.getAuctionHistory(userId));
        return result;
    }
}
