package org.openfitnessframework.off.evaluator.server.cli;

import io.javalin.Javalin;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import org.jspecify.annotations.Nullable;
import org.openfitnessframework.off.evaluator.server.config.ConfigurationException;
import org.openfitnessframework.off.evaluator.server.config.DatabaseConfiguration;
import org.openfitnessframework.off.evaluator.server.http.DatabaseReadiness;
import org.openfitnessframework.off.evaluator.server.http.OpenApiDocument;
import org.openfitnessframework.off.evaluator.server.http.OvaServer;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/** {@code ova serve}: run the HTTP API until the process is stopped. Never migrates. */
@Command(
    name = "serve",
    mixinStandardHelpOptions = true,
    description = {
      "Run the HTTP API until the process is stopped. Does not migrate the database.",
      "Reads OVA_DATABASE_URL, OVA_DATABASE_USER and OVA_DATABASE_PASSWORD_FILE.",
      "Example: ova serve --port 8080"
    },
    exitCodeListHeading = "%nExit codes:%n",
    exitCodeList = {
      "0:Stopped by a signal.",
      "1:The server could not start.",
      "2:Invalid configuration."
    })
final class ServeCommand implements Callable<Integer> {

  private final Map<String, String> environment;
  private final CountDownLatch stopped = new CountDownLatch(1);
  private volatile @Nullable Javalin server;
  private volatile @Nullable DatabaseReadiness readiness;

  @CommandLine.Spec CommandLine.Model.@Nullable CommandSpec spec;

  @Option(
      names = "--port",
      description = "Listen on this TCP port (default: ${DEFAULT-VALUE}).",
      defaultValue = "8080")
  int port = 8080;

  ServeCommand(Map<String, String> environment) {
    this.environment = environment;
  }

  @Override
  public Integer call() throws InterruptedException {
    CommandLine commandLine = Objects.requireNonNull(spec).commandLine();
    DatabaseReadiness pool;
    try {
      pool = new DatabaseReadiness(DatabaseConfiguration.fromEnvironment(environment));
    } catch (ConfigurationException e) {
      commandLine.getErr().println("ova serve: " + e.getMessage());
      return Ova.INVALID;
    }
    Javalin app;
    try {
      app = OvaServer.create(port, pool, OpenApiDocument.loadAsJson()).start();
    } catch (RuntimeException e) {
      pool.close();
      commandLine.getErr().println("ova serve: could not start on port " + port);
      return Ova.FAILED;
    }
    server = app;
    readiness = pool;
    Runtime.getRuntime().addShutdownHook(new Thread(this::stop, "ova-shutdown"));
    commandLine.getErr().println("ova serve: listening on port " + app.port());
    stopped.await();
    return 0;
  }

  /** Port the server listens on, once started; for tests. */
  int boundPort() {
    Javalin app = server;
    return app == null ? -1 : app.port();
  }

  /** Stops the server and closes the pool; lets {@link #call()} return. */
  void stop() {
    Javalin app = server;
    if (app != null) {
      app.stop();
    }
    DatabaseReadiness pool = readiness;
    if (pool != null) {
      pool.close();
    }
    stopped.countDown();
  }
}
