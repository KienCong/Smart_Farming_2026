package com.example.demo.besync.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.be-sync")
public class BeSyncProperties {

    private boolean enabled = false;
    private long intervalMs = 300000L;
    private int batchSize = 100;
    private String firebaseDatabaseUrl = "";
    private String serviceAccountPath = "";
    private int windowDays = 3;
    private int recentBatches = 5;
    private String backfillFrom = "";
    private int backfillBatches = 30;
    private int backfillMaxSeconds = 200;

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }

    public long getIntervalMs() { return intervalMs; }
    public void setIntervalMs(long intervalMs) { this.intervalMs = intervalMs; }

    public int getBatchSize() { return batchSize; }
    public void setBatchSize(int batchSize) { this.batchSize = batchSize; }

    public String getFirebaseDatabaseUrl() { return firebaseDatabaseUrl; }
    public void setFirebaseDatabaseUrl(String firebaseDatabaseUrl) { this.firebaseDatabaseUrl = firebaseDatabaseUrl; }

    public String getServiceAccountPath() { return serviceAccountPath; }
    public void setServiceAccountPath(String serviceAccountPath) { this.serviceAccountPath = serviceAccountPath; }

    public int getWindowDays() { return windowDays; }
    public void setWindowDays(int windowDays) { this.windowDays = windowDays; }

    public int getRecentBatches() { return recentBatches; }
    public void setRecentBatches(int recentBatches) { this.recentBatches = recentBatches; }

    public String getBackfillFrom() { return backfillFrom; }
    public void setBackfillFrom(String backfillFrom) { this.backfillFrom = backfillFrom; }

    public int getBackfillBatches() { return backfillBatches; }
    public void setBackfillBatches(int backfillBatches) { this.backfillBatches = backfillBatches; }

    public int getBackfillMaxSeconds() { return backfillMaxSeconds; }
    public void setBackfillMaxSeconds(int backfillMaxSeconds) { this.backfillMaxSeconds = backfillMaxSeconds; }
}
