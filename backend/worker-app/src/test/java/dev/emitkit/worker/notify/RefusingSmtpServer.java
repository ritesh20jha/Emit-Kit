package dev.emitkit.worker.notify;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;

/**
 * A plain SMTP server for one test. It accepts every recipient except those listed as refused,
 * which get a 550, and it records the accepted recipients of each message that reaches DATA.
 * GreenMail accepts every recipient, so it cannot model a refusal.
 */
final class RefusingSmtpServer implements AutoCloseable {

  private final ServerSocket server;
  private final Set<String> refused;
  private final List<List<String>> deliveries = new CopyOnWriteArrayList<>();
  private final Queue<String> finalDotAnswers = new ConcurrentLinkedQueue<>();

  RefusingSmtpServer(Set<String> refused) throws IOException {
    this.refused =
        refused.stream()
            .map(address -> address.toLowerCase(Locale.ROOT))
            .collect(Collectors.toUnmodifiableSet());
    this.server = new ServerSocket(0);
    Thread.ofPlatform().daemon().start(this::acceptLoop);
  }

  int port() {
    return server.getLocalPort();
  }

  /**
   * Makes the next message's final answer, the reply to the dot after its body, this line instead
   * of 250. Each call answers one message. The message is then not recorded as delivered.
   */
  void answerNextFinalDot(String reply) {
    finalDotAnswers.add(reply);
  }

  /** One entry per message that reached DATA: the recipients it was accepted for. */
  List<List<String>> deliveries() {
    return List.copyOf(deliveries);
  }

  @Override
  public void close() throws IOException {
    server.close();
  }

  private void acceptLoop() {
    while (!server.isClosed()) {
      try (Socket socket = server.accept()) {
        socket.setSoTimeout(10_000);
        session(socket);
      } catch (IOException e) {
        // Closed, or the client dropped the connection: the next client is served.
      }
    }
  }

  private void session(Socket socket) throws IOException {
    BufferedReader in =
        new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
    Writer out = new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8);
    reply(out, "220 localhost ESMTP");
    List<String> accepted = new ArrayList<>();
    String line;
    while ((line = in.readLine()) != null) {
      String upper = line.toUpperCase(Locale.ROOT);
      if (upper.startsWith("EHLO") || upper.startsWith("HELO")) {
        reply(out, "250 localhost");
      } else if (upper.startsWith("MAIL FROM:")) {
        accepted.clear();
        reply(out, "250 OK");
      } else if (upper.startsWith("RCPT TO:")) {
        int open = line.indexOf('<');
        int close = line.indexOf('>');
        if (open < 0 || close < open) {
          reply(out, "501 bad recipient");
          continue;
        }
        String address = line.substring(open + 1, close);
        if (refused.contains(address.toLowerCase(Locale.ROOT))) {
          reply(out, "550 5.1.1 user unknown");
        } else {
          accepted.add(address);
          reply(out, "250 OK");
        }
      } else if (upper.equals("DATA")) {
        if (accepted.isEmpty()) {
          reply(out, "554 no valid recipients");
          continue;
        }
        reply(out, "354 end data with <CRLF>.<CRLF>");
        String body;
        do {
          body = in.readLine();
        } while (body != null && !body.equals("."));
        if (body == null) {
          return;
        }
        String answer = finalDotAnswers.poll();
        if (answer != null) {
          // The server refuses the message after the body: nothing is recorded as delivered.
          reply(out, answer);
          continue;
        }
        deliveries.add(List.copyOf(accepted));
        reply(out, "250 OK queued");
      } else if (upper.equals("RSET") || upper.equals("NOOP")) {
        reply(out, "250 OK");
      } else if (upper.equals("QUIT")) {
        reply(out, "221 bye");
        return;
      } else {
        reply(out, "502 not implemented");
      }
    }
  }

  private static void reply(Writer out, String line) throws IOException {
    out.write(line + "\r\n");
    out.flush();
  }
}
