package com.reportingtool.cli.commands;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.reportingtool.db.DatabaseClient;
import com.reportingtool.db.model.CustomerState;
import org.springframework.stereotype.Component;
import picocli.CommandLine.Command;
import picocli.CommandLine.Parameters;

import java.util.List;
import java.util.Optional;

@Component
@Command(
    name        = "state",
    description = "Show current application state for one or all customers"
)
public class StateCommand implements Runnable {

    @Parameters(index = "0", description = "Customer ID (omit to show all)", arity = "0..1")
    private Optional<String> customerId = Optional.empty();

    private final DatabaseClient db;
    private final ObjectMapper objectMapper;

    public StateCommand(DatabaseClient db, ObjectMapper objectMapper) {
        this.db = db;
        this.objectMapper = objectMapper;
    }

    @Override
    public void run() {
        try {
            if (customerId.isPresent()) {
                CustomerState state = db.getCustomerState(customerId.get());
                if (state == null) {
                    System.err.println("No state found for customer: " + customerId.get());
                    System.exit(1);
                }
                System.out.println(objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(state));
            } else {
                List<CustomerState> all = db.getAllCustomerStates();
                if (all.isEmpty()) {
                    System.out.println("No customer states recorded yet.");
                } else {
                    System.out.println(objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(all));
                }
            }
        } catch (Exception e) {
            System.err.println("Error: " + e.getMessage());
            System.exit(1);
        }
    }
}
