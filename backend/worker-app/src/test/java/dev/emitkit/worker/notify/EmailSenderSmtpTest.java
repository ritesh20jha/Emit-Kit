package dev.emitkit.worker.notify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.thymeleaf.TemplateEngine;

/**
 * The sender against a real SMTP conversation: a real JavaMailSenderImpl with sendpartial on,
 * talking to {@link RefusingSmtpServer}. Each test checks what the server accepted, so a copy sent
 * to a refused address, or sent twice, shows up here.
 */
class EmailSenderSmtpTest {

  private static final String KEPT = "kept@one.test";
  private static final String KEPT_TWO = "kept2@two.test";
  private static final String REFUSED = "refused@two.test";

  private RefusingSmtpServer smtp;
  private EmailSender sender;

  @BeforeEach
  void startServer() throws Exception {
    smtp = new RefusingSmtpServer(Set.of(REFUSED));
    JavaMailSenderImpl mail = new JavaMailSenderImpl();
    mail.setHost("localhost");
    mail.setPort(smtp.port());
    mail.getJavaMailProperties().put("mail.smtp.starttls.enable", "false");
    mail.getJavaMailProperties().put("mail.smtp.sendpartial", "true");
    mail.getJavaMailProperties().put("mail.smtp.connectiontimeout", "5000");
    mail.getJavaMailProperties().put("mail.smtp.timeout", "5000");
    mail.getJavaMailProperties().put("mail.smtp.writetimeout", "5000");
    sender = new EmailSender(mail, mock(TemplateEngine.class), "EmitKit <no-reply@emitkit.local>");
  }

  @AfterEach
  void stopServer() throws Exception {
    smtp.close();
  }

  @Test
  void refusedRecipient_othersGetOneMail_permanent() {
    assertThatThrownBy(
            () -> sender.sendHtml(List.of(KEPT, REFUSED, KEPT_TWO), "subject", "<p>x</p>"))
        .isInstanceOf(PermanentSendException.class)
        .hasMessage("some recipients were rejected by the mail server");

    assertThat(smtp.deliveries()).containsExactly(List.of(KEPT, KEPT_TWO));
  }

  @Test
  void refusedRecipient_finalDot451First_transient_thenTheGoodAddressGetsExactlyOneMail() {
    smtp.answerNextFinalDot("451 4.3.0 try again later");

    assertThatThrownBy(() -> sender.sendHtml(List.of(KEPT, REFUSED), "subject", "<p>x</p>"))
        .isInstanceOf(TransientSendException.class)
        .hasMessage("mail server unavailable");
    // The server refused the message after the body, so nothing was delivered.
    assertThat(smtp.deliveries()).isEmpty();

    // The retry sends the same job again. The refused address is refused again, and the good one is
    // accepted: it has its only copy from this send.
    assertThatThrownBy(() -> sender.sendHtml(List.of(KEPT, REFUSED), "subject", "<p>x</p>"))
        .isInstanceOf(PermanentSendException.class)
        .hasMessage("some recipients were rejected by the mail server");
    assertThat(smtp.deliveries()).containsExactly(List.of(KEPT));
  }

  @Test
  void refusedRecipient_finalDot554_permanentWithTheCode_nothingDelivered() {
    smtp.answerNextFinalDot("554 5.7.0 message rejected");

    assertThatThrownBy(() -> sender.sendHtml(List.of(KEPT, REFUSED), "subject", "<p>x</p>"))
        .isInstanceOf(PermanentSendException.class)
        .hasMessage("message refused by the mail server (554)");
    assertThat(smtp.deliveries()).isEmpty();
  }
}
