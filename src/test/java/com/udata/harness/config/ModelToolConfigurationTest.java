package com.udata.harness.config;

import org.junit.jupiter.api.Test;
import org.noear.solon.core.PropsLoader;

import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class ModelToolConfigurationTest {
    @Test
    void toolSwitchesUseThePathsReadByEngineInjection() throws Exception {
        Properties configuration = PropsLoader.global().load(
                getClass().getResource("/model.yml"));

        assertNotNull(configuration.getProperty("agent.tools.optional.lsp-enabled"));
        assertNotNull(configuration.getProperty("agent.tools.web.enabled"));
        assertNotNull(configuration.getProperty("agent.modes.super.model"));
        assertNull(configuration.getProperty("agent.modes.optional.lsp-enabled"));
        assertNull(configuration.getProperty("agent.modes.web.enabled"));
    }
}
