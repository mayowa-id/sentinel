package com.sentinelci;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@AutoConfigureMockMvc
class FoundationIntegrationTest {
    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void healthIsPublicAndApplicationRoutesAreClosed() throws Exception {
        mvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
        mvc.perform(get("/api/v1/session")).andExpect(status().isForbidden());
    }

    @Test
    @Transactional
    void repositoryCannotReferenceAnInstallationInAnotherOrganization() {
        var owner = UUID.randomUUID();
        var other = UUID.randomUUID();
        var installation = UUID.randomUUID();
        jdbc.update("insert into organization (id, name) values (?, ?), (?, ?)",
                owner, "Owner", other, "Other");
        jdbc.update("insert into github_installation (id, organization_id) values (?, ?)",
                installation, owner);
        jdbc.update("insert into repository (id, organization_id, installation_id) values (?, ?, ?)",
                UUID.randomUUID(), owner, installation);
        assertThat(jdbc.queryForObject(
                "select count(*) from repository where organization_id = ?", Long.class, owner))
                .isEqualTo(1L);
        assertThatThrownBy(() -> jdbc.update(
                "insert into repository (id, organization_id, installation_id) values (?, ?, ?)",
                UUID.randomUUID(), other, installation))
                .isInstanceOf(DataIntegrityViolationException.class);
    }
}
