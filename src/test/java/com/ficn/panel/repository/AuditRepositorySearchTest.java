package com.ficn.panel.repository;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ficn.panel.client.clickhouse.ClickHouseClient;
import com.ficn.panel.model.entity.vo.AuditAlertPageVO;
import com.ficn.panel.model.entity.vo.AuditAlertVO;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class AuditRepositorySearchTest {

    private final FakeClickHouseClient client = new FakeClickHouseClient();
    private final AuditRepository repository = new AuditRepository(client, new ObjectMapper());

    @Test
    void startsAtSubscriptionThenUsesTheLastEventTime() {
        repository.listFrom(1234L, 200);
        assertThat(client.sql).contains("source IN ('k8s_audit', 'opa')")
                .contains("time >= fromUnixTimestamp64Milli({startMs:Int64})")
                .contains("ORDER BY time ASC, uuid ASC LIMIT {limit:UInt32}");
        assertThat(client.params).containsEntry("startMs", 1234L).containsEntry("limit", 200);

        String watermark = "2026-12-14 09:00:00.123456789";
        repository.listSince(watermark, null, 200);
        assertThat(client.sql).contains("time > {watermark:DateTime64(9)}");
        assertThat(client.params).containsEntry("watermark", watermark);
        String lastUuid = "00000000-0000-0000-0000-000000000200";
        repository.listSince(watermark, lastUuid, 200);
        assertThat(client.sql).contains("(time, uuid) > ({watermark:DateTime64(9)}, {lastUuid:UUID})")
                .contains("ORDER BY time ASC, uuid ASC LIMIT {limit:UInt32}");
        assertThat(client.params).containsEntry("watermark", watermark).containsEntry("lastUuid", lastUuid);
        assertThat(client.queryCount).isEqualTo(3);
    }

    @Test
    void countsEntireRangeAndReturnsOnlyRequestedPage() {
        String first = "00000000-0000-0000-0000-000000000003";
        String second = "00000000-0000-0000-0000-000000000002";
        String time = "2026-11-28 10:00:00.123456789";
        client.rows = List.of(row(first, time), row(second, time));
        client.count = 23;
        client.redCount = 5;
        client.orangeCount = 7;

        AuditAlertPageVO page = repository.searchAlerts(null, null, null, 1000, 2000, 2, 10, true);

        assertThat(page.total()).isEqualTo(23);
        assertThat(page.redCount()).isEqualTo(5);
        assertThat(page.orangeCount()).isEqualTo(7);
        assertThat(page.blueCount()).isEqualTo(11);
        assertThat(page.items()).extracting(alert -> alert.getUuid()).containsExactly(first, second);
        assertThat(client.queryCount).isEqualTo(2);
        assertThat(client.countSql).contains("SELECT count() AS cnt")
                .contains("source IN ('k8s_audit', 'opa')")
                .contains("countIf(toString(priority) IN")
                .contains("time >= fromUnixTimestamp64Milli({startMs:Int64})")
                .contains("time < fromUnixTimestamp64Milli({endMs:Int64})");
        assertThat(client.sql).contains("ORDER BY time DESC, uuid DESC")
                .contains("OFFSET {offset:UInt32}");
        assertThat(client.params).containsEntry("limit", 2)
                .containsEntry("offset", 10)
                .containsEntry("startMs", 1000L)
                .containsEntry("endMs", 2000L);
    }

    @Test
    void appliesSameFiltersToCountAndPage() {
        client.count = 1;
        repository.searchAlerts("rule", "namespace", "Warning", 1000, 2000, 10, 0, true);

        assertThat(client.countSql).contains("positionCaseInsensitiveUTF8(rule, {rule:String}) > 0")
                .contains("positionCaseInsensitiveUTF8(rule_cn, {rule:String}) > 0")
                .contains("namespace = {namespace:String}")
                .contains("JSONExtractString(output_fields, 'opa.target')")
                .contains("toString(priority) = {priority:String}");
        assertThat(client.sql).contains("ORDER BY time DESC, uuid DESC")
                .contains("positionCaseInsensitiveUTF8(rule_cn, {rule:String}) > 0")
                .contains("namespace = {namespace:String}");
        assertThat(client.params).containsEntry("rule", "rule")
                .containsEntry("namespace", "namespace")
                .containsEntry("priority", "Warning");
    }

    @Test
    void mapsOpaDenialFieldsForAlertListAndNamespaceFilter() {
        Map<String, Object> opaRow = new HashMap<>();
        opaRow.put("uuid", "558c223b-ddbe-4e7f-8a85-4b549d6e85f0");
        opaRow.put("time_raw", "2026-12-10 10:35:34.274000000");
        opaRow.put("source", "opa");
        opaRow.put("rule", "OPA 623 Data Access Denied");
        opaRow.put("namespace", "-");
        opaRow.put("subject_name", "-");
        opaRow.put("problem_desc", "generic description");
        opaRow.put("output", "OPA 623 访问被拒绝 | GET /data | HTTP 403");
        opaRow.put("output_fields", """
                {"opa.code":403,"opa.target":"kube-app/acc623-data",
                 "opa.source_principal":"spiffe://cluster.local/ns/acc623-readers/sa/acc623-untrusted",
                 "opa.decision_id":"5db730b9-cae1-41c9-a915-6505507a5f0f"}
                """);
        client.rows = List.of(opaRow);

        AuditAlertPageVO page = repository.searchAlerts(null, "kube-app", null,
                1000, 2000, 10, 0, false);

        AuditAlertVO alert = page.items().get(0);
        assertThat(alert.getSource()).isEqualTo("opa");
        assertThat(alert.getNamespace()).isEqualTo("kube-app");
        assertThat(alert.getSubjectName()).isEqualTo(
                "spiffe://cluster.local/ns/acc623-readers/sa/acc623-untrusted");
        assertThat(alert.getProblemDesc()).isEqualTo(alert.getOutput());
        assertThat(alert.getOutputFields()).containsEntry("opa.code", 403);
        assertThat(client.sql).contains("source IN ('k8s_audit', 'opa')")
                .contains("startsWith(JSONExtractString(output_fields, 'opa.target')");
    }

    @Test
    void returnsTotalAndEmptyPageWhenOffsetIsPastEnd() {
        client.count = 3;
        AuditAlertPageVO page = repository.searchAlerts(null, null, null, 1000, 2000, 10, 10, true);
        assertThat(page.total()).isEqualTo(3);
        assertThat(page.items()).isEmpty();
        assertThat(client.queryCount).isEqualTo(1);
        assertThat(client.sql).isNull();
    }

    @Test
    void pageOnlyQuerySkipsSummaryAndKeepsAllFilters() {
        client.rows = List.of(row("00000000-0000-0000-0000-000000000004",
                "2026-11-28 10:00:00.123456789"));

        AuditAlertPageVO page = repository.searchAlerts(
                "rule", "namespace", "Warning", 1000, 2000, 10, 20, false);

        assertThat(page.total()).isNull();
        assertThat(page.redCount()).isNull();
        assertThat(page.orangeCount()).isNull();
        assertThat(page.blueCount()).isNull();
        assertThat(page.items()).hasSize(1);
        assertThat(client.queryCount).isEqualTo(1);
        assertThat(client.countSql).isNull();
        assertThat(client.sql).contains("time >= fromUnixTimestamp64Milli({startMs:Int64})")
                .contains("time < fromUnixTimestamp64Milli({endMs:Int64})")
                .contains("positionCaseInsensitiveUTF8(rule_cn, {rule:String}) > 0")
                .contains("namespace = {namespace:String}")
                .contains("toString(priority) = {priority:String}")
                .contains("ORDER BY time DESC, uuid DESC LIMIT {limit:UInt32} OFFSET {offset:UInt32}");
        assertThat(client.params).containsEntry("startMs", 1000L)
                .containsEntry("endMs", 2000L)
                .containsEntry("rule", "rule")
                .containsEntry("namespace", "namespace")
                .containsEntry("priority", "Warning")
                .containsEntry("limit", 10)
                .containsEntry("offset", 20);
    }

    @Test
    void periodReportAggregatesAllAlertsAndFetchesOnlyRedDetails() {
        client.periodRows = true;

        AuditRepository.PeriodReportData data = repository.periodReportData(1000, 2000);

        assertThat(data.priorities()).containsExactly(
                new AuditRepository.PriorityCount("Critical", "严重", 1));
        assertThat(data.rules()).containsExactly(
                new AuditRepository.RuleCount("Create Pod", "创建容器", 3));
        assertThat(data.redAlerts()).extracting(alert -> alert.getUuid())
                .containsExactly("00000000-0000-0000-0000-000000000001");
        assertThat(client.sql).contains("toString(priority) IN ('Emergency', 'Alert', 'Critical', 'Error')")
                .contains("ORDER BY time DESC, uuid DESC");
        assertThat(client.params).containsEntry("startMs", 1000L).containsEntry("endMs", 2000L);
    }

    private static Map<String, Object> row(String uuid, String time) {
        return Map.of("uuid", uuid, "time_raw", time);
    }

    private static class FakeClickHouseClient extends ClickHouseClient {
        private List<Map<String, Object>> rows = List.of();
        private String sql;
        private String countSql;
        private Map<String, Object> params;
        private boolean periodRows;
        private long count;
        private long redCount;
        private long orangeCount;
        private int queryCount;

        private FakeClickHouseClient() {
            super(null, null, null);
        }

        @Override
        public List<Map<String, Object>> query(String sql, Map<String, Object> params) {
            queryCount++;
            this.params = params;
            if (periodRows) {
                this.sql = sql;
                if (sql.startsWith("SELECT toString(priority)")) {
                    return List.of(Map.of("priority", "Critical", "priority_cn", "严重", "cnt", 1));
                }
                if (sql.startsWith("SELECT rule, rule_cn")) {
                    return List.of(Map.of("rule", "Create Pod", "rule_cn", "创建容器", "cnt", 3));
                }
                return List.of(row("00000000-0000-0000-0000-000000000001",
                        "2026-11-28 10:00:00.123456789"));
            }
            if (sql.startsWith("SELECT count() AS cnt")) {
                this.countSql = sql;
                return List.of(Map.of("cnt", count, "red_count", redCount,
                        "orange_count", orangeCount));
            }
            this.sql = sql;
            return rows;
        }
    }
}
