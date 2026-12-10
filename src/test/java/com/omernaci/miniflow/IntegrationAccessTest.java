package com.omernaci.miniflow;

import com.omernaci.miniflow.workflow.WorkflowService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static com.omernaci.miniflow.TestAuthentication.bearer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {"MINIFLOW_WEBHOOK_PUBLIC=false", "MINIFLOW_PROMETHEUS_PUBLIC=true"})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@AutoConfigureMetrics
class IntegrationAccessTest {

    @Autowired MockMvc mvc;
    @Autowired WorkflowService workflows;

    @Test
    void publicAccessSettingsProtectWebhooksAndAllowAnonymousPrometheusScrapes() throws Exception {
        TestWorkflows.ensureSecurityWebhook(workflows);
        mvc.perform(get("/webhook/security-hook")).andExpect(status().isUnauthorized());
        mvc.perform(get("/webhook/security-hook").with(bearer())).andExpect(status().isOk());

        mvc.perform(post("/webhook/security-hook").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/webhook/security-hook").with(bearer()).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isOk());
        mvc.perform(get("/actuator/prometheus")).andExpect(status().isOk());
    }
}
