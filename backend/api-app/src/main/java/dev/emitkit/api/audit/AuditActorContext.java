package dev.emitkit.api.audit;

import dev.emitkit.domain.AuditActorType;
import java.util.ArrayDeque;
import java.util.Deque;
import org.jspecify.annotations.Nullable;

/**
 * The actor that audited work on this thread is attributed to. It overrides the signed-in user: a
 * webhook delivery or an API token names its own actor even when a session is present.
 *
 * <p>Actors nest: {@link #open} pushes, and closing the returned handle restores the previous one.
 *
 * <p>The actor is bound to the thread that opened it. Work handed to an executor, an {@code @Async}
 * method or a message listener runs on another thread, so it records {@code SYSTEM} unless that
 * work opens its own context.
 */
public final class AuditActorContext {

  private static final ThreadLocal<Deque<Actor>> ACTORS = new ThreadLocal<>();

  private AuditActorContext() {}

  /**
   * Sets the actor for this thread until the returned handle is closed. Closing restores the
   * previous actor.
   *
   * @param type the actor type to record
   * @param actorId the actor's id, or {@code null} when the type has none
   * @return the handle to close when the actor's work is done
   */
  public static Handle open(AuditActorType type, @Nullable String actorId) {
    Actor actor = new Actor(type, actorId);
    Deque<Actor> actors = ACTORS.get();
    if (actors == null) {
      actors = new ArrayDeque<>();
      ACTORS.set(actors);
    }
    actors.push(actor);
    return new Scope(actor);
  }

  /** The innermost open actor on this thread, or {@code null} when none is open. */
  @Nullable
  static Actor current() {
    Deque<Actor> actors = ACTORS.get();
    return actors == null ? null : actors.peek();
  }

  /** An actor in scope: its type and its id, which is {@code null} for a type without one. */
  record Actor(AuditActorType type, @Nullable String id) {}

  /** Closing does not throw, so callers use plain try-with-resources. */
  public interface Handle extends AutoCloseable {
    @Override
    void close();
  }

  private static final class Scope implements Handle {

    private final Actor actor;
    private boolean closed;

    private Scope(Actor actor) {
      this.actor = actor;
    }

    @Override
    public void close() {
      if (closed) {
        return;
      }
      closed = true;
      Deque<Actor> actors = ACTORS.get();
      if (actors == null) {
        return;
      }
      actors.removeFirstOccurrence(actor);
      if (actors.isEmpty()) {
        ACTORS.remove();
      }
    }
  }
}
