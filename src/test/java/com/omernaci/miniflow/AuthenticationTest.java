package com.omernaci.miniflow;

import com.omernaci.miniflow.workflow.WorkflowService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.net.URI;

import static com.omernaci.miniflow.TestAuthentication.PASSWORD;
import static com.omernaci.miniflow.TestAuthentication.USERNAME;
import static com.omernaci.miniflow.TestAuthentication.bearer;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@AutoConfigureMetrics
class AuthenticationTest {

    @Autowired MockMvc mvc;
    @Autowired WorkflowService workflows;

    @Test
    void formLoginEstablishesSessionAndLogoutEndsIt() throws Exception {
        var challenge = mvc.perform(get("/dashboard"))
                .andExpect(redirectedUrl("/login"))
                .andReturn();
        var session = (MockHttpSession) challenge.getRequest().getSession(false);

        var loginPage = mvc.perform(get("/login").session(session))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("name=\"_csrf\"")))
                .andReturn();
        var loginToken = (CsrfToken) loginPage.getRequest().getAttribute(CsrfToken.class.getName());
        mvc.perform(get("/css/app.css")).andExpect(status().isOk());
        mvc.perform(post("/login").param("username", USERNAME).param("password", PASSWORD))
                .andExpect(status().isForbidden());
        mvc.perform(post("/login").session(session).param(loginToken.getParameterName(), loginToken.getToken())
                        .param("username", USERNAME).param("password", "wrong"))
                .andExpect(redirectedUrl("/login?error"));
        var login = mvc.perform(post("/login").session(session).param(loginToken.getParameterName(), loginToken.getToken())
                        .param("username", USERNAME).param("password", PASSWORD))
                .andExpect(status().is3xxRedirection())
                .andReturn();
        assertThat(URI.create(login.getResponse().getRedirectedUrl()).getPath()).isEqualTo("/dashboard");
        mvc.perform(get("/dashboard").session(session)).andExpect(status().isOk());

        mvc.perform(post("/logout").session(session)).andExpect(status().isForbidden());
        assertThat(session.isInvalid()).isFalse();
        mvc.perform(post("/logout").session(session).with(csrf())).andExpect(redirectedUrl("/login?logout"));
        assertThat(session.isInvalid()).isTrue();
    }

    @Test
    void editorSessionCanCallApiWithCsrfHeader() throws Exception {
        TestWorkflows.ensureOrderFlow(workflows);
        var login = mvc.perform(post("/login").with(csrf()).param("username", USERNAME).param("password", PASSWORD))
                .andExpect(status().is3xxRedirection())
                .andReturn();
        var session = (MockHttpSession) login.getRequest().getSession(false);

        var editor = mvc.perform(get("/workflows/order-flow/edit").session(session))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("csrfHeader: \"X-CSRF-TOKEN\"")))
                .andReturn();
        var csrfToken = (CsrfToken) editor.getRequest().getAttribute(CsrfToken.class.getName());
        assertThat(editor.getResponse().getContentAsString()).contains(csrfToken.getToken());
        mvc.perform(get("/api/workflows/order-flow/last-run").session(session))
                .andExpect(status().is2xxSuccessful());
        mvc.perform(post("/api/expressions/preview").session(session)
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/expressions/preview").session(session)
                        .header(csrfToken.getHeaderName(), csrfToken.getToken())
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isOk());
        mvc.perform(post("/api/expressions/preview").session(session).header(HttpHeaders.AUTHORIZATION, "Bearer wrong")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void apiBearerTokenWorksWithoutCreatingASession() throws Exception {
        mvc.perform(get("/api/workflows"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, "Bearer realm=\"MiniFlow\""));
        mvc.perform(post("/api/expressions/preview").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/workflows").header(HttpHeaders.AUTHORIZATION, "Bearer wrong"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/workflows").with(bearer())).andExpect(status().isOk());

        var response = mvc.perform(post("/api/expressions/preview").with(bearer())
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(response.getRequest().getSession(false)).isNull();
        mvc.perform(get("/dashboard").with(bearer())).andExpect(redirectedUrl("/login"));
    }

    @Test
    void webhooksArePublicAndPrometheusRequiresTokenByDefault() throws Exception {
        TestWorkflows.ensureSecurityWebhook(workflows);
        mvc.perform(get("/webhook/security-hook")).andExpect(status().isOk());
        mvc.perform(post("/webhook/security-hook").header(HttpHeaders.AUTHORIZATION, "Bearer provider-token")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isOk());
        mvc.perform(get("/actuator/prometheus")).andExpect(status().isUnauthorized());
        mvc.perform(get("/actuator/prometheus").with(bearer())).andExpect(status().isOk());
    }
}
