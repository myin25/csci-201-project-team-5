package edu.usc.team5.servlet;

import edu.usc.team5.service.PasswordResetService;
import jakarta.servlet.ServletException;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;
import java.sql.SQLException;
import java.util.Map;

/**
 * "Forgot password". No login needed, since the user cannot log in.
 *
 * <pre>
 * POST /api/password-reset/request  {"email": "..."}
 *      Always answers the same way, whether or not the email has an account.
 * POST /api/password-reset/confirm  {"email": "...", "code": "123456",
 *                                    "newPassword": "...", "confirmPassword": "..."}
 * </pre>
 */
@WebServlet("/api/password-reset/*")
public class PasswordResetServlet extends BaseApiServlet {

    record ResetRequest(String email) {}
    record ConfirmRequest(String email, String code, String newPassword, String confirmPassword) {}

    private final transient PasswordResetService resets;

    public PasswordResetServlet() {
        this(new PasswordResetService());
    }

    PasswordResetServlet(PasswordResetService resets) {
        this.resets = resets;
    }

    @Override
    protected void doPost(HttpServletRequest req, HttpServletResponse res) throws ServletException, IOException {
        String route = String.join("/", pathParts(req));
        try {
            switch (route) {
                case "request" -> {
                    resets.requestReset(readJson(req, ResetRequest.class).email());
                    writeJson(res, Map.of("message", "If that email has an account, a reset code is on its way."));
                }
                case "confirm" -> {
                    ConfirmRequest body = readJson(req, ConfirmRequest.class);
                    resets.confirmReset(body.email(), body.code(), body.newPassword(), body.confirmPassword());
                    writeJson(res, Map.of("message", "Password updated. You can log in now."));
                }
                default -> throw new ApiException(404, "Not found");
            }
        } catch (SQLException e) {
            throw dbError(e);
        }
    }
}
