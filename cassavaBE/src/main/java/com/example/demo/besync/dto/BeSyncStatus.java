package com.example.demo.besync.dto;

import java.time.Instant;

public record BeSyncStatus(boolean enabled, boolean running, Instant lastRunAt,
                           String lastResult, String lastError, long syncedToFirebase,
                           long syncedToMongo, long conflicts) {}
