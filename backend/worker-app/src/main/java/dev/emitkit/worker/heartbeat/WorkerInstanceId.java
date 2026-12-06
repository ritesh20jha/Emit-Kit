package dev.emitkit.worker.heartbeat;

import dev.emitkit.common.id.Ids;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.springframework.stereotype.Component;

/** This worker process's identity: {@code host-ULID}, made once at startup. */
@Component
public final class WorkerInstanceId {

  private final String host;
  private final String value;
  private final Instant startedAt;

  public WorkerInstanceId() {
    this.host = hostName();
    this.value = host + "-" + Ids.newUlid();
    this.startedAt = Instant.now().truncatedTo(ChronoUnit.SECONDS);
  }

  /** The stable id of this process, also the suffix of its heartbeat key. */
  public String value() {
    return value;
  }

  public String host() {
    return host;
  }

  public Instant startedAt() {
    return startedAt;
  }

  private static String hostName() {
    try {
      return InetAddress.getLocalHost().getHostName();
    } catch (UnknownHostException e) {
      return "unknown";
    }
  }
}
