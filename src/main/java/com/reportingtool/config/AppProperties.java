package com.reportingtool.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Strongly-typed wrapper around all "app.*" properties in application.properties.
 */
@Component
@ConfigurationProperties(prefix = "app")
public class AppProperties {

    private String stagingBackend = "sqlite";   // "sqlite" | "redis"
    private String storageBackend = "local";
    private String localStoragePath = "./storage";
    private String s3Bucket = "";
    private String s3Region = "us-east-1";
    private String s3Prefix = "events/";
    private String reportsOutputPath = "./reports";
    private Cron cron = new Cron();

    public static class Cron {
        private String staging = "0 */5 * * * *";
        private String dailyReport = "0 0 6 * * *";
        private String monthlyReport = "0 0 6 1 * *";

        public String getStaging() { return staging; }
        public void setStaging(String staging) { this.staging = staging; }
        public String getDailyReport() { return dailyReport; }
        public void setDailyReport(String dailyReport) { this.dailyReport = dailyReport; }
        public String getMonthlyReport() { return monthlyReport; }
        public void setMonthlyReport(String monthlyReport) { this.monthlyReport = monthlyReport; }
    }

    public String getStagingBackend() { return stagingBackend; }
    public void setStagingBackend(String stagingBackend) { this.stagingBackend = stagingBackend; }
    public String getStorageBackend() { return storageBackend; }
    public void setStorageBackend(String storageBackend) { this.storageBackend = storageBackend; }
    public String getLocalStoragePath() { return localStoragePath; }
    public void setLocalStoragePath(String localStoragePath) { this.localStoragePath = localStoragePath; }
    public String getS3Bucket() { return s3Bucket; }
    public void setS3Bucket(String s3Bucket) { this.s3Bucket = s3Bucket; }
    public String getS3Region() { return s3Region; }
    public void setS3Region(String s3Region) { this.s3Region = s3Region; }
    public String getS3Prefix() { return s3Prefix; }
    public void setS3Prefix(String s3Prefix) { this.s3Prefix = s3Prefix; }
    public String getReportsOutputPath() { return reportsOutputPath; }
    public void setReportsOutputPath(String reportsOutputPath) { this.reportsOutputPath = reportsOutputPath; }
    public Cron getCron() { return cron; }
    public void setCron(Cron cron) { this.cron = cron; }
}
