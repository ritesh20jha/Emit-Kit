package dev.emitkit.worker.notify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import jakarta.mail.MessagingException;
import jakarta.mail.SendFailedException;
import jakarta.mail.Session;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import java.util.Map;
import java.util.Properties;
import org.eclipse.angus.mail.smtp.SMTPAddressFailedException;
import org.eclipse.angus.mail.smtp.SMTPSendFailedException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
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

  private final JavaMailSender mailSender = mock(JavaMailSender.class);
  private final EmailSender sender =
      new EmailSender(mailSender, mock(TemplateEngine.class), "EmitKit <no-reply@emitkit.local>");

  @BeforeEach
  void newMimeMessages() {
    when(mailSender.createMimeMessage())
        .thenAnswer(invocation -> new MimeMessage(Session.getInstance(new Properties())));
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
  void smtpSendFailedWith5xx_permanent() throws Exception {
    failWith(
        new MailSendException(
            Map.of(
                "message",
                new SMTPSendFailedException(
                    "DATA", 554, "5.7.0 rejected", null, null, null, null))));

    assertPermanent("recipient rejected by the mail server");
  }

  @Test
  void any5xxAmongFailedMessages_permanentEvenWithA4xx() throws Exception {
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

    assertPermanent("recipient rejected by the mail server");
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

    sender.sendHtml(java.util.List.of(RECIPIENT), "subject", "<p>x</p>");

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
  void titleLineBreaks_areReplacedInSubject() throws Exception {
    sender.sendHtml(java.util.List.of(RECIPIENT), "Run failed\r\nBcc: x@evil.test", "<p>x</p>");

    ArgumentCaptor<MimeMessage> sent = ArgumentCaptor.forClass(MimeMessage.class);
    verify(mailSender).send(sent.capture());
    assertThat(sent.getValue().getHeader("Subject"))
        .containsExactly("Run failed  Bcc: x@evil.test");
    assertThat(sent.getValue().getHeader("Bcc")).isNull();
  }

  private static InternetAddress address() throws Exception {
    return new InternetAddress(RECIPIENT);
  }

  private void failWith(RuntimeException failure) {
    org.mockito.Mockito.doThrow(failure).when(mailSender).send(any(MimeMessage.class));
  }

  private void assertPermanent(String message) {
    assertThatThrownBy(() -> sender.sendHtml(java.util.List.of(RECIPIENT), "subject", "<p>x</p>"))
        .isInstanceOf(PermanentSendException.class)
        .hasMessage(message)
        .satisfies(e -> assertThat(e.getMessage()).doesNotContain(RECIPIENT));
  }

  private void assertTransient(String message) {
    assertThatThrownBy(() -> sender.sendHtml(java.util.List.of(RECIPIENT), "subject", "<p>x</p>"))
        .isInstanceOf(TransientSendException.class)
        .hasMessage(message)
        .satisfies(e -> assertThat(e.getMessage()).doesNotContain(RECIPIENT));
  }
}
