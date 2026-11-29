package com.ficn.panel.service.cluster;

import com.ficn.panel.exception.BusinessException;
import com.ficn.panel.model.dto.cluster.ResourcePatchRequests;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ResourcePatchPayloadsTest {
    @Test
    void replicasAndSchedulabilityOnlyPatchTheirOwnFieldWithVersion() {
        assertThat(ResourcePatchPayloads.replicas(new ResourcePatchRequests.Replicas(0, "rv1")))
                .isEqualTo(Map.of("metadata", Map.of("resourceVersion", "rv1"),
                        "spec", Map.of("replicas", 0)));
        assertThat(ResourcePatchPayloads.schedulability(
                new ResourcePatchRequests.Schedulability(false, "rv2")))
                .isEqualTo(Map.of("metadata", Map.of("resourceVersion", "rv2"),
                        "spec", Map.of("unschedulable", false)));
    }

    @Test
    void annotationSupportsEmptyValueAndNullDeletionWithoutOtherFields() {
        assertThat(ResourcePatchPayloads.annotation(
                new ResourcePatchRequests.Annotation("example.com/owner", "", false, "rv1")))
                .isEqualTo(Map.of("metadata", Map.of("resourceVersion", "rv1",
                        "annotations", Map.of("example.com/owner", ""))));
        Map<String, Object> patch = ResourcePatchPayloads.annotation(
                new ResourcePatchRequests.Annotation("example.com/owner", null, true, "rv1"));
        assertThat(patch).containsOnlyKeys("metadata");
        @SuppressWarnings("unchecked")
        Map<String, Object> metadata = (Map<String, Object>) patch.get("metadata");
        @SuppressWarnings("unchecked")
        Map<String, Object> annotations = (Map<String, Object>) metadata.get("annotations");
        assertThat(annotations).containsKey("example.com/owner");
        assertThat(annotations.get("example.com/owner")).isNull();
    }

    @Test
    void invalidInputsAreRejectedBeforeCallingKubernetes() {
        assertThatThrownBy(() -> ResourcePatchPayloads.replicas(
                new ResourcePatchRequests.Replicas(-1, "rv"))).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> ResourcePatchPayloads.schedulability(
                new ResourcePatchRequests.Schedulability(null, "rv"))).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> ResourcePatchPayloads.annotation(
                new ResourcePatchRequests.Annotation("kubernetes.io/name", "x", false, "rv")))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> ResourcePatchPayloads.annotation(
                new ResourcePatchRequests.Annotation("k8s.io/name", "x", false, "rv")))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> ResourcePatchPayloads.annotation(
                new ResourcePatchRequests.Annotation("example.com/key", null, false, "rv")))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> ResourcePatchPayloads.annotation(
                new ResourcePatchRequests.Annotation("example.com/key", "x", true, "rv")))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> ResourcePatchPayloads.replicas(
                new ResourcePatchRequests.Replicas(1, ""))).isInstanceOf(BusinessException.class);
    }
}
