package dev.emitkit.api.notifications;

import dev.emitkit.api.notifications.FeedMessages.FeedFrame;
import dev.emitkit.api.notifications.FeedMessages.NotificationItem;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter.SseEventBuilder;

/**
 * Streams a user's feed state: one {@code feed} frame on connect, then one per change, plus a
 * heartbeat comment while idle. Each frame carries the unread count and the newest row across the
 * user's organizations.
 */
@Service
public class FeedStreamService {

  private static final Logger LOG = LoggerFactory.getLogger(FeedStreamService.class);

  private final NotificationFeedService feed;
  private final FeedSubscriber subscriber;
  private final Duration heartbeat;
  private final Duration timeout;
  private final ScheduledExecutorService timers =
      Executors.newSingleThreadScheduledExecutor(
          Thread.ofPlatform().daemon().name("feed-timer").factory());

  public FeedStreamService(
      NotificationFeedService feed,
      FeedSubscriber subscriber,
      @Value("${emitkit.feed.heartbeat:15s}") Duration heartbeat,
      @Value("${emitkit.feed.timeout:30m}") Duration timeout) {
    this.feed = feed;
    this.subscriber = subscriber;
    this.heartbeat = heartbeat;
    this.timeout = timeout;
  }

  @PreDestroy
  void shutdown() {
    timers.shutdownNow();
  }

  /** A live stream of the user's feed state. */
  public SseEmitter stream(String userId) {
    return new Stream(userId).open();
  }

  /**
   * One open stream. Its sequence counter and writes are touched only on {@link #serial}, so frames
   * never interleave and seq rises. Other threads just queue work or close.
   */
  private final class Stream {

    private final String userId;
    private final SseEmitter emitter = new SseEmitter(timeout.toMillis());

    /** One step at a time, in the order queued: a thread per stream, which ends with the stream. */
    private final ExecutorService serial =
        Executors.newSingleThreadExecutor(Thread.ofVirtual().name("feed-stream").factory());

    private final AtomicReference<Runnable> unsubscribe = new AtomicReference<>();
    private volatile boolean finished;
    private volatile @Nullable ScheduledFuture<?> beat;

    /** The last seq sent. Read and written only on {@link #serial}. */
    private long lastSeq;

    Stream(String userId) {
      this.userId = userId;
    }

    SseEmitter open() {
      emitter.onCompletion(this::close);
      emitter.onTimeout(emitter::complete); // not an error response
      emitter.onError(error -> close());
      submit(this::start);
      return emitter;
    }

    private void start() {
      try {
        // Subscribe before the first read, so a change that lands in between is not missed.
        Runnable remover = subscriber.subscribe(userId, this::onChange);
        unsubscribe.set(remover);
        if (finished) {
          runRemover();
        }
        sendState();
        if (!finished) {
          ScheduledFuture<?> ticks =
              timers.scheduleAtFixedRate(
                  () -> submit(this::tick),
                  heartbeat.toMillis(),
                  heartbeat.toMillis(),
                  TimeUnit.MILLISECONDS);
          beat = ticks;
          if (finished) {
            ticks.cancel(false);
          }
        }
      } catch (RuntimeException e) {
        LOG.warn("feed stream could not start, userId={}", userId, e);
        close();
        emitter.complete();
      }
    }

    /** Redis dispatch thread: queues a state frame. */
    private void onChange() {
      submit(this::sendState);
    }

    /** Queues a step. Once the stream has closed, a step queued late is dropped. */
    private void submit(Runnable step) {
      try {
        serial.execute(step);
      } catch (RejectedExecutionException closed) {
        // The stream has ended, so there is nothing left to do.
      }
    }

    /** Reads the user's state and sends it as a feed frame with the next seq. */
    private void sendState() {
      if (finished) {
        return;
      }
      FeedFrame frame;
      try {
        long unread = feed.unreadCount(userId);
        NotificationItem latest = feed.latest(userId).map(NotificationItem::of).orElse(null);
        lastSeq = Math.max(System.currentTimeMillis(), lastSeq + 1);
        frame = new FeedFrame(lastSeq, unread, latest);
      } catch (RuntimeException e) {
        // A failed read ends the stream; the client reconnects and gets a fresh first frame.
        LOG.warn("feed state could not be read, userId={}", userId, e);
        close();
        emitter.complete();
        return;
      }
      write(
          SseEmitter.event()
              .id(String.valueOf(frame.seq()))
              .name("feed")
              .data(frame, MediaType.APPLICATION_JSON));
    }

    /** Heartbeat: a comment line, so the client sees the connection is alive. */
    private void tick() {
      if (!finished) {
        write(SseEmitter.event().comment("heartbeat"));
      }
    }

    /** Writes one event. A failed write means the client has gone, so the stream closes. */
    private boolean write(SseEventBuilder event) {
      try {
        emitter.send(event);
        return true;
      } catch (IOException | IllegalStateException e) {
        close();
        return false;
      }
    }

    /** Stops the heartbeat and removes the Redis listener. Safe from any thread, and repeatable. */
    private void close() {
      finished = true;
      serial.shutdown();
      ScheduledFuture<?> ticks = beat;
      if (ticks != null) {
        ticks.cancel(false);
      }
      runRemover();
    }

    private void runRemover() {
      Runnable remover = unsubscribe.getAndSet(null);
      if (remover != null) {
        remover.run();
      }
    }
  }
}
