package edu.usc.team5.servlet;

import edu.usc.team5.model.User;
import edu.usc.team5.service.SignupService;
import jakarta.servlet.ServletException;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.sql.SQLException;
import java.util.Map;

/** POST /api/signup/request-code {email}; POST /api/signup {firstName,lastName,username,
 * email,password,confirmPassword,code}. GET is not supported; codes never appear in JSON. */
@WebServlet({"/api/signup", "/api/signup/*"})
public class SignupServlet extends BaseApiServlet {
    record CodeRequest(String email) {}
    private final transient SignupService signup;
    public SignupServlet() { this(new SignupService()); }
    SignupServlet(SignupService signup) { this.signup = signup; }

    @Override
    protected void doPost(HttpServletRequest req, HttpServletResponse res) throws ServletException, IOException {
        res.setHeader("Cache-Control", "no-store");
        String route = String.join("/", pathParts(req));
        try {
            if (route.equals("request-code")) {
                signup.requestCode(readJson(req, CodeRequest.class).email());
                writeJson(res, Map.of("message", "Code sent. Check your USC email (or the server console in local demo mode)."));
            } else if (route.isEmpty()) {
                User user = signup.signup(readJson(req, SignupService.SignupRequest.class));
                var session = req.getSession(true);
                req.changeSessionId();
                session.setAttribute(SESSION_USER_ID, user.userId());
                session.setAttribute(SESSION_ROLE, user.role().name());
                writeJson(res, 201, LoginServlet.view(user));
            } else {
                throw new ApiException(404, "Not found");
            }
        } catch (SQLException e) { throw dbError(e); }
    }
}
