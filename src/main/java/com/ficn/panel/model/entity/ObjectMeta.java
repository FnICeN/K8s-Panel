package com.ficn.panel.model.entity;

import lombok.Data;

import java.util.Map;
import java.util.List;

@Data
public class ObjectMeta {
    private String name;
    private String uid;
    private String resourceVersion;
    private String creationTimestamp;
    private String deletionTimestamp;
    private String namespace;
    private Map<String, String> labels;
    private Map<String, String> annotations;
    private List<String> finalizers;
}
