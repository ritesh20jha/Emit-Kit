package dev.emitkit.api.audit;

import dev.emitkit.api.common.Page;
import dev.emitkit.common.error.AppException;
import dev.emitkit.common.error.ErrorCode;
import dev.emitkit.domain.AuditActorType;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads an organization's audit rows, newest first, by keyset pagination. Every query is limited to
 * one org, so a caller never sees another org's rows or the platform rows.
 */
@Service
public class AuditQueryService {

  static final int DEFAULT_LIMIT = 50;
  static final int MAX_LIMIT = 200;

  private static final String SELECT =
      "SELECT id, created_at, actor_type, actor_id, action, target_type, target_id, metadata, ip,"
          + " user_agent FROM audit_events";
  private static final String ORDER = " ORDER BY created_at DESC, id DESC LIMIT :limit";
  private static final TypeReference<Map<String, Object>> METADATA = new TypeReference<>() {};

  private final JdbcClient jdbc;
  private final JsonMapper json;

  public AuditQueryService(JdbcClient jdbc, JsonMapper json) {
    this.jdbc = jdbc;
    this.json = json;
  }

  /**
   * One page of an org's audit rows that match {@code query}, newest first. A null {@code limit} is
   * {@link #DEFAULT_LIMIT}.
   *
   * @throws AppException VALIDATION_FAILED when the limit is outside 1 to 200 or the cursor is
   *     malformed
   */
  @Transactional(readOnly = true)
  public Page<AuditEventView> list(
      String orgId, AuditQuery query, @Nullable String cursor, @Nullable Integer limit) {
    int size = limit == null ? DEFAULT_LIMIT : limit;
    if (size < 1 || size > MAX_LIMIT) {
      throw new AppException(
          ErrorCode.VALIDATION_FAILED, "limit must be between 1 and " + MAX_LIMIT);
    }
    String token = AuditQuery.blankToNull(cursor);
    AuditCursor after = token == null ? null : decodeCursor(token);
    // One extra row tells whether another page exists.
    List<AuditEventView> found = rows(orgId, query, after, size + 1);
    boolean more = found.size() > size;
    List<AuditEventView> page = more ? found.subList(0, size) : found;
    String next = null;
    if (more) {
      AuditEventView last = page.getLast();
      next = AuditCursor.encode(last.createdAt(), last.id());
    }
    return new Page<>(page, next);
  }

  /**
   * Up to {@code limit} of an org's audit rows that match {@code query}, newest first, after the
   * position {@code after}. A null {@code after} starts at the newest row. The CSV export reads its
   * batches through this.
   */
  @Transactional(readOnly = true)
  public List<AuditEventView> rows(
      String orgId, AuditQuery query, @Nullable AuditCursor after, int limit) {
    List<String> where = new ArrayList<>();
    Map<String, Object> params = new LinkedHashMap<>();
    where.add("org_id = :orgId");
    params.put("orgId", orgId);
    if (query.actor() != null) {
      where.add("actor_id = :actor");
      params.put("actor", query.actor());
    }
    if (query.action() != null) {
      where.add("action = :action");
      params.put("action", query.action());
    }
    if (query.targetType() != null) {
      where.add("target_type = :targetType");
      params.put("targetType", query.targetType());
    }
    if (query.targetId() != null) {
      where.add("target_id = :targetId");
      params.put("targetId", query.targetId());
    }
    if (query.from() != null) {
      where.add("created_at >= :fromAt");
      params.put("fromAt", Timestamp.from(query.from()));
    }
    if (query.to() != null) {
      where.add("created_at < :toAt");
      params.put("toAt", Timestamp.from(query.to()));
    }
    if (after != null) {
      where.add("(created_at, id) < (:cursorAt, :cursorId)");
      params.put("cursorAt", Timestamp.from(after.createdAt()));
      params.put("cursorId", after.id());
    }
    params.put("limit", limit);
    String sql = SELECT + " WHERE " + String.join(" AND ", where) + ORDER;
    return jdbc.sql(sql).params(params).query((rs, rowNum) -> toView(rs)).list();
  }

  private AuditEventView toView(ResultSet rs) throws SQLException {
    return new AuditEventView(
        rs.getString("id"),
        rs.getTimestamp("created_at").toInstant(),
        AuditActorType.valueOf(rs.getString("actor_type")),
        rs.getString("actor_id"),
        rs.getString("action"),
        rs.getString("target_type"),
        rs.getString("target_id"),
        json.readValue(rs.getString("metadata"), METADATA),
        rs.getString("ip"),
        rs.getString("user_agent"));
  }

  private static AuditCursor decodeCursor(String cursor) {
    try {
      return AuditCursor.decode(cursor);
    } catch (IllegalArgumentException e) {
      throw new AppException(ErrorCode.VALIDATION_FAILED, "cursor is malformed");
    }
  }
}
