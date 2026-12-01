package com.oneforall.padobackend.service;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.URI;

import static org.assertj.core.api.Assertions.assertThat;

class AppsScriptRegistrationEmailServiceTests {
    @ParameterizedTest
    @ValueSource(strings = {
            "https://script.google.com/macros/s/deployment-id/exec",
            "https://script.google.com/a/macros/example.edu.vn/s/deployment-id/exec"
    })
    void acceptsPersonalAndWorkspaceDeploymentUrls(String url) {
        assertThat(AppsScriptRegistrationEmailService.isWebAppEndpoint(URI.create(url))).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "https://script.google.com/a/macros/example.edu.vn/s/deployment-id/dev",
            "https://script.google.com.example.test/a/macros/example.edu.vn/s/deployment-id/exec"
    })
    void rejectsDevelopmentAndExternalUrls(String url) {
        assertThat(AppsScriptRegistrationEmailService.isWebAppEndpoint(URI.create(url))).isFalse();
    }
}
