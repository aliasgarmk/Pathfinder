package com.reportingtool.cli.commands;

import com.reportingtool.reports.ReportEngine;
import org.springframework.stereotype.Component;
import picocli.CommandLine.Command;

@Component
@Command(
    name        = "reports:list",
    description = "List all registered report definitions"
)
public class ReportsListCommand implements Runnable {

    private final ReportEngine engine;

    public ReportsListCommand(ReportEngine engine) {
        this.engine = engine;
    }

    @Override
    public void run() {
        System.out.println("\nAvailable reports:");
        engine.listReports().forEach(r ->
            System.out.printf("  %-28s %s%n", r.get("name"), r.get("description"))
        );
        System.out.println();
    }
}
