package dev.emitkit.worker.notify;

import dev.emitkit.domain.NotificationChannelKind;
import jakarta.mail.MessagingException;
import jakarta.mail.SendFailedException;
import jakarta.mail.internet.MimeMessage;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalInt;
import java.util.stream.Collectors;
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
 * message or a log line. A log line carries the class names down the failure chain and the SMTP
 * return code, nothing else.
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
   * <p>A send in which some recipients got the mail and others were refused is permanent (R18): the
   * refused ones are not retried, and the others are never sent a copy.
   *
   * @throws PermanentSendException for an authentication failure, a message the server or JavaMail
   *     rejects as malformed, a partial send, or a 5xx refusal of the recipient or the message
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
      logFailure(e);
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
      logFailure(e);
      throw new TransientSendException("mail server unavailable");
    }
  }

  /**
   * Decides the outcome of a failed send from the failed messages. Any address that already got the
   * mail makes the failure permanent, whatever the code (R18). Otherwise a 5xx answer to a
   * recipient is permanent, then a 5xx answer to the message itself (MAIL FROM or DATA). Anything
   * else is transient.
   */
  private static RuntimeException classify(MailSendException e) {
    boolean someSent = false;
    boolean recipientRefused = false;
    OptionalInt messageRefused = OptionalInt.empty();
    for (Exception failure : e.getFailedMessages().values()) {
      logFailure(failure);
      List<Throwable> chain = chain(failure);
      someSent |= chain.stream().anyMatch(EmailSender::someAddressSent);
      recipientRefused |=
          chain.stream()
              .anyMatch(t -> t instanceof SMTPAddressFailedException a && is5xx(a.getReturnCode()));
      if (messageRefused.isEmpty()) {
        messageRefused =
            chain.stream()
                .filter(t -> t instanceof SMTPSendFailedException s && is5xx(s.getReturnCode()))
                .mapToInt(t -> ((SMTPSendFailedException) t).getReturnCode())
                .findFirst();
      }
    }
    if (someSent) {
      return new PermanentSendException("some recipients were rejected by the mail server");
    }
    if (recipientRefused) {
      return new PermanentSendException("recipient rejected by the mail server");
    }
    if (messageRefused.isPresent()) {
      return new PermanentSendException(
          "message refused by the mail server (" + messageRefused.getAsInt() + ")");
    }
    return new TransientSendException("mail server unavailable");
  }

  /** One WARN line: the class names down the chain and the first SMTP return code, if any. */
  private static void logFailure(Throwable failure) {
    List<Throwable> chain = chain(failure);
    String names =
        chain.stream().map(t -> t.getClass().getSimpleName()).collect(Collectors.joining(">"));
    String code =
        chain.stream()
            .mapToInt(EmailSender::smtpReturnCode)
            .filter(c -> c > 0)
            .mapToObj(String::valueOf)
            .findFirst()
            .orElse("none");
    LOG.warn("notification email failed, chain={}, smtpCode={}", names, code);
  }

  /**
   * The failure and what it wraps, in order: the JavaMail next exception when there is one, else
   * the cause. Depth is capped, so a cycle cannot loop.
   */
  static List<Throwable> chain(Throwable failure) {
    List<Throwable> chain = new ArrayList<>();
    Throwable current = failure;
    while (current != null && chain.size() < MAX_CHAIN_DEPTH) {
      chain.add(current);
      Throwable next =
          current instanceof MessagingException messaging ? messaging.getNextException() : null;
      current = next != null ? next : current.getCause();
    }
    return chain;
  }

  private static boolean someAddressSent(Throwable t) {
    return t instanceof SendFailedException sent
        && sent.getValidSentAddresses() != null
        && sent.getValidSentAddresses().length > 0;
  }

  private static int smtpReturnCode(Throwable t) {
    if (t instanceof SMTPAddressFailedException address) {
      return address.getReturnCode();
    }
    if (t instanceof SMTPSendFailedException send) {
      return send.getReturnCode();
    }
    return -1;
  }

  private static boolean is5xx(int returnCode) {
    return returnCode >= 500 && returnCode < 600;
  }
}
