package com.reportingtool.cli.commands;

import com.reportingtool.reports.ReportEngine;
import org.springframework.stereotype.Component;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

import java.util.HashMap;
import java.util.Map;

@Component
@Command(
    name        = "report",
    description = "Generate a named report (daily-events | monthly-summary | customer-journey)"
)
public class ReportCommand implements Runnable {

    @Parameters(index = "0", description = "Report name")
    private String reportName;

    @Option(names = {"-d", "--date"},     description = "Target date YYYY-MM-DD (daily-events)")
    private String date;

    @Option(names = {"-m", "--month"},    description = "Target month YYYY-MM (monthly-summary)")
    private String month;

    @Option(names = {"-c", "--customer"}, description = "Filter by customer ID (customer-journey)")
    private String customerId;

    @Option(names = {"-s", "--state"},    description = "Filter by current state (customer-journey)")
    private String state;

    private final ReportEngine engine;

    public ReportCommand(ReportEngine engine) {
        this.engine = engine;
    }

    @Override
    public void run() {
        Map<String, String> params = new HashMap<>();
        if (date       != null) params.put("date",        date);
        if (month      != null) params.put("month",       month);
        if (customerId != null) params.put("customer_id", customerId);
        if (state      != null) params.put("state",       state);

        try {
            String filePath = engine.runReport(reportName, params);
            System.out.println("Report saved to: " + filePath);
        } catch (Exception e) {
            System.err.println("Error: " + e.getMessage());
            System.exit(1);
        }
    }
}
