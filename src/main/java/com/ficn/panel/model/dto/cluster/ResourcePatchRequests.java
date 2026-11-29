package com.ficn.panel.model.dto.cluster;

public final class ResourcePatchRequests {
    private ResourcePatchRequests() {
    }

    public record Replicas(Integer replicas, String resourceVersion) {
    }

    public record Paused(Boolean paused, String resourceVersion) {
    }

    public record RollingUpdate(Object maxSurge, Object maxUnavailable, String resourceVersion) {
    }

    public record SessionAffinity(String sessionAffinity, String resourceVersion) {
    }

    public record Schedulability(Boolean unschedulable, String resourceVersion) {
    }

    public record Annotation(String key, String value, Boolean remove, String resourceVersion) {
    }
}
