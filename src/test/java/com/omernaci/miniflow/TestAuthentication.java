package com.omernaci.miniflow;

import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;

final class TestAuthentication {

    static final String USERNAME = "test-admin";
    static final String PASSWORD = "test-only-password";
    static final String TOKEN = "test-only-token";

    private TestAuthentication() {
    }

    static RequestPostProcessor admin() {
        return request -> {
            var authentication = UsernamePasswordAuthenticationToken.authenticated(USERNAME, null,
                    AuthorityUtils.createAuthorityList("ROLE_ADMIN"));
            var session = new MockHttpSession(request.getServletContext());
            session.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY,
                    new SecurityContextImpl(authentication));
            request.setSession(session);
            return csrf().postProcessRequest(request);
        };
    }

    static RequestPostProcessor bearer() {
        return request -> {
            request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer " + TOKEN);
            return request;
        };
    }
}
