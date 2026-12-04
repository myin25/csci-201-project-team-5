package edu.usc.team5.servlet;

import edu.usc.team5.dao.DashboardDAO;
import edu.usc.team5.service.AccountService;
import edu.usc.team5.testing.ServletCall;
import edu.usc.team5.testing.Fakes.FakeUserDAO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mindrot.jbcrypt.BCrypt;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Black box tests of AccountServlet: send a request, check the status and JSON that come back. */
class AccountServletTest {

    /** A dashboard with one row in each section. */
    private static class FakeDashboardDAO extends DashboardDAO {
        boolean failing;

        private List<Map<String, Object>> one(String section) throws SQLException {
            if (failing) {
                throw new SQLException("Table 'ticket_auction.Listings' doesn't exist");
            }
            return List.of(Map.of("listingId", 5, "gameName", "USC vs UCLA", "section", section));
        }

        @Override public List<Map<String, Object>> getCurrentBids(int userId) throws SQLException { return one("bids"); }
        @Override public List<Map<String, Object>> getCurrentListings(int userId) throws SQLException { return one("listings"); }
        @Override public List<Map<String, Object>> getQueueStatus(int userId) throws SQLException { return one("queue"); }
        @Override public List<Map<String, Object>> getAuctionHistory(int userId) throws SQLException { return one("history"); }
    }

    private FakeUserDAO users;
    private FakeDashboardDAO dashboard;
    private AccountServlet servlet;
    private int tommy;
    private int dmitrii;

    @BeforeEach
    void setUp() {
        users = new FakeUserDAO();
        dashboard = new FakeDashboardDAO();
        servlet = new AccountServlet(new AccountService(users), dashboard) {
            @Override
            public void log(String message, Throwable t) { /* keep test output quiet */ }
        };
        tommy = users.add("tommy", "Password1", "100.00");
        dmitrii = users.add("dmitrii", "Password1", "20.00");
    }

    @Test
    void everyRouteNeedsLogin() throws Exception {
        ServletCall profile = ServletCall.get(servlet, null, null);
        assertEquals(401, profile.status());
        assertEquals("Please log in first", profile.error());
        assertEquals(401, ServletCall.get(servlet, "/dashboard", null).status());
        assertEquals(401, ServletCall.post(servlet, "/funds", "{\"action\":\"add\",\"amount\":\"5\"}", null).status());
        assertEquals(401, ServletCall.post(servlet, "/username", "{\"username\":\"hacker\"}", null).status());
        assertEquals(new BigDecimal("100.00"), users.get(tommy).balance());
    }

    @Test
    void getAccountReturnsProfileWithoutPasswordHash() throws Exception {
        for (String path : new String[] { null, "/" }) {
            ServletCall reply = ServletCall.get(servlet, path, tommy);
            assertEquals(200, reply.status());
            assertEquals("tommy", reply.json().get("username").getAsString());
            assertEquals("tommy@usc.edu", reply.json().get("email").getAsString());
            assertEquals(new BigDecimal("100.00"), reply.json().get("balance").getAsBigDecimal());
            assertFalse(reply.text().contains("$2a$"));
            assertFalse(reply.text().toLowerCase().contains("hash"));
        }
    }

    @Test
    void dashboardHasAllFourSections() throws Exception {
        ServletCall reply = ServletCall.get(servlet, "/dashboard", tommy);
        assertEquals(200, reply.status());
        for (String section : new String[] { "bids", "listings", "queue", "history" }) {
            assertEquals(section, reply.json().getAsJsonArray(section).get(0).getAsJsonObject()
                .get("section").getAsString());
        }
    }

    @Test
    void addAndWithdrawFunds() throws Exception {
        ServletCall added = ServletCall.post(servlet, "/funds", "{\"action\":\"add\",\"amount\":\"25.50\"}", tommy);
        assertEquals(200, added.status());
        assertEquals(new BigDecimal("125.50"), added.json().get("balance").getAsBigDecimal());

        // amount may also arrive as a JSON number
        ServletCall withdrawn = ServletCall.post(servlet, "/funds", "{\"action\":\"withdraw\",\"amount\":25.5}", tommy);
        assertEquals(new BigDecimal("100.00"), withdrawn.json().get("balance").getAsBigDecimal());

        ServletCall tooMuch = ServletCall.post(servlet, "/funds", "{\"action\":\"withdraw\",\"amount\":\"100.01\"}", tommy);
        assertEquals(400, tooMuch.status());
        assertTrue(tooMuch.error().contains("$100.00"));
    }

    @Test
    void badFundsRequestsAre400NotServerErrors() throws Exception {
        String[] bodies = {
            "{\"action\":\"add\",\"amount\":\"abc\"}",
            "{\"action\":\"add\"}",
            "{\"action\":\"add\",\"amount\":\"-5\"}",
            "{\"action\":\"add\",\"amount\":\"1e9\"}",
            "{\"action\":\"add\",\"amount\":\"NaN\"}",
            "{\"action\":\"steal\",\"amount\":\"5\"}",
            "{\"amount\":\"5\"}",
            "{\"action\":\"add\",\"amount\":{\"nested\":1}}",
            "this is not json",
            "[1,2,3]",
            ""
        };
        for (String body : bodies) {
            assertEquals(400, ServletCall.post(servlet, "/funds", body, tommy).status());
        }
        assertEquals(new BigDecimal("100.00"), users.get(tommy).balance());
    }

    @Test
    void aUserIdInTheRequestBodyIsIgnored() throws Exception {
        // Tommy tries to rename Dmitrii by sending Dmitrii's id
        String body = "{\"userId\":" + dmitrii + ",\"id\":" + dmitrii + ",\"username\":\"hacked\"}";
        assertEquals(200, ServletCall.post(servlet, "/username", body, tommy).status());
        assertEquals("dmitrii", users.get(dmitrii).username());
        assertEquals("hacked", users.get(tommy).username());
    }

    @Test
    void aRoleInTheRequestBodyCannotMakeSomeoneAnAdmin() throws Exception {
        // Testing Plan, Users.updateAccount: changing your own role to admin must not work
        String body = "{\"username\":\"tommy2\",\"role\":\"ADMIN\"}";
        ServletCall call = ServletCall.post(servlet, "/username", body, tommy);
        assertEquals(200, call.status());
        assertEquals("USER", call.json().get("role").getAsString());
        assertEquals(edu.usc.team5.model.User.Role.USER, users.get(tommy).role());
    }

    @Test
    void changePasswordThroughTheServlet() throws Exception {
        String body = "{\"currentPassword\":\"Password1\",\"newPassword\":\"NewPassword2\",\"confirmPassword\":\"NewPassword2\"}";
        assertEquals(200, ServletCall.post(servlet, "/password", body, tommy).status());
        assertTrue(BCrypt.checkpw("NewPassword2", users.get(tommy).passwordHash()));

        ServletCall again = ServletCall.post(servlet, "/password", body, tommy); // the old password is no longer right
        assertEquals(400, again.status());
        assertEquals("Current password is incorrect", again.error());
    }

    @Test
    void setAndRemoveProfilePicture() throws Exception {
        ServletCall set = ServletCall.post(servlet, "/picture", "{\"picture\":\"data:image/png;base64,AAAA\"}", tommy);
        assertEquals("data:image/png;base64,AAAA", set.json().get("profilePicUrl").getAsString());
        ServletCall removed = ServletCall.post(servlet, "/picture", "{\"picture\":\"\"}", tommy);
        assertFalse(removed.json().has("profilePicUrl"));
        assertEquals(400, ServletCall.post(servlet, "/picture", "{\"picture\":\"http://x/y.png\"}", tommy).status());
    }

    @Test
    void takenUsernameIs409AndUnknownRouteIs404() throws Exception {
        assertEquals(409, ServletCall.post(servlet, "/username", "{\"username\":\"dmitrii\"}", tommy).status());
        assertEquals(404, ServletCall.post(servlet, "/delete-everything", "{}", tommy).status());
        assertEquals(404, ServletCall.get(servlet, "/nope", tommy).status());
        assertEquals(404, ServletCall.get(servlet, "/dashboard/extra", tommy).status());
    }

    @Test
    void databaseFailureIsAGeneric500WithNoSqlDetails() throws Exception {
        dashboard.failing = true;
        ServletCall reply = ServletCall.get(servlet, "/dashboard", tommy);
        assertEquals(500, reply.status());
        assertEquals("Something went wrong", reply.error());
        assertFalse(reply.text().contains("ticket_auction"));

        users.failing = true;
        assertEquals(500, ServletCall.post(servlet, "/funds", "{\"action\":\"add\",\"amount\":\"5\"}", tommy).status());
    }
}
