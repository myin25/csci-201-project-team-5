package edu.usc.team5.servlet;

import edu.usc.team5.dao.UserDAO;
import edu.usc.team5.model.User;
import edu.usc.team5.service.AuthService;
import jakarta.servlet.ServletException;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

import java.io.IOException;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Logging in, and asking who is logged in. Logging out is {@link LogoutServlet}.
 *
 * <pre>
 * POST /api/login  {"username": "tommy", "password": "..."}
 *      200 {"userId": 2, "username": "tommy", "firstName": "Tommy", "lastName": "Trojan",
 *           "role": "USER", "verified": true}
 *      400 a field is empty, 401 wrong username or password, 429 too many failed tries
 * GET  /api/login
 *      200 {"loggedIn": false} for a guest, or {"loggedIn": true, ...same fields as above}
 * </pre>
 *
 * <p>Pages call GET to decide whether to show "Log in" or the user's name. A guest never needs
 * to call anything: browsing without a session is guest mode, and any endpoint that needs an
 * account answers 401, which js/api.js turns into a trip to the login page.
 */
@WebServlet("/api/login")
public class LoginServlet extends BaseApiServlet {

    record LoginRequest(String username, String password) {}

    private final transient AuthService auth;
    private final transient UserDAO userDao;

    public LoginServlet() {
        this(new AuthService(), new UserDAO());
    }

    LoginServlet(AuthService auth, UserDAO userDao) {
        this.auth = auth;
        this.userDao = userDao;
    }

    @Override
    protected void doPost(HttpServletRequest req, HttpServletResponse res) throws ServletException, IOException {
        LoginRequest body = readJson(req, LoginRequest.class);
        User user;
        try {
            user = auth.login(body.username(), body.password(), req.getRemoteAddr());
        } catch (SQLException e) {
            throw dbError(e);
        }
        HttpSession session = req.getSession(true);
        // New session id on login, so an id someone planted before login (session fixation)
        // is worthless afterwards.
        req.changeSessionId();
        session.setAttribute(SESSION_USER_ID, user.userId());
        session.setAttribute(SESSION_ROLE, user.role().name());
        writeJson(res, view(user));
    }

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse res) throws ServletException, IOException {
        Integer userId = currentUserId(req);
        if (userId == null) {
            writeJson(res, Map.of("loggedIn", false));
            return;
        }
        Optional<User> user;
        try {
            user = userDao.findById(userId);
        } catch (SQLException e) {
            throw dbError(e);
        }
        if (user.isEmpty()) {
            // The account was deleted while this session was open.
            req.getSession().invalidate();
            writeJson(res, Map.of("loggedIn", false));
            return;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("loggedIn", true);
        out.putAll(view(user.get()));
        writeJson(res, out);
    }

    /** What the browser may see about a user. Never the password hash. */
    static Map<String, Object> view(User user) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("userId", user.userId());
        out.put("username", user.username());
        out.put("firstName", user.firstName());
        out.put("lastName", user.lastName());
        out.put("role", user.role().name());
        out.put("verified", user.verified());
        return out;
    }
}
