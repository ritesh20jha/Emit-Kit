package dev.emitkit.worker.notify;

import dev.emitkit.domain.NotificationChannelKind;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
import java.util.List;
import java.util.Map;
import org.eclipse.angus.mail.smtp.SMTPAddressFailedException;
import org.eclipse.angus.mail.smtp.SMTPSendFailedException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.MailAuthenticationException;
import org.springframework.mail.MailException;
import org.springframework.mail.MailParseException;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;

/**
 * Sends notification email through Spring Mail. Failures are classified as the sender contract sets
 * them, with fixed messages: the provider's text quotes addresses, so it never reaches an exception
 * message or a log line.
 */
@Component
public class EmailSender implements NotificationSender {

  /** The Thymeleaf template, under {@code src/main/resources/templates}. */
  static final String TEMPLATE = "notifications/event-email";

  private static final Logger LOG = LoggerFactory.getLogger(EmailSender.class);
  private static final int MAX_CHAIN_DEPTH = 16;

  private final JavaMailSender mailSender;
  private final TemplateEngine templateEngine;
  private final String from;

  public EmailSender(
      JavaMailSender mailSender,
      TemplateEngine templateEngine,
      @Value("${emitkit.worker.notifications.mail-from}") String from) {
    this.mailSender = mailSender;
    this.templateEngine = templateEngine;
    this.from = from;
  }

  @Override
  public NotificationChannelKind kind() {
    return NotificationChannelKind.EMAIL;
  }

  /** Renders the event template and sends one message to all {@code recipients}. */
  @Override
  public void send(NotificationMessage message, String target, List<String> recipients) {
    Context context = new Context();
    context.setVariable("title", message.title());
    context.setVariable("body", message.body());
    context.setVariable("link", message.link());
    sendHtml(recipients, message.title(), templateEngine.process(TEMPLATE, context));
  }

  /**
   * One HTML message to all of {@code to}. CR and LF in the subject become spaces, so a title
   * cannot add a header.
   *
   * @throws PermanentSendException for an authentication failure, a message the server or JavaMail
   *     rejects as malformed, or a recipient the server refuses with a 5xx code
   * @throws TransientSendException for everything else, including connection failures and 4xx
   */
  public void sendHtml(List<String> to, String subject, String html) {
    MimeMessage mime = mailSender.createMimeMessage();
    try {
      MimeMessageHelper helper = new MimeMessageHelper(mime, "UTF-8");
      helper.setFrom(from);
      helper.setTo(to.toArray(String[]::new));
      helper.setSubject(subject.replaceAll("[\\r\\n]", " "));
      helper.setText(html, true);
    } catch (MessagingException e) {
      throw new PermanentSendException("mail message could not be built");
    }
    try {
      mailSender.send(mime);
    } catch (MailAuthenticationException e) {
      throw new PermanentSendException("SMTP authentication failed");
    } catch (MailParseException e) {
      throw new PermanentSendException("mail message rejected");
    } catch (MailSendException e) {
      if (e.getFailedMessages().isEmpty()) {
        // JavaMailSenderImpl throws this with no failed messages only when closing the connection
        // fails after every message was handed to the server. The mail is sent: do not send again.
        LOG.warn(
            "notification email sent, closing the mail connection failed, exception={}",
            e.getClass().getName());
        return;
      }
      throw classify(e);
    } catch (MailException e) {
      throw new TransientSendException("mail server unavailable");
    }
  }

  private static RuntimeException classify(MailSendException e) {
    Map<Object, Exception> failed = e.getFailedMessages();
    for (Exception failure : failed.values()) {
      if (rejectedWith5xx(failure)) {
        return new PermanentSendException("recipient rejected by the mail server");
      }
    }
    return new TransientSendException("mail server unavailable");
  }

  /** Walks the causes and the JavaMail next-exception chain for a 5xx SMTP return code. */
  static boolean rejectedWith5xx(Throwable failure) {
    Throwable current = failure;
    for (int depth = 0; current != null && depth < MAX_CHAIN_DEPTH; depth++) {
      if (current instanceof SMTPAddressFailedException address && is5xx(address.getReturnCode())) {
        return true;
      }
      if (current instanceof SMTPSendFailedException send && is5xx(send.getReturnCode())) {
        return true;
      }
      Throwable next =
          current instanceof MessagingException messaging ? messaging.getNextException() : null;
      current = next != null ? next : current.getCause();
    }
    return false;
  }

  private static boolean is5xx(int returnCode) {
    return returnCode >= 500 && returnCode < 600;
  }
}
