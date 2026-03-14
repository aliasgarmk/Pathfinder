package com.reportingtool.cli.commands;

import com.reportingtool.staging.StagingProcessor;
import org.springframework.stereotype.Component;
import picocli.CommandLine.Command;

@Component
@Command(
    name        = "flush",
    description = "Flush all pending staged events to cloud storage immediately"
)
public class FlushCommand implements Runnable {

    private final StagingProcessor processor;

    public FlushCommand(StagingProcessor processor) {
        this.processor = processor;
    }

    @Override
    public void run() {
        StagingProcessor.FlushResult result = processor.flush();
        if (result.flushed() == 0) {
            System.out.println("Nothing to flush.");
        } else {
            System.out.printf("Flushed %d events to: %s%n", result.flushed(), result.storageKey());
        }
    }
}
