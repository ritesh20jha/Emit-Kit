package dev.emitkit.api.audit;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emitkit.api.audit.AuditActorContext.Actor;
import dev.emitkit.domain.AuditActorType;
import java.lang.reflect.Field;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class AuditActorContextTest {

  @AfterEach
  void noActorLeftOnThisThread() {
    assertThat(threadLocalValue()).isNull();
  }

  @Test
  void nestedOpen_closeRestoresThePreviousActor() {
    var outer = AuditActorContext.open(AuditActorType.TOKEN, "tok1");
    var inner = AuditActorContext.open(AuditActorType.WEBHOOK, null);

    assertThat(AuditActorContext.current()).isEqualTo(new Actor(AuditActorType.WEBHOOK, null));

    inner.close();
    assertThat(AuditActorContext.current()).isEqualTo(new Actor(AuditActorType.TOKEN, "tok1"));

    outer.close();
    assertThat(AuditActorContext.current()).isNull();
  }

  @Test
  void doubleClose_isANoOp() {
    var outer = AuditActorContext.open(AuditActorType.TOKEN, "tok1");
    var inner = AuditActorContext.open(AuditActorType.WEBHOOK, null);

    inner.close();
    inner.close();

    // The second close must not remove the outer actor.
    assertThat(AuditActorContext.current()).isEqualTo(new Actor(AuditActorType.TOKEN, "tok1"));

    outer.close();
    assertThat(AuditActorContext.current()).isNull();
  }

  @Test
  void outOfOrderClose_removesOnlyItsOwnActor() {
    var outer = AuditActorContext.open(AuditActorType.TOKEN, "tok1");
    var inner = AuditActorContext.open(AuditActorType.WEBHOOK, null);

    outer.close();
    assertThat(AuditActorContext.current()).isEqualTo(new Actor(AuditActorType.WEBHOOK, null));

    inner.close();
    assertThat(AuditActorContext.current()).isNull();
  }

  @Test
  void afterLastClose_currentIsNullAndThreadLocalHoldsNothing() {
    var only = AuditActorContext.open(AuditActorType.SYSTEM, null);
    only.close();

    assertThat(AuditActorContext.current()).isNull();
    assertThat(threadLocalValue()).isNull();
  }

  @Test
  void currentWithoutAnyOpen_leavesNoEmptyStackBehind() {
    assertThat(AuditActorContext.current()).isNull();

    assertThat(threadLocalValue()).isNull();
  }

  /** The value the private ThreadLocal holds on this thread, read without creating one. */
  private static Object threadLocalValue() {
    try {
      Field field = AuditActorContext.class.getDeclaredField("ACTORS");
      field.setAccessible(true);
      ThreadLocal<?> actors = (ThreadLocal<?>) field.get(null);
      return actors.get();
    } catch (ReflectiveOperationException e) {
      throw new IllegalStateException(e);
    }
  }
}
