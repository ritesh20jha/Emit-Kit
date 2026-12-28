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
   * Decides the outcome of a failed send, in the order R20 sets. The failed messages are walked
   * first, and all their chains are read together.
   *
   * <ol>
   *   <li>Some address already got the mail: permanent, whatever the code (R18).
   *   <li>Else the first SMTPSendFailedException in the chains decides: a 5xx code (MAIL FROM or
   *       DATA refused) is permanent; anything else, including 4xx and a dropped connection, is
   *       transient. Its refusals below it are not read, since JavaMail chains them under a later
   *       DATA failure.
   *   <li>Else the recipient refusals decide: permanent only when every one of them is 5xx.
   *   <li>Anything else is transient.
   * </ol>
   */
  private static RuntimeException classify(MailSendException e) {
    boolean someSent = false;
    OptionalInt sendFailure = OptionalInt.empty();
    List<SMTPAddressFailedException> refusals = new ArrayList<>();
    for (Exception failure : e.getFailedMessages().values()) {
      logFailure(failure);
      List<Throwable> chain = chain(failure);
      someSent |= chain.stream().anyMatch(EmailSender::someAddressSent);
      if (sendFailure.isEmpty()) {
        sendFailure =
            chain.stream()
                .filter(SMTPSendFailedException.class::isInstance)
                .mapToInt(t -> ((SMTPSendFailedException) t).getReturnCode())
                .findFirst();
      }
      chain.stream()
          .filter(SMTPAddressFailedException.class::isInstance)
          .map(SMTPAddressFailedException.class::cast)
          .forEach(refusals::add);
    }
    if (someSent) {
      return new PermanentSendException("some recipients were rejected by the mail server");
    }
    if (sendFailure.isPresent()) {
      int code = sendFailure.getAsInt();
      if (is5xx(code)) {
        return new PermanentSendException("message refused by the mail server (" + code + ")");
      }
      return new TransientSendException("mail server unavailable");
    }
    if (!refusals.isEmpty()
        && refusals.stream().allMatch(refusal -> is5xx(refusal.getReturnCode()))) {
      return new PermanentSendException("recipient rejected by the mail server");
    }
    return new TransientSendException("mail server unavailable");
  }

  /**
   * One WARN line: the class names down the chain and the first SMTP error code (400 or above), if
   * any. A successful code such as the 250 of a partial send is not an error, so it is skipped.
   */
  private static void logFailure(Throwable failure) {
    List<Throwable> chain = chain(failure);
    String names =
        chain.stream().map(t -> t.getClass().getSimpleName()).collect(Collectors.joining(">"));
    String code =
        chain.stream()
            .mapToInt(EmailSender::smtpReturnCode)
            .filter(c -> c >= 400)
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

  /** A permanent SMTP answer: 500 and above. A dropped connection has no code (-1). */
  private static boolean is5xx(int returnCode) {
    return returnCode >= 500;
  }
}
