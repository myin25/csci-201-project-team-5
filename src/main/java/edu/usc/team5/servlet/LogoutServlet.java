package edu.usc.team5.servlet;

import jakarta.servlet.ServletException;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

import java.io.IOException;
import java.util.Map;

/**
 * <pre>
 * POST /api/logout
 *      200 {"message": "Logged out"}, even if nobody was logged in
 * </pre>
 *
 * POST rather than GET, so a link or image on another site cannot log the user out.
 */
@WebServlet("/api/logout")
public class LogoutServlet extends BaseApiServlet {

    @Override
    protected void doPost(HttpServletRequest req, HttpServletResponse res) throws ServletException, IOException {
        HttpSession session = req.getSession(false);
        if (session != null) {
            session.invalidate();
        }
        writeJson(res, Map.of("message", "Logged out"));
    }
}
