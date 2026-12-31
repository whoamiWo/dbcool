package com.nocobase.meta;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * 真实 PostgreSQL 验证业务分页游标（created_at|id）：
 * 大量同时间戳与微秒级时间差记录跨批次不重复不遗漏、数据范围下推叠加游标正确、
 * 旧搜索重建 ID 游标协议不受影响。
 */
@Tag("pg")
@Testcontainers(disabledWithoutDocker = true)
class RecordCreatedCursorPgIT {

    @Container
    static final PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("postgres:16-alpine");

    private final ObjectMapper json = new ObjectMapper();

    @Test
    void createdCursorPaginatesBeyond500WithIdenticalTimestampsWithoutDupOrLoss() throws Exception {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setUrl(PG.getJdbcUrl());
        ds.setUser(PG.getUsername());
        ds.setPassword(PG.getPassword());

        DynamicTableManager tm = new DynamicTableManager(ds);
        JdbcTemplate jdbc = new JdbcTemplate(ds);
        String table = "cursor_bench";
        tm.dropTable(table);
        tm.createTable(table);
        String physicalTable = DynamicTableManager.physicalTableName(table);

        UUID ownerA = UUID.randomUUID();
        UUID ownerB = UUID.randomUUID();
        Instant base = Instant.parse("2026-03-01T12:00:00Z");
        Map<String, Instant> expectedCreatedAt = new HashMap<>();
        Map<String, String> expectedOwner = new HashMap<>();
        Map<String, String> rawCreatedAtString = new HashMap<>();
        List<String> allIds = new ArrayList<>();

        // 0..599：同一时刻 600 条（超过 500 单批上限，横跨两批）；
        // 600..799：微秒级时间差（如 .000001 ~ .000200 秒），200 条；
        // 800..1204：更早 60 秒且同一时刻，405 条。
        for (int i = 0; i < 1205; i++) {
            UUID id = UUID.randomUUID();
            String sid = id.toString();
            Instant ts;
            if (i < 600) {
                ts = base;
            } else if (i < 800) {
                ts = base.plusNanos((i - 600) * 1000L);
            } else {
                ts = base.minusSeconds(60);
            }
            UUID owner = i % 2 == 0 ? ownerA : ownerB;
            jdbc.update("INSERT INTO " + physicalTable
                            + " (id, created_by, created_at, extra) VALUES (?::uuid, ?::uuid, ?::timestamptz, ?::jsonb)",
                    sid, owner.toString(), java.sql.Timestamp.from(ts).toInstant().toString(),
                    "{\"idx\":" + i + "}");
            expectedCreatedAt.put(sid, jdbc.queryForObject(
                    "SELECT created_at FROM " + physicalTable + " WHERE id = ?::uuid",
                    (rs, rowNum) -> rs.getTimestamp(1).toInstant(), sid));
            expectedOwner.put(sid, owner.toString());
            allIds.add(sid);
        }
        List<String> expectedOrder = new ArrayList<>(allIds);
        expectedOrder.sort((a, b) -> {
            int cmp = expectedCreatedAt.get(b).compareTo(expectedCreatedAt.get(a));
            return cmp != 0 ? cmp : a.compareTo(b);
        });

        // 完全模拟 CollectionController.listRecordsPage：用返回 JSON 中的 created_at|id 拼下一批游标
        String cursor = null;
        List<String> fetched = new ArrayList<>();
        int batches = 0;
        while (true) {
            List<String> rows = tm.listRecordsByCreatedCursor(table, cursor, 500, null, List.of());
            if (rows.isEmpty()) break;
            batches++;
            for (String raw : rows) {
                Map<String, Object> m = json.readValue(raw, Map.class);
                fetched.add(String.valueOf(m.get("id")));
                rawCreatedAtString.put(String.valueOf(m.get("id")), String.valueOf(m.get("created_at")));
            }
            Map<String, Object> last = json.readValue(rows.get(rows.size() - 1), Map.class);
            cursor = last.get("created_at") + "|" + last.get("id");
        }

        assertThat(batches).isEqualTo(3);
        assertThat(fetched).hasSize(1205);
        assertThat(new HashSet<>(fetched)).hasSize(1205);
        assertThat(fetched).isEqualTo(expectedOrder);

        // 数据范围下推 + 游标：仅 ownerA 可见（小批次 limit=200 跨更多批）
        String cursor2 = null;
        List<String> ownerAVisible = new ArrayList<>();
        while (true) {
            List<String> rows = tm.listRecordsByCreatedCursor(
                    table, cursor2, 200, "created_by = ?::uuid", List.of(ownerA.toString()));
            if (rows.isEmpty()) break;
            for (String raw : rows) {
                Map<String, Object> m = json.readValue(raw, Map.class);
                assertThat(m.get("created_by")).isEqualTo(ownerA.toString());
                ownerAVisible.add(String.valueOf(m.get("id")));
            }
            Map<String, Object> last = json.readValue(rows.get(rows.size() - 1), Map.class);
            cursor2 = last.get("created_at") + "|" + last.get("id");
        }
        List<String> expectedA = expectedOrder.stream()
                .filter(id -> expectedOwner.get(id).equals(ownerA.toString())).toList();
        assertThat(ownerAVisible).isEqualTo(expectedA).hasSize(603);

        // 非法游标拒绝
        assertThatThrownBy(() -> tm.listRecordsByCreatedCursor(table, "no-separator", 100, null, List.of()))
                .isInstanceOf(IllegalArgumentException.class);

        // 原搜索重建 listRecordsAfter 仍为纯 ID 升序游标，游标值为纯 UUID
        List<String> firstPageIds = tm.listRecordsAfter(table, null, 10, null, List.of()).stream()
                .map(RecordCreatedCursorPgIT::idOf)
                .toList();
        assertThat(firstPageIds).isEqualTo(allIds.stream().sorted().limit(10).toList());
        String lastId = firstPageIds.get(firstPageIds.size() - 1);
        List<String> secondPageIds = tm.listRecordsAfter(table, lastId, 10, null, List.of()).stream()
                .map(RecordCreatedCursorPgIT::idOf)
                .toList();
        assertThat(secondPageIds).isEqualTo(allIds.stream().sorted().skip(10).limit(10).toList());
    }

    private static String idOf(String raw) {
        try {
            return String.valueOf(new ObjectMapper().readValue(raw, Map.class).get("id"));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
