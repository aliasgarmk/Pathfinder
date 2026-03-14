package com.reportingtool.cli.commands;

import com.reportingtool.db.DatabaseClient;
import com.reportingtool.db.model.CustomerState;
import com.reportingtool.staging.StagingStore;
import org.springframework.stereotype.Component;
import picocli.CommandLine.Command;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Component
@Command(
    name        = "status",
    description = "Show staging database statistics"
)
public class StatusCommand implements Runnable {

    private final StagingStore stagingStore;
    private final DatabaseClient db;

    public StatusCommand(StagingStore stagingStore, DatabaseClient db) {
        this.stagingStore = stagingStore;
        this.db = db;
    }

    @Override
    public void run() {
        int pending = stagingStore.getPendingEventCount();
        List<CustomerState> states = db.getAllCustomerStates();

        System.out.println("\nStaging DB status");
        System.out.printf("  Pending events (not yet flushed) : %d%n", pending);
        System.out.printf("  Tracked customers                 : %d%n", states.size());

        if (!states.isEmpty()) {
            Map<String, Long> stateCounts = new LinkedHashMap<>();
            for (CustomerState s : states) {
                stateCounts.merge(s.currentState(), 1L, Long::sum);
            }
            System.out.println("  Customer state distribution:");
            stateCounts.forEach((state, count) ->
                System.out.printf("    %-32s %d%n", state, count)
            );
        }
        System.out.println();
    }
}
