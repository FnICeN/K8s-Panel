package com.ficn.panel.service.audit;

import com.ficn.panel.config.AuditReportProperties;
import com.ficn.panel.model.entity.vo.AuditAlertVO;
import com.ficn.panel.repository.AuditRepository;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * 审计告警实时推送：维护 SSE 连接，按固定间隔轮询 ClickHouse 增量并广播。
 * <p>单实例部署，水位线保存在内存中。</p>
 */
@Slf4j
@Service
public class AuditPushService {

    /** SSE 连接不主动超时（由前端/网络控制） */
    private static final long EMITTER_TIMEOUT = 0L;
    /** 单次增量拉取上限，避免突发洪峰 */
    private static final int MAX_BATCH = 200;
    private static final long HEARTBEAT_INTERVAL = TimeUnit.SECONDS.toNanos(25);

    private final AuditRepository auditRepository;
    private final AuditReportService auditReportService;
    private final AuditReportProperties reportProperties;
    private final Set<SseEmitter> emitters = Collections.synchronizedSet(new HashSet<>());

    /** 仅由调度线程推进。空闲恢复时从首个订阅的时间开始，避免回灌历史。 */
    private String watermark;
    private String lastUuid;
    private volatile long subscribedAtMs;
    private long lastWrite = System.nanoTime();

    public AuditPushService(
            AuditRepository auditRepository,
            AuditReportService auditReportService,
            AuditReportProperties reportProperties) {
        this.auditRepository = auditRepository;
        this.auditReportService = auditReportService;
        this.reportProperties = reportProperties;
    }

    @PostConstruct
    public void init() {
        if (!reportProperties.isEnabled()) {
            return;
        }
        try {
            watermark = auditRepository.maxTimeRaw();
            log.info("审计告警推送初始化，水位线={}", watermark);
        } catch (Exception e) {
            log.warn("初始化审计推送水位线失败，将在首次轮询时重试", e);
        }
    }

    /**
     * 注册一个新的 SSE 连接。
     */
    public SseEmitter register() {
        SseEmitter emitter = new SseEmitter(EMITTER_TIMEOUT);
        emitter.onCompletion(() -> emitters.remove(emitter));
        emitter.onTimeout(() -> emitters.remove(emitter));
        emitter.onError(e -> emitters.remove(emitter));
        synchronized (emitters) {
            long boundaryMs = System.currentTimeMillis();
            if (emitters.isEmpty()) {
                subscribedAtMs = boundaryMs;
            }
            try {
                // 返回控制器前首帧仅入队。先排入握手帧，再让广播取得该连接。
                // 初始快照取 time < boundaryMs，后续只合并 time >= boundaryMs 的推送。
                emitter.send(SseEmitter.event().name("connected").data(Long.toString(boundaryMs)));
                emitters.add(emitter);
            } catch (IOException e) {
                emitter.completeWithError(e);
            }
        }
        return emitter;
    }

    /**
     * 每轮所有订阅者共享一次增量查询。没有消费者时跳过数据库访问。
     */
    @Scheduled(fixedDelayString = "${audit.poll-interval-ms:3000}")
    public void poll() {
        try {
            // 空闲连接也要定期写入 SSE 注释，发现已关闭的浏览器，避免无效轮询。
            if (!emitters.isEmpty() && System.nanoTime() - lastWrite >= HEARTBEAT_INTERVAL) {
                broadcast(List.of());
            }
            if (!reportProperties.isEnabled() && emitters.isEmpty()) {
                watermark = null;
                lastUuid = null;
                return;
            }
            if (watermark == null && reportProperties.isEnabled()) {
                watermark = auditRepository.maxTimeRaw();
                return;
            }
            List<AuditAlertVO> newAlerts = watermark == null
                    ? auditRepository.listFrom(subscribedAtMs, MAX_BATCH)
                    : auditRepository.listSince(watermark, lastUuid, MAX_BATCH);
            if (newAlerts.isEmpty()) {
                return;
            }
            AuditAlertVO last = newAlerts.getLast();
            watermark = last.getTimeRaw();
            lastUuid = last.getUuid();
            generateReports(newAlerts);
            if (!emitters.isEmpty()) {
                broadcast(newAlerts);
            }
        } catch (Exception e) {
            log.warn("审计告警增量轮询失败", e);
        }
    }

    /**
     * 报告生成失败不能阻塞其他告警或实时推送；下载接口仍可按需补生成。
     */
    private void generateReports(List<AuditAlertVO> alerts) {
        if (!reportProperties.isEnabled()) {
            return;
        }
        for (AuditAlertVO alert : alerts) {
            try {
                auditReportService.generateIfAbsent(alert);
            } catch (Exception e) {
                log.warn("自动生成审计报告失败: uuid={}", alert.getUuid(), e);
            }
        }
    }

    private void broadcast(List<AuditAlertVO> alerts) {
        lastWrite = System.nanoTime();
        // 只在取连接快照时持锁，慢客户端的网络写入不阻塞注册和移除。
        for (SseEmitter emitter : emitters.toArray(SseEmitter[]::new)) {
            try {
                if (alerts.isEmpty()) {
                    emitter.send(SseEmitter.event().comment("keep-alive"));
                }
                for (AuditAlertVO alert : alerts) {
                    emitter.send(SseEmitter.event().name("audit").data(alert));
                }
            } catch (Exception e) {
                emitters.remove(emitter);
            }
        }
    }
}
