package com.ficn.panel.repository;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ficn.panel.client.clickhouse.ClickHouseClient;
import com.ficn.panel.model.entity.vo.AuditAlertVO;
import com.ficn.panel.model.entity.vo.AuditAlertPageVO;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Repository;
import org.springframework.util.StringUtils;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 审计告警数据访问：从 ClickHouse 查询 Kubernetes 审计与 OPA 事件。
 */
@Slf4j
@Repository
public class AuditRepository {

    private static final String TABLE = "falco.events_display_i18n_distributed";
    private static final String SOURCES = "source IN ('k8s_audit', 'opa')";
    private static final String NAMESPACE_FILTER = " AND (namespace = {namespace:String}"
            + " OR (source = 'opa' AND startsWith(JSONExtractString(output_fields, 'opa.target'),"
            + " concat({namespace:String}, '/'))))";
    private static final String RULE_FILTER = " AND (positionCaseInsensitiveUTF8(rule, {rule:String}) > 0"
            + " OR positionCaseInsensitiveUTF8(rule_cn, {rule:String}) > 0)";

    /** 统一查询的列（含 ISO 时间、毫秒时间戳） */
    private static final String COLUMNS = """
            uuid,
            toString(time) AS time_raw,
            toUnixTimestamp64Milli(time) AS time_ms,
            rule,
            rule_cn,
            toString(priority) AS priority,
            priority_cn,
            hostname,
            source,
            namespace,
            subject_name,
            problem_desc,
            output,
            tags,
            output_fields
            """;

    private final ClickHouseClient clickHouseClient;
    private final ObjectMapper objectMapper;

    public AuditRepository(ClickHouseClient clickHouseClient, ObjectMapper objectMapper) {
        this.clickHouseClient = clickHouseClient;
        this.objectMapper = objectMapper;
    }

    /**
     * 分页查询审计告警列表（默认近 24 小时）。
     */
    public List<AuditAlertVO> listAlerts(String rule, String namespace, String priority, int limit, int offset) {
        StringBuilder sql = new StringBuilder("SELECT ").append(COLUMNS)
                .append(" FROM ").append(TABLE)
                .append(" WHERE ").append(SOURCES)
                .append(" AND time > now() - INTERVAL 24 HOUR");
        Map<String, Object> params = new HashMap<>();
        if (StringUtils.hasText(rule)) {
            sql.append(RULE_FILTER);
            params.put("rule", rule.trim());
        }
        if (StringUtils.hasText(namespace)) {
            sql.append(NAMESPACE_FILTER);
            params.put("namespace", namespace);
        }
        if (StringUtils.hasText(priority)) {
            sql.append(" AND toString(priority) = {priority:String}");
            params.put("priority", priority);
        }
        sql.append(" ORDER BY time DESC LIMIT {limit:UInt32} OFFSET {offset:UInt32}");
        params.put("limit", Math.max(1, limit));
        params.put("offset", Math.max(0, offset));

        return mapRows(clickHouseClient.query(sql.toString(), params));
    }

    /** 首次查询统计整个时间范围；跳页时只读取当前页。 */
    public AuditAlertPageVO searchAlerts(String rule, String namespace, String priority,
                                         long startMs, long endMs, int limit, int offset,
                                         boolean includeSummary) {
        StringBuilder where = new StringBuilder(" FROM ").append(TABLE)
                .append(" WHERE ").append(SOURCES)
                .append(" AND time >= fromUnixTimestamp64Milli({startMs:Int64})")
                .append(" AND time < fromUnixTimestamp64Milli({endMs:Int64})");
        Map<String, Object> params = new HashMap<>();
        params.put("startMs", startMs);
        params.put("endMs", endMs);
        if (StringUtils.hasText(rule)) {
            where.append(RULE_FILTER);
            params.put("rule", rule.trim());
        }
        if (StringUtils.hasText(namespace)) {
            where.append(NAMESPACE_FILTER);
            params.put("namespace", namespace);
        }
        if (StringUtils.hasText(priority)) {
            where.append(" AND toString(priority) = {priority:String}");
            params.put("priority", priority);
        }
        Long total = null;
        Long red = null;
        Long orange = null;
        Long blue = null;
        if (includeSummary) {
            List<Map<String, Object>> counts = clickHouseClient.query(
                    "SELECT count() AS cnt,"
                            + " countIf(toString(priority) IN ('Emergency', 'Alert', 'Critical', 'Error')) AS red_count,"
                            + " countIf(toString(priority) = 'Warning') AS orange_count"
                            + where, params);
            Map<String, Object> countRow = counts.isEmpty() ? Map.of() : counts.get(0);
            total = toLong(countRow.get("cnt"));
            red = toLong(countRow.get("red_count"));
            orange = toLong(countRow.get("orange_count"));
            blue = total - red - orange;
            if (offset >= total) {
                return new AuditAlertPageVO(total, red, orange, blue, List.of());
            }
        }
        params.put("limit", limit);
        params.put("offset", offset);
        List<AuditAlertVO> items = mapRows(clickHouseClient.query(
                "SELECT " + COLUMNS + where
                        + " ORDER BY time DESC, uuid DESC LIMIT {limit:UInt32} OFFSET {offset:UInt32}", params));
        return new AuditAlertPageVO(total, red, orange, blue, items);
    }

    /** 时间段报告：在数据库端统计全部记录，只取红色告警的明细。 */
    public PeriodReportData periodReportData(long startMs, long endMs) {
        String where = " FROM " + TABLE + " WHERE " + SOURCES
                + " AND time >= fromUnixTimestamp64Milli({startMs:Int64})"
                + " AND time < fromUnixTimestamp64Milli({endMs:Int64})";
        Map<String, Object> params = Map.of("startMs", startMs, "endMs", endMs);
        List<PriorityCount> priorities = clickHouseClient.query(
                "SELECT toString(priority) AS priority, priority_cn, count() AS cnt"
                        + where + " GROUP BY priority, priority_cn ORDER BY cnt DESC", params)
                .stream().map(row -> new PriorityCount(
                        asString(row.get("priority")), asString(row.get("priority_cn")),
                        toLong(row.get("cnt")))).toList();
        List<RuleCount> rules = clickHouseClient.query(
                "SELECT rule, rule_cn, count() AS cnt"
                        + where + " GROUP BY rule, rule_cn ORDER BY cnt DESC, rule ASC", params)
                .stream().map(row -> new RuleCount(
                        asString(row.get("rule")), asString(row.get("rule_cn")),
                        toLong(row.get("cnt")))).toList();
        List<AuditAlertVO> redAlerts = mapRows(clickHouseClient.query(
                "SELECT " + COLUMNS + where
                        + " AND toString(priority) IN ('Emergency', 'Alert', 'Critical', 'Error')"
                        + " ORDER BY time DESC, uuid DESC", params));
        return new PeriodReportData(priorities, rules, redAlerts);
    }

    public record PriorityCount(String priority, String priorityCn, long count) {
    }

    public record RuleCount(String rule, String ruleCn, long count) {
    }

    public record PeriodReportData(List<PriorityCount> priorities, List<RuleCount> rules,
                                   List<AuditAlertVO> redAlerts) {
    }

    /**
     * 按 uuid 查询单条详情。
     */
    public AuditAlertVO getAlert(String uuid) {
        String sql = "SELECT " + COLUMNS + " FROM " + TABLE
                + " WHERE " + SOURCES + " AND uuid = {uuid:UUID} LIMIT 1";
        Map<String, Object> params = new HashMap<>();
        params.put("uuid", uuid);
        List<AuditAlertVO> rows = mapRows(clickHouseClient.query(sql, params));
        return rows.isEmpty() ? null : rows.get(0);
    }

    /**
     * 近 24 小时告警总数（用于铃铛角标）。
     */
    public long countLast24h() {
        String sql = "SELECT count() AS cnt FROM " + TABLE
                + " WHERE " + SOURCES + " AND time > now() - INTERVAL 24 HOUR";
        List<Map<String, Object>> rows = clickHouseClient.query(sql, Collections.emptyMap());
        if (rows.isEmpty()) {
            return 0L;
        }
        return toLong(rows.get(0).get("cnt"));
    }

    /**
     * 当前最大事件时间的原始字符串，用于初始化推送水位线；无数据返回一个极早时间。
     */
    public String maxTimeRaw() {
        String sql = "SELECT toString(max(time)) AS m FROM " + TABLE + " WHERE " + SOURCES;
        List<Map<String, Object>> rows = clickHouseClient.query(sql, Collections.emptyMap());
        if (rows.isEmpty() || rows.get(0).get("m") == null) {
            return "1970-01-01 00:00:00.000000000";
        }
        String m = String.valueOf(rows.get(0).get("m"));
        return StringUtils.hasText(m) && !"null".equals(m) ? m : "1970-01-01 00:00:00.000000000";
    }

    /** 首个订阅到达后，从订阅时刻开始查，保留首次调度之前的事件。 */
    public List<AuditAlertVO> listFrom(long startMs, int limit) {
        return listIncremental("time >= fromUnixTimestamp64Milli({startMs:Int64})",
                Map.of("startMs", startMs, "limit", Math.max(1, limit)));
    }

    /** 与排序使用相同的复合游标，避免同一时间戳的记录被批次上限截断。 */
    public List<AuditAlertVO> listSince(String watermarkRaw, String lastUuid, int limit) {
        if (lastUuid == null) {
            // 自动报告启动时只取得了历史最大时间，无需重放该时间的历史事件。
            return listIncremental("time > {watermark:DateTime64(9)}",
                    Map.of("watermark", watermarkRaw, "limit", Math.max(1, limit)));
        }
        return listIncremental("(time, uuid) > ({watermark:DateTime64(9)}, {lastUuid:UUID})",
                Map.of("watermark", watermarkRaw, "lastUuid", lastUuid, "limit", Math.max(1, limit)));
    }

    private List<AuditAlertVO> listIncremental(String timeFilter, Map<String, Object> params) {
        String sql = "SELECT " + COLUMNS + " FROM " + TABLE
                + " WHERE " + SOURCES + " AND " + timeFilter
                + " ORDER BY time ASC, uuid ASC LIMIT {limit:UInt32}";
        return mapRows(clickHouseClient.query(sql, params));
    }

    private List<AuditAlertVO> mapRows(List<Map<String, Object>> rows) {
        List<AuditAlertVO> result = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) {
            result.add(mapRow(row));
        }
        return result;
    }

    @SuppressWarnings("unchecked")
    private AuditAlertVO mapRow(Map<String, Object> row) {
        AuditAlertVO vo = new AuditAlertVO();
        vo.setUuid(asString(row.get("uuid")));
        vo.setTimeRaw(asString(row.get("time_raw")));
        long timeMs = toLong(row.get("time_ms"));
        vo.setTimeMs(timeMs);
        vo.setTime(timeMs > 0 ? Instant.ofEpochMilli(timeMs).toString() : asString(row.get("time_raw")));
        vo.setRule(asString(row.get("rule")));
        vo.setRuleCn(asString(row.get("rule_cn")));
        vo.setPriority(asString(row.get("priority")));
        vo.setPriorityCn(asString(row.get("priority_cn")));
        vo.setHostname(asString(row.get("hostname")));
        vo.setSource(asString(row.get("source")));
        vo.setNamespace(asString(row.get("namespace")));
        vo.setSubjectName(asString(row.get("subject_name")));
        vo.setProblemDesc(asString(row.get("problem_desc")));
        vo.setOutput(asString(row.get("output")));

        Object tags = row.get("tags");
        if (tags instanceof List<?> list) {
            List<String> tagList = new ArrayList<>();
            for (Object t : list) {
                tagList.add(asString(t));
            }
            vo.setTags(tagList);
        } else {
            vo.setTags(Collections.emptyList());
        }

        Map<String, Object> fields = parseOutputFields(row.get("output_fields"));
        vo.setOutputFields(fields);
        if ("opa".equals(vo.getSource())) {
            String target = asString(fields.get("opa.target"));
            if (StringUtils.hasText(target) && target.contains("/")) {
                vo.setNamespace(target.substring(0, target.indexOf('/')));
            }
            String principal = asString(fields.get("opa.source_principal"));
            if (StringUtils.hasText(principal)) {
                vo.setSubjectName(principal);
            }
            if (StringUtils.hasText(vo.getOutput())) {
                vo.setProblemDesc(vo.getOutput());
            }
        }
        return vo;
    }

    /** output_fields 在 CH 中是 JSON 字符串，这里解析成结构化对象。 */
    @SuppressWarnings("unchecked")
    private Map<String, Object> parseOutputFields(Object raw) {
        if (raw == null) {
            return Collections.emptyMap();
        }
        if (raw instanceof Map<?, ?> map) {
            return (Map<String, Object>) map;
        }
        String text = String.valueOf(raw);
        if (!StringUtils.hasText(text)) {
            return Collections.emptyMap();
        }
        try {
            return objectMapper.readValue(text, new TypeReference<Map<String, Object>>() {});
        } catch (Exception e) {
            log.warn("解析 output_fields 失败: {}", text, e);
            return Collections.emptyMap();
        }
    }

    private static String asString(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static long toLong(Object value) {
        if (value == null) {
            return 0L;
        }
        if (value instanceof Number number) {
            return number.longValue();
        }
        try {
            return Long.parseLong(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            return 0L;
        }
    }
}
