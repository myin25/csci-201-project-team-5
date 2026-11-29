package edu.usc.team5.servlet;

import edu.usc.team5.model.NotificationType;
import edu.usc.team5.service.NotificationService;
import edu.usc.team5.testing.ServletCall;
import edu.usc.team5.testing.Fakes.FakeEmailService;
import edu.usc.team5.testing.Fakes.FakeNotificationDAO;
import edu.usc.team5.testing.Fakes.FakeUserDAO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class NotificationServletTest {

    private static final int TOMMY = 1;
    private static final int DMITRII = 2;

    private NotificationService service;
    private NotificationServlet servlet;

    @BeforeEach
    void setUp() {
        service = new NotificationService(new FakeNotificationDAO(), new FakeUserDAO(), new FakeEmailService(),
            (userId, json) -> true, Runnable::run, 0);
        servlet = new NotificationServlet(service);
    }

    @Test
    void everyRouteNeedsLogin() throws Exception {
        assertEquals(401, ServletCall.get(servlet, null, null).status());
        assertEquals(401, ServletCall.post(servlet, "/read-all", "", null).status());
        assertEquals(401, ServletCall.post(servlet, "/1/read", "", null).status());
    }

    @Test
    void getUnreadThenMarkOneReadThenAll() throws Exception {
        long first = service.send(TOMMY, NotificationType.OUTBID, 7, "You were outbid.").notificationId();
        service.send(TOMMY, NotificationType.WON, null, "You won!");
        service.send(DMITRII, NotificationType.SOLD, null, "Sold!");

        ServletCall unread = ServletCall.get(servlet, null, TOMMY);
        assertEquals(200, unread.status());
        assertEquals(2, unread.json().get("unreadCount").getAsInt());
        assertEquals(2, unread.json().getAsJsonArray("notifications").size());
        assertEquals("You won!", unread.json().getAsJsonArray("notifications").get(0)
            .getAsJsonObject().get("message").getAsString());

        ServletCall marked = ServletCall.post(servlet, "/" + first + "/read", "", TOMMY);
        assertEquals(200, marked.status());
        assertEquals(1, marked.json().get("unreadCount").getAsInt());

        ServletCall all = ServletCall.getAll(servlet, TOMMY);
        assertEquals(2, all.json().getAsJsonArray("notifications").size());
        assertEquals(1, all.json().get("unreadCount").getAsInt());

        ServletCall readAll = ServletCall.post(servlet, "/read-all", "", TOMMY);
        assertEquals(0, readAll.json().get("unreadCount").getAsInt());
        assertEquals(1, service.countUnread(DMITRII)); // untouched
    }

    @Test
    void cannotMarkAnotherUsersNotificationRead() throws Exception {
        long dmitriis = service.send(DMITRII, NotificationType.SOLD, null, "Sold!").notificationId();
        assertEquals(404, ServletCall.post(servlet, "/" + dmitriis + "/read", "", TOMMY).status());
        assertEquals(1, service.countUnread(DMITRII));
    }

    @Test
    void unknownIdsAndRoutesAre404() throws Exception {
        assertEquals(404, ServletCall.post(servlet, "/9999/read", "", TOMMY).status());
        assertEquals(404, ServletCall.post(servlet, "/abc/read", "", TOMMY).status());
        assertEquals(404, ServletCall.post(servlet, "/1/delete", "", TOMMY).status());
        assertEquals(404, ServletCall.post(servlet, null, "", TOMMY).status());
        assertEquals(404, ServletCall.get(servlet, "/1", TOMMY).status());
    }
}
