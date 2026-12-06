package ru.hse.vyshbuild.analysis.service;

import java.util.UUID;

public class BuildReportNotFoundException extends RuntimeException {
    public BuildReportNotFoundException(String key, UUID id) {
        super("Build report not found by " + key + ": " + id);
    }
}
