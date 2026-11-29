package edu.usc.team5.service;

import jakarta.mail.Authenticator;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.PasswordAuthentication;
import jakarta.mail.Session;
import jakarta.mail.Transport;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;

import java.util.Properties;

/**
 * Sends plain-text email through an SMTP account (for example Gmail with an app password).
 *
 * Settings come from environment variables: SMTP_HOST, SMTP_PORT (default 587), SMTP_USERNAME,
 * SMTP_PASSWORD, and SMTP_FROM (default: the username). If SMTP_HOST is not set, nothing is
 * sent and the email is printed to the server console instead, so the team and the grader can
 * read verification and reset codes without an email account.
 */
public class EmailService {

    private final Session session;
    private final String from;

    public EmailService() {
        String host = System.getenv("SMTP_HOST");
        if (host == null || host.isBlank()) {
            this.session = null;
            this.from = null;
            return;
        }
        String username = System.getenv("SMTP_USERNAME");
        String password = System.getenv("SMTP_PASSWORD");
        String configuredFrom = System.getenv("SMTP_FROM");
        Properties props = new Properties();
        props.put("mail.smtp.host", host);
        props.put("mail.smtp.port", System.getenv().getOrDefault("SMTP_PORT", "587"));
        props.put("mail.smtp.auth", "true");
        props.put("mail.smtp.starttls.enable", "true");
        props.put("mail.smtp.connectiontimeout", "10000");
        props.put("mail.smtp.timeout", "10000");
        this.session = Session.getInstance(props, new Authenticator() {
            @Override
            protected PasswordAuthentication getPasswordAuthentication() {
                return new PasswordAuthentication(username, password);
            }
        });
        this.from = (configuredFrom == null || configuredFrom.isBlank()) ? username : configuredFrom;
    }

    /** Sends one email. Throws if the SMTP server refuses it or cannot be reached. */
    public void send(String toAddress, String subject, String body) throws MessagingException {
        if (session == null) {
            System.out.println("[email not configured] To: " + toAddress + " | " + subject + " | " + body);
            return;
        }
        MimeMessage message = new MimeMessage(session);
        message.setFrom(new InternetAddress(from));
        message.setRecipient(Message.RecipientType.TO, new InternetAddress(toAddress));
        message.setSubject(subject);
        message.setText(body);
        Transport.send(message);
    }
}
