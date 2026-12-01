package com.minet.sacco.service;

import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

@Service
public class EmailNotificationService {

    private static final Logger logger = LoggerFactory.getLogger(EmailNotificationService.class);

    private final JavaMailSender mailSender;
    
    @Value("${spring.mail.from:no_reply@minet.co.ke}")
    private String fromEmail;
    
    @Value("${spring.mail.from-name:Minet SACCO}")
    private String fromName;

    @Value("${app.frontend.url:http://localhost:3000}")
    private String frontendUrl;

    public EmailNotificationService(JavaMailSender mailSender) {
        this.mailSender = mailSender;
    }

    /**
     * Send notification email asynchronously with retry capability
     * - Retries up to 3 times if email sending fails
     * - Waits 2 seconds between retries, with exponential backoff
     * - Non-blocking: returns immediately, email sends in background thread
     */
    @Async("taskExecutor")
    public void sendNotificationEmail(String toEmail, String subject, String notificationMessage, String notificationType) {
        int maxAttempts = 3;
        int delayMs = 2000;
        
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            try {
                logger.debug("📧 Sending notification email to {}: {} (Attempt {}/{})", toEmail, subject, attempt, maxAttempts);
                
                // Validate email address
                if (toEmail == null || toEmail.trim().isEmpty()) {
                    logger.warn("⚠️  Cannot send email: recipient email is empty");
                    return;
                }
                
                String htmlContent = buildEmailTemplate(subject, notificationMessage, notificationType);
                sendHtmlEmail(toEmail, subject, htmlContent);
                logger.info("✅ Email sent successfully to: {}", toEmail);
                return; // Success - exit
            } catch (Exception e) {
                logger.error("❌ Attempt {}/{} failed to send email to {}: {} | Subject: {}", 
                    attempt, maxAttempts, toEmail, e.getMessage(), subject);
                
                if (attempt < maxAttempts) {
                    try {
                        // Exponential backoff: 2s, 4s, 8s
                        long waitTime = delayMs * (long) Math.pow(2, attempt - 1);
                        logger.info("⏳ Retrying in {} ms...", waitTime);
                        Thread.sleep(waitTime);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        logger.error("❌ Interrupted while waiting for retry: {}", ie.getMessage());
                        return;
                    }
                }
            }
        }
        
        logger.error("❌ Failed to send email to {} after {} attempts", toEmail, maxAttempts);
    }

    /**
     * Send HTML email
     */
    private void sendHtmlEmail(String to, String subject, String htmlContent) throws MessagingException, java.io.UnsupportedEncodingException {
        MimeMessage message = mailSender.createMimeMessage();
        MimeMessageHelper helper = new MimeMessageHelper(message, true, "UTF-8");
        
        helper.setFrom(fromEmail, fromName);
        helper.setTo(to);
        helper.setSubject(subject);
        helper.setText(htmlContent, true);
        
        mailSender.send(message);
    }

    /**
     * The notification email. Built with tables and inline styles, which Gmail and Outlook display reliably
     * (they drop SVG icons, flex layouts and most style sheet rules).
     * Values are put in with replace(), so a "%" in a message cannot break the email.
     */
    private String buildEmailTemplate(String title, String message, String type) {
        String timestamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("d MMMM yyyy 'at' h:mm a"));
        String template = """
            <!DOCTYPE html>
            <html lang="en">
            <head>
            <meta charset="UTF-8">
            <meta name="viewport" content="width=device-width, initial-scale=1.0">
            <title>{{TITLE}}</title>
            </head>
            <body style="margin:0; padding:0; background-color:#f3f4f6;">
            <table role="presentation" width="100%" cellpadding="0" cellspacing="0" border="0" style="background-color:#f3f4f6;">
            <tr><td align="center" style="padding:24px 12px;">
              <table role="presentation" width="100%" cellpadding="0" cellspacing="0" border="0" style="max-width:560px; background-color:#ffffff; border:1px solid #e5e7eb; border-radius:10px; overflow:hidden; font-family:'Segoe UI',Helvetica,Arial,sans-serif;">
                <tr>
                  <td style="background-color:#c81e1e; padding:20px 28px;">
                    <div style="color:#ffffff; font-size:20px; font-weight:700; letter-spacing:0.5px;">MINET SACCO</div>
                  </td>
                </tr>
                <tr>
                  <td style="padding:28px 28px 0 28px;">
                    <div style="color:#b91c1c; font-size:13px; font-weight:600;">{{TYPE}}</div>
                    <h1 style="margin:6px 0 16px 0; color:#111827; font-size:21px; line-height:1.35; font-weight:600;">{{TITLE}}</h1>
                    <div style="color:#374151; font-size:15px; line-height:1.65;">{{MESSAGE}}</div>
                  </td>
                </tr>
                <tr>
                  <td style="padding:24px 28px 28px 28px;">
                    <table role="presentation" cellpadding="0" cellspacing="0" border="0">
                      <tr>
                        <td bgcolor="#c81e1e" style="border-radius:6px;">
                          <a href="{{URL}}" style="display:inline-block; padding:12px 24px; font-size:15px; font-weight:600; color:#ffffff !important; text-decoration:none;"><span style="color:#ffffff;">View in dashboard</span></a>
                        </td>
                      </tr>
                    </table>
                  </td>
                </tr>
                <tr>
                  <td style="padding:16px 28px 20px 28px; border-top:1px solid #e5e7eb; color:#6b7280; font-size:12px; line-height:1.6;">
                    Sent {{TIME}}.<br>
                    This is an automated message from the Minet SACCO Management System. For help, email
                    <a href="mailto:support@minet.co.ke" style="color:#b91c1c;">support@minet.co.ke</a>.
                  </td>
                </tr>
              </table>
              <div style="font-family:'Segoe UI',Helvetica,Arial,sans-serif; color:#9ca3af; font-size:11px; padding-top:12px;">&copy; {{YEAR}} Minet SACCO</div>
            </td></tr>
            </table>
            </body>
            </html>
            """;
        return template
                .replace("{{TITLE}}", title == null ? "Notification" : title)
                .replace("{{TYPE}}", formatType(type))
                .replace("{{TIME}}", timestamp)
                .replace("{{URL}}", frontendUrl)
                .replace("{{YEAR}}", String.valueOf(java.time.Year.now().getValue()))
                .replace("{{MESSAGE}}", message == null ? "" : message); // last, so its text is never treated as a placeholder
    }

    /** LOAN_FINANCIALS_UPDATED becomes "Loan financials updated". */
    private String formatType(String type) {
        if (type == null || type.isBlank()) return "Notification";
        String words = type.replace('_', ' ').trim().toLowerCase();
        return Character.toUpperCase(words.charAt(0)) + words.substring(1);
    }

    /**
     * Send test email with beautiful template
     */
    @Async("taskExecutor")
    public void sendTestEmail(String toEmail) {
        try {
            logger.info("🧪 Sending test email to: {}", toEmail);
            
            if (toEmail == null || toEmail.trim().isEmpty()) {
                logger.warn("⚠️  Cannot send test email: recipient email is empty");
                return;
            }
            
            String subject = "Welcome to Minet SACCO - Test Notification";
            String message = """
                <p>Hello!</p>
                <p>This is a <strong>test notification</strong> from the Minet SACCO Management System.</p>
                <p>Our email notification system is now active and ready to keep you updated with:</p>
                <ul style="color: #4b5563; line-height: 1.8;">
                    <li>✅ Loan application updates and approvals</li>
                    <li>✅ Deposit and withdrawal confirmations</li>
                    <li>✅ Payment reminders and receipts</li>
                    <li>✅ Account activity notifications</li>
                    <li>✅ Important system announcements</li>
                </ul>
                <p>If you received this email, it means our notification system is working perfectly!</p>
                """;
            
            String htmlContent = buildEmailTemplate(subject, message, "SYSTEM_TEST");
            sendHtmlEmail(toEmail, subject, htmlContent);
            logger.info("✅ Test email sent successfully to: {}", toEmail);
        } catch (Exception e) {
            logger.error("❌ Failed to send test email to {}: {}", toEmail, e.getMessage(), e);
            throw new RuntimeException("Test email delivery failed: " + e.getMessage(), e);
        }
    }

    /**
     * Test SMTP connection and validate email configuration
     */
    public boolean testSmtpConnection() {
        try {
            logger.info("🔍 Testing SMTP connection...");
            
            // Cast to JavaMailSenderImpl to access testConnection method
            if (mailSender instanceof JavaMailSenderImpl mailSenderImpl) {
                mailSenderImpl.testConnection();
                logger.info("✅ SMTP connection test successful! Email service is operational.");
                return true;
            } else {
                logger.error("❌ Cannot test connection - mailSender is not JavaMailSenderImpl");
                return false;
            }
        } catch (Exception e) {
            logger.error("❌ SMTP connection test FAILED: {} | Error: {}", e.getClass().getSimpleName(), e.getMessage());
            return false;
        }
    }
    
    /**
     * Check if email service is properly configured and ready
     */
    public boolean isEmailConfigured() {
        return mailSender != null;
    }
}
