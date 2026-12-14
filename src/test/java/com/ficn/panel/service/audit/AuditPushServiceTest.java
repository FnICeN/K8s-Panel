package com.ficn.panel.service.audit;

import com.ficn.panel.config.AuditReportProperties;
import com.ficn.panel.model.entity.vo.AuditAlertVO;
import com.ficn.panel.repository.AuditRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;

@ExtendWith(MockitoExtension.class)
class AuditPushServiceTest {
    @Mock private AuditRepository repository;
    @Mock private AuditReportService reports;
    private final AuditReportProperties settings = new AuditReportProperties();
    private AuditPushService service;

    @BeforeEach
    void setUp() {
        settings.setEnabled(false);
        service = new AuditPushService(repository, reports, settings);
    }

    @Test
    void noDatabaseAccessWhileIdleOrDuringRegistration() {
        service.init();
        service.poll();
        service.poll();
        service.register();
        service.register();
        verifyNoInteractions(repository, reports);
    }

    @RestController
    private record StreamEndpoint(AuditPushService service) {
        @GetMapping("/test-stream")
        public SseEmitter stream() {
            return service.register();
        }
    }

    @Test
    void connectedFrameUsesTheExactInclusiveLowerBoundOfTheFirstPoll() throws Exception {
        var mvc = MockMvcBuilders.standaloneSetup(new StreamEndpoint(service)).build();
        var response = mvc.perform(get("/test-stream")).andExpect(request().asyncStarted())
                .andReturn().getResponse();
        service.poll();
        ArgumentCaptor<Long> boundary = ArgumentCaptor.forClass(Long.class);
        verify(repository).listFrom(boundary.capture(), eq(200));
        assertThat(response.getContentAsString()).startsWith("event:connected\ndata:" + boundary.getValue() + "\n\n");

        ReflectionTestUtils.setField(service, "lastWrite", System.nanoTime() - TimeUnit.MINUTES.toNanos(1));
        service.poll();
        assertThat(response.getContentAsString()).endsWith(":keep-alive\n\n");
    }

    @Test
    void subscribersShareOneQueryPerTickAndKeepTheLowerBoundAfterAnEmptyPoll() {
        List<AuditAlertVO> batch = IntStream.rangeClosed(1, 200).mapToObj(i -> {
            AuditAlertVO alert = new AuditAlertVO();
            alert.setUuid("00000000-0000-0000-0000-%012d".formatted(i));
            alert.setTimeRaw("2026-12-14 09:00:00.123456789");
            return alert;
        }).toList();
        when(repository.listFrom(anyLong(), eq(200))).thenReturn(List.of()).thenReturn(batch);
        long before = System.currentTimeMillis();
        service.register();
        long after = System.currentTimeMillis();
        service.poll();
        service.register();
        service.poll();
        service.poll();

        ArgumentCaptor<Long> start = ArgumentCaptor.forClass(Long.class);
        verify(repository, times(2)).listFrom(start.capture(), eq(200));
        assertThat(start.getAllValues()).containsOnly(start.getValue());
        assertThat(start.getValue()).isBetween(before, after);
        verify(repository).listSince(batch.getLast().getTimeRaw(), batch.getLast().getUuid(), 200);
        verifyNoMoreInteractions(repository);
        verifyNoInteractions(reports);
    }

    @Test
    void heartbeatRemovesClosedConnectionAndNextSubscriptionStartsFresh() {
        AuditAlertVO alert = new AuditAlertVO();
        alert.setTimeRaw("2026-12-14 09:00:00.123456789");
        when(repository.listFrom(anyLong(), eq(200))).thenReturn(List.of(alert));
        var emitter = service.register();
        service.poll();
        emitter.complete();
        ReflectionTestUtils.setField(service, "lastWrite", System.nanoTime() - TimeUnit.MINUTES.toNanos(1));
        service.poll();
        service.poll();
        verify(repository).listFrom(anyLong(), eq(200));
        verifyNoMoreInteractions(repository);

        service.register();
        service.poll();
        verify(repository, times(2)).listFrom(anyLong(), eq(200));
        verifyNoMoreInteractions(repository);
    }

    @Test
    void automaticReportsStillRunWithoutSseClients() {
        settings.setEnabled(true);
        AuditAlertVO alert = new AuditAlertVO();
        when(repository.maxTimeRaw()).thenReturn("initial");
        when(repository.listSince("initial", null, 200)).thenReturn(List.of(alert));
        service.init();
        service.poll();
        verify(reports).generateIfAbsent(alert);
    }
}
