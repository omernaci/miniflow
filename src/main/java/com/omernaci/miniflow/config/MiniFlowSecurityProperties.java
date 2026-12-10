package com.omernaci.miniflow.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("miniflow.security")
record MiniFlowSecurityProperties(String adminUsername, String adminPassword, String apiToken,
                                  boolean webhookPublic, boolean prometheusPublic) {
}
