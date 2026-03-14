package com.reportingtool;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Entry point — supports two run modes:
 *
 * ┌─────────────────────────────────────────────────────────────────┐
 * │  Web mode (default)                                             │
 * │  java -jar reporting-tool.jar                                   │
 * │  → Starts HTTP server on :3000 + all cron jobs                  │
 * ├─────────────────────────────────────────────────────────────────┤
 * │  CLI mode                                                       │
 * │  java -jar reporting-tool.jar                                   │
 * │       --spring.profiles.active=cli <command> [options]          │
 * │                                                                 │
 * │  Commands:                                                      │
 * │    flush                 Flush staging to storage now           │
 * │    report <name>         Generate a named report                │
 * │    reports:list          List all available reports             │
 * │    state [customerId]    Show customer state(s)                 │
 * │    status                Show staging DB stats                  │
 * └─────────────────────────────────────────────────────────────────┘
 */
@SpringBootApplication
@EnableScheduling
@EnableConfigurationProperties
public class ReportingToolApplication {

    public static void main(String[] args) {
        SpringApplication.run(ReportingToolApplication.class, args);
    }
}
