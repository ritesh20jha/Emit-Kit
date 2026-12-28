package dev.emitkit.worker.notify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import jakarta.mail.Address;
import jakarta.mail.MessagingException;
import jakarta.mail.SendFailedException;
import jakarta.mail.Session;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import org.eclipse.angus.mail.smtp.SMTPAddressFailedException;
import org.eclipse.angus.mail.smtp.SMTPSendFailedException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;
import org.springframework.mail.MailAuthenticationException;
import org.springframework.mail.MailParseException;
import org.springframework.mail.MailPreparationException;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.thymeleaf.TemplateEngine;

/**
 * Classifies SMTP failures as the brief sets them. The exceptions are real jakarta and angus
 * objects, the same types JavaMail throws, so the walk over the chain is exercised for real.
 */
class EmailSenderTest {

  private static final String RECIPIENT = "victim@one.test";
  private static final String KEPT = "kept@one.test";

  private final JavaMailSender mailSender = mock(JavaMailSender.class);
  private final EmailSender sender =
      new EmailSender(mailSender, mock(TemplateEngine.class), "EmitKit <no-reply@emitkit.local>");
  private final ListAppender<ILoggingEvent> log = new ListAppender<>();

  @BeforeEach
  void newMimeMessages() {
    when(mailSender.createMimeMessage())
        .thenAnswer(invocation -> new MimeMessage(Session.getInstance(new Properties())));
    log.start();
    senderLogger().addAppender(log);
  }

  @AfterEach
  void detachLog() {
    senderLogger().detachAppender(log);
    log.stop();
  }

  @Test
  void recipientRejectedWith5xx_permanent() throws Exception {
    failWith(
        new MailSendException(
            Map.of(
                "message",
                new SendFailedException(
                    "Invalid Addresses",
                    new SMTPAddressFailedException(
                        address(), "RCPT TO", 550, "5.1.1 <victim@one.test>: user unknown")))));

    assertPermanent("recipient rejected by the mail server");
  }

  @Test
  void recipientRejectedWith4xx_transient() throws Exception {
    failWith(
        new MailSendException(
            Map.of(
                "message",
                new SendFailedException(
                    "Try later",
                    new SMTPAddressFailedException(
                        address(),
                        "RCPT TO",
                        452,
                        "4.5.3 <victim@one.test>: too many recipients")))));

    assertTransient("mail server unavailable");
  }

  @Test
  void rejectionNestedInNextException_permanent() throws Exception {
    // SendFailedException -> MessagingException -> SMTPAddressFailedException (554).
    MessagingException middle =
        new MessagingException(
            "relay", new SMTPAddressFailedException(address(), "RCPT TO", 554, "5.7.1 refused"));
    failWith(new MailSendException(Map.of("message", new SendFailedException("send", middle))));

    assertPermanent("recipient rejected by the mail server");
  }

  @Test
  void dataRefusedWith5xx_permanentWithTheCode() throws Exception {
    failWith(
        new MailSendException(
            Map.of(
                "message",
                new SMTPSendFailedException(
                    "DATA", 554, "5.7.0 rejected", null, null, null, null))));

    assertPermanent("message refused by the mail server (554)");
  }

  @Test
  void mailFromRefusedWith5xx_permanentWithTheCode() throws Exception {
    failWith(
        new MailSendException(
            Map.of(
                "message",
                new SMTPSendFailedException(
                    "MAIL FROM", 553, "5.1.8 sender refused", null, null, null, null))));

    assertPermanent("message refused by the mail server (553)");
  }

  @Test
  void mixedRefusals_notAllFiveXx_transient() throws Exception {
    // R20: recipient refusals are permanent only when every one is 5xx. A 451 among them is not.
    failWith(
        new MailSendException(
            Map.of(
                "first",
                new SendFailedException(
                    "Try later",
                    new SMTPAddressFailedException(address(), "RCPT TO", 451, "4.5.0 deferred")),
                "second",
                new SendFailedException(
                    "Invalid",
                    new SMTPAddressFailedException(address(), "RCPT TO", 550, "5.1.1 unknown")))));

    assertTransient("mail server unavailable");
  }

  @Test
  void goodAccepted_badRefused_finalDot451_transient() throws Exception {
    failWith(new MailSendException(Map.of("message", dataFailure(451, 550))));

    assertTransient("mail server unavailable");
  }

  @Test
  void goodAccepted_badRefused_finalDot421_transient() throws Exception {
    failWith(new MailSendException(Map.of("message", dataFailure(421, 550))));

    assertTransient("mail server unavailable");
  }

  @Test
  void goodAccepted_badRefused_finalDot554_permanentWithTheCode() throws Exception {
    failWith(new MailSendException(Map.of("message", dataFailure(554, 550))));

    assertPermanent("message refused by the mail server (554)");
  }

  @Test
  void goodDeferredAt451_badRefusedAt550_nothingSent_transient() throws Exception {
    InternetAddress kept = new InternetAddress(KEPT);
    SMTPAddressFailedException deferred =
        new SMTPAddressFailedException(kept, "RCPT TO", 451, "4.5.0 deferred");
    deferred.setNextException(
        new SMTPAddressFailedException(address(), "RCPT TO", 550, "5.1.1 unknown"));
    failWith(
        new MailSendException(
            Map.of(
                "message",
                new SendFailedException(
                    "Invalid Addresses",
                    deferred,
                    new Address[0],
                    new Address[0],
                    new Address[] {kept, address()}))));

    assertTransient("mail server unavailable");
  }

  @Test
  void allAddressesRefusedWith5xx_nothingSent_permanentRecipient() throws Exception {
    InternetAddress kept = new InternetAddress(KEPT);
    SMTPAddressFailedException first =
        new SMTPAddressFailedException(kept, "RCPT TO", 550, "5.1.1 unknown");
    first.setNextException(
        new SMTPAddressFailedException(address(), "RCPT TO", 554, "5.7.1 refused"));
    failWith(
        new MailSendException(
            Map.of(
                "message",
                new SendFailedException(
                    "Invalid Addresses",
                    first,
                    new Address[0],
                    new Address[0],
                    new Address[] {kept, address()}))));

    assertPermanent("recipient rejected by the mail server");
  }

  @Test
  void someSent_finalDot451_stillPermanent() throws Exception {
    // R18/R20: once an address has the mail, the code does not matter.
    failWith(new MailSendException(Map.of("message", partialDataFailure(451, 550))));

    assertPermanent("some recipients were rejected by the mail server");
  }

  @Test
  void partialSend_logsTheRefusalCode_not250() throws Exception {
    failWith(partial(550));

    assertPermanent("some recipients were rejected by the mail server");
    assertThat(log.list).isNotEmpty();
    assertThat(log.list)
        .allSatisfy(entry ->
            assertThat(NotificationTestSupport.renderedText(entry))
                .contains("SMTPSendFailedException>SMTPAddressFailedException", "smtpCode=550")
                .doesNotContain("smtpCode=250"));
  }

  @Test
  void partialSend_refusedWith5xx_permanentSomeRecipients() throws Exception {
    // JavaMail with sendpartial: KEPT got the mail, RECIPIENT was refused.
    failWith(partial(550));

    assertPermanent("some recipients were rejected by the mail server");
  }

  @Test
  void partialSend_refusedWith4xx_stillPermanent() throws Exception {
    // R18: once one address has the mail, the failure is permanent whatever the code.
    failWith(partial(452));

    assertPermanent("some recipients were rejected by the mail server");
  }

  @Test
  void nothingSent_refusedWith4xx_transient() throws Exception {
    failWith(
        new MailSendException(
            Map.of(
                "message",
                new SendFailedException(
                    "Try later",
                    new SMTPAddressFailedException(address(), "RCPT TO", 452, "4.5.3 later"),
                    new Address[0],
                    new Address[0],
                    new Address[] {address()}))));

    assertTransient("mail server unavailable");
  }

  @Test
  void connectionFailure_everyMessageFailed_transient() throws Exception {
    // The shape JavaMailSenderImpl throws on a failed connect: every unsent message is in the map.
    failWith(
        new MailSendException(
            "Mail server connection failed",
            new MessagingException("connect"),
            Map.of("message", new MessagingException("connect"))));

    assertTransient("mail server unavailable");
  }

  @Test
  void closeAfterSend_noFailedMessages_treatedAsSent_notResent() throws Exception {
    // JavaMailSenderImpl throws this with an empty failed-message map only when closing the
    // connection fails after every message was handed to the server. Nothing may be retried.
    failWith(
        new MailSendException(
            "Failed to close server connection after message sending",
            new MessagingException("close")));

    sender.sendHtml(List.of(RECIPIENT), "subject", "<p>x</p>");

    verify(mailSender, times(1)).send(any(MimeMessage.class));
  }

  @Test
  void authenticationFailure_permanent_noRetry() throws Exception {
    failWith(new MailAuthenticationException("535 5.7.8 bad credentials for victim@one.test"));

    assertPermanent("SMTP authentication failed");
  }

  @Test
  void parseFailure_permanent() throws Exception {
    failWith(new MailParseException("bad header in victim@one.test"));

    assertPermanent("mail message rejected");
  }

  @Test
  void otherMailFailure_transient() throws Exception {
    failWith(new MailPreparationException("preparation failed"));

    assertTransient("mail server unavailable");
  }

  @Test
  void refusal_logsClassNamesAndCode_neverAnAddressOrMessageText() throws Exception {
    failWith(
        new MailSendException(
            Map.of(
                "message",
                new SendFailedException(
                    "Invalid Addresses",
                    new SMTPAddressFailedException(
                        address(), "RCPT TO", 550, "5.1.1 <victim@one.test>: user unknown")))));

    assertPermanent("recipient rejected by the mail server");

    assertThat(log.list).isNotEmpty();
    assertThat(log.list)
        .allSatisfy(entry ->
            assertThat(NotificationTestSupport.renderedText(entry))
                .doesNotContain(RECIPIENT, "user unknown")
                .contains("SendFailedException>SMTPAddressFailedException")
                .contains("smtpCode=550"));
  }

  @Test
  void refusedMessage_logsTheCode_neverTheCommand() throws Exception {
    failWith(
        new MailSendException(
            Map.of(
                "message",
                new SMTPSendFailedException(
                    "DATA", 554, "5.7.0 rejected " + RECIPIENT, null, null, null, null))));

    assertPermanent("message refused by the mail server (554)");

    assertThat(log.list)
        .allSatisfy(entry ->
            assertThat(NotificationTestSupport.renderedText(entry))
                .doesNotContain(RECIPIENT)
                .contains("smtpCode=554"));
  }

  @Test
  void titleLineBreaks_areReplacedInSubject() throws Exception {
    sender.sendHtml(List.of(RECIPIENT), "Run failed\r\nBcc: x@evil.test", "<p>x</p>");

    ArgumentCaptor<MimeMessage> sent = ArgumentCaptor.forClass(MimeMessage.class);
    verify(mailSender).send(sent.capture());
    assertThat(sent.getValue().getHeader("Subject"))
        .containsExactly("Run failed  Bcc: x@evil.test");
    assertThat(sent.getValue().getHeader("Bcc")).isNull();
  }

  /**
   * The shape JavaMail throws after a real partial send: the top exception is the DATA reply, a 250
   * with KEPT valid and sent, and the refusal of RECIPIENT is chained below it.
   */
  private static MailSendException partial(int refusalCode) throws Exception {
    InternetAddress kept = new InternetAddress(KEPT);
    return new MailSendException(
        Map.of(
            "message",
            new SMTPSendFailedException(
                "DATA",
                250,
                "2.0.0 OK",
                new SMTPAddressFailedException(address(), "RCPT TO", refusalCode, "5.1.1 unknown"),
                new Address[] {kept},
                new Address[0],
                new Address[] {address()})));
  }

  /**
   * A DATA refusal after a RCPT refusal. JavaMail chains the refusal under the DATA reply and
   * clears the valid-sent list, so nothing is counted as sent.
   */
  private static SMTPSendFailedException dataFailure(int dataCode, int refusalCode)
      throws Exception {
    return new SMTPSendFailedException(
        "DATA",
        dataCode,
        "data refused",
        new SMTPAddressFailedException(address(), "RCPT TO", refusalCode, "5.1.1 unknown"),
        new Address[0],
        new Address[0],
        new Address[] {address()});
  }

  /** A DATA refusal with KEPT already sent, so one address has the mail. */
  private static SMTPSendFailedException partialDataFailure(int dataCode, int refusalCode)
      throws Exception {
    InternetAddress kept = new InternetAddress(KEPT);
    return new SMTPSendFailedException(
        "DATA",
        dataCode,
        "data refused",
        new SMTPAddressFailedException(address(), "RCPT TO", refusalCode, "5.1.1 unknown"),
        new Address[] {kept},
        new Address[0],
        new Address[] {address()});
  }

  private static InternetAddress address() throws Exception {
    return new InternetAddress(RECIPIENT);
  }

  private static Logger senderLogger() {
    return (Logger) LoggerFactory.getLogger(EmailSender.class);
  }

  private void failWith(RuntimeException failure) {
    org.mockito.Mockito.doThrow(failure).when(mailSender).send(any(MimeMessage.class));
  }

  private void assertPermanent(String message) {
    assertThatThrownBy(() -> sender.sendHtml(List.of(RECIPIENT), "subject", "<p>x</p>"))
        .isInstanceOf(PermanentSendException.class)
        .hasMessage(message)
        .satisfies(e -> assertThat(e.getMessage()).doesNotContain(RECIPIENT));
  }

  private void assertTransient(String message) {
    assertThatThrownBy(() -> sender.sendHtml(List.of(RECIPIENT), "subject", "<p>x</p>"))
        .isInstanceOf(TransientSendException.class)
        .hasMessage(message)
        .satisfies(e -> assertThat(e.getMessage()).doesNotContain(RECIPIENT));
  }
}
