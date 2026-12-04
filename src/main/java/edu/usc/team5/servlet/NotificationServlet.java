package edu.usc.team5.servlet;

import edu.usc.team5.service.NotificationService;
import jakarta.servlet.ServletException;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The notification bell's API. Needs a logged-in user.
 *
 * <pre>
 * GET  /api/notifications            unread notifications and the unread count
 * GET  /api/notifications?all=true   the 50 newest, read and unread
 * POST /api/notifications/42/read    mark notification 42 read
 * POST /api/notifications/read-all   mark all read
 * </pre>
 *
 * Both POSTs answer {"unreadCount": n}.
 */
@WebServlet("/api/notifications/*")
public class NotificationServlet extends BaseApiServlet {

    private static final int RECENT_LIMIT = 50;

    private final transient NotificationService notifications;

    public NotificationServlet() {
        this(NotificationService.getInstance());
    }

    NotificationServlet(NotificationService notifications) {
        this.notifications = notifications;
    }

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse res) throws ServletException, IOException {
        int userId = requireUserId(req);
        if (pathParts(req).length != 0) {
            throw new ApiException(404, "Not found");
        }
        boolean all = "true".equals(req.getParameter("all"));
        try {
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("unreadCount", notifications.countUnread(userId));
            result.put("notifications", all
                ? notifications.getRecent(userId, RECENT_LIMIT)
                : notifications.getUnread(userId));
            writeJson(res, result);
        } catch (SQLException e) {
            throw dbError(e);
        }
    }

    @Override
    protected void doPost(HttpServletRequest req, HttpServletResponse res) throws ServletException, IOException {
        int userId = requireUserId(req);
        String[] parts = pathParts(req);
        try {
            if (parts.length == 1 && parts[0].equals("read-all")) {
                notifications.markAllRead(userId);
            } else if (parts.length == 2 && parts[1].equals("read")) {
                if (!notifications.markRead(pathId(req, 0), userId)) {
                    throw new ApiException(404, "Notification not found");
                }
            } else {
                throw new ApiException(404, "Not found");
            }
            writeJson(res, Map.of("unreadCount", notifications.countUnread(userId)));
        } catch (SQLException e) {
            throw dbError(e);
        }
    }
}
