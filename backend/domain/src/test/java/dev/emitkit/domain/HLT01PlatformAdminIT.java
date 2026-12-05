package dev.emitkit.domain;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class HLT01PlatformAdminIT extends PostgresIT {

  @Autowired private UserRepository users;

  @PersistenceContext private EntityManager em;

  @Test
  void newUserIsNotPlatformAdmin() {
    User user = users.save(new User(null, 1001L, "ops", null, null, "https://a"));
    String id = user.getId();
    em.flush();
    em.clear();

    assertThat(users.findById(id)).get().extracting(User::isPlatformAdmin).isEqualTo(false);
  }

  @Test
  void platformAdminFlagIsSetBySql() {
    User user = users.save(new User(null, 1002L, "ops2", null, null, "https://a"));
    String id = user.getId();
    em.flush();

    em.createNativeQuery("UPDATE users SET is_platform_admin = true WHERE id = :id")
        .setParameter("id", id)
        .executeUpdate();
    em.clear();

    assertThat(users.findById(id)).get().extracting(User::isPlatformAdmin).isEqualTo(true);
  }
}
