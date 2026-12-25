package com.stockpulse.batch;

import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThat;

class BatchWebTypePostProcessorTest {

    private final BatchWebTypePostProcessor processor = new BatchWebTypePostProcessor();

    private String webType(MockEnvironment env) {
        processor.postProcessEnvironment(env, new SpringApplication());
        return env.getProperty(BatchWebTypePostProcessor.WEB_TYPE);
    }

    @Test
    void batchRunDisablesWebServer() {
        assertThat(webType(new MockEnvironment())).isEqualTo("none");
    }

    @Test
    void readApiModeKeepsWebServer() {
        assertThat(webType(new MockEnvironment().withProperty("stockpulse.batch.auto-run", "false"))).isNull();
    }

    @Test
    void intradayProfileKeepsWebServer() {
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles("prod", "intraday");
        assertThat(webType(env)).isNull();
    }

    @Test
    void explicitSettingWins() {
        assertThat(webType(new MockEnvironment().withProperty(BatchWebTypePostProcessor.WEB_TYPE, "servlet")))
                .isEqualTo("servlet");
    }
}
