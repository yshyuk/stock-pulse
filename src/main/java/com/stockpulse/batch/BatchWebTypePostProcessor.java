package com.stockpulse.batch;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.Profiles;

import java.util.Map;

/**
 * Runs the one-shot batch without a web server.
 *
 * <p>The batch never serves HTTP, yet it used to bind {@code server.port} (8080) on every start.
 * On 2026-12-22 and 12-23 another local service (a Docker container published on 127.0.0.1:8080)
 * held that port, the context failed with "Port 8080 was already in use" before the pipeline
 * ran, and no report was produced or dispatched. Binding a port is a failure mode the batch
 * gains nothing from, so it is switched off here.
 *
 * <p>Applies only when {@link BatchRunner} will actually run: {@code stockpulse.batch.auto-run}
 * is true (the default) and the {@code intraday} profile is not active. The read-API mode
 * ({@code --stockpulse.batch.auto-run=false}) and the intraday engine keep the servlet server.
 * An explicit {@code spring.main.web-application-type} always wins.
 */
public class BatchWebTypePostProcessor implements EnvironmentPostProcessor {

    static final String WEB_TYPE = "spring.main.web-application-type";
    static final String SOURCE_NAME = "stockpulseBatchWebType";

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment env, SpringApplication application) {
        if (env.containsProperty(WEB_TYPE)) {
            return;
        }
        boolean autoRun = env.getProperty("stockpulse.batch.auto-run", Boolean.class, true);
        if (!autoRun || env.acceptsProfiles(Profiles.of("intraday"))) {
            return;
        }
        env.getPropertySources().addLast(new MapPropertySource(SOURCE_NAME, Map.of(WEB_TYPE, "none")));
    }
}
