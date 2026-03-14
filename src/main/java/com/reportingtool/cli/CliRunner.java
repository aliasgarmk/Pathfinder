package com.reportingtool.cli;

import com.reportingtool.cli.commands.*;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.ExitCodeGenerator;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import picocli.CommandLine;
import picocli.CommandLine.IFactory;

/**
 * Runs when the application is started in CLI mode (profile "cli").
 * Delegates to Picocli and exits after the command completes.
 */
@Component
@Profile("cli")
public class CliRunner implements ApplicationRunner, ExitCodeGenerator {

    private final IFactory factory;
    private final FlushCommand flush;
    private final ReportCommand report;
    private final ReportsListCommand reportsList;
    private final StateCommand state;
    private final StatusCommand status;

    private int exitCode;

    public CliRunner(IFactory factory,
                     FlushCommand flush,
                     ReportCommand report,
                     ReportsListCommand reportsList,
                     StateCommand state,
                     StatusCommand status) {
        this.factory      = factory;
        this.flush        = flush;
        this.report       = report;
        this.reportsList  = reportsList;
        this.state        = state;
        this.status       = status;
    }

    @Override
    public void run(ApplicationArguments args) {
        CommandLine cmd = new CommandLine(new RootCommand(), factory)
            .addSubcommand(flush)
            .addSubcommand(report)
            .addSubcommand(reportsList)
            .addSubcommand(state)
            .addSubcommand(status);

        exitCode = cmd.execute(args.getSourceArgs());
    }

    @Override
    public int getExitCode() {
        return exitCode;
    }

    /** Top-level command — shows help when no subcommand is given. */
    @CommandLine.Command(
        name        = "reporting-tool",
        description = "Controller for the event staging and reporting pipeline",
        version     = "1.0.0",
        mixinStandardHelpOptions = true,
        subcommands = CommandLine.HelpCommand.class
    )
    static class RootCommand implements Runnable {
        @Override
        public void run() {
            System.out.println("Run with --help to see available commands.");
        }
    }
}
