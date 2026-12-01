package com.oneforall.padobackend;

import com.oneforall.padobackend.entity.AuditEvent;
import com.oneforall.padobackend.entity.AuditEventType;
import com.oneforall.padobackend.entity.BoostLedgerEntry;
import com.oneforall.padobackend.entity.BoostSourceType;
import com.oneforall.padobackend.entity.Role;
import com.oneforall.padobackend.entity.User;
import com.oneforall.padobackend.repository.AuditEventRepository;
import com.oneforall.padobackend.repository.BoostLedgerRepository;
import com.oneforall.padobackend.repository.UserRepository;
import com.oneforall.padobackend.security.JwtService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.BEFORE_CLASS)
class AdminBoostApiIntegrationTests {
    @Autowired
    MockMvc mvc;

    @Autowired
    UserRepository users;

    @Autowired
    BoostLedgerRepository ledger;

    @Autowired
    AuditEventRepository auditEvents;

    @Autowired
    JwtService jwtService;

    @Test
    void adminAdjustsPositiveAndNegativeBalanceWithIdempotentReplayAndHistory() throws Exception {
        User admin = saveUser("boost-adjust-admin-" + suffix() + "@pado.test", Role.ADMIN, 0);
        User beneficiary = saveUser("boost-adjust-user-" + suffix() + "@pado.test", Role.USER, 2);
        String token = jwtService.generateToken(admin);
        String key = operationKey();
        String requestId = "req-boost-adjust-" + suffix();

        mvc.perform(post("/api/admin/users/{userId}/boost-adjustments", beneficiary.getId())
                        .header("Authorization", bearer(token))
                        .header("Idempotency-Key", key)
                        .header("X-Request-ID", requestId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"delta":5,"reason":"  Bồi hoàn lỗi hiển thị  "}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ledgerEntryId").isNumber())
                .andExpect(jsonPath("$.userId").value(beneficiary.getId()))
                .andExpect(jsonPath("$.delta").value(5))
                .andExpect(jsonPath("$.balanceBefore").value(2))
                .andExpect(jsonPath("$.balanceAfter").value(7))
                .andExpect(jsonPath("$.reason").value("Bồi hoàn lỗi hiển thị"))
                .andExpect(jsonPath("$.replayed").value(false));

        BoostLedgerEntry adjustment = ledger.findByUserIdAndOperationKey(beneficiary.getId(), key)
                .orElseThrow();
        mvc.perform(post("/api/admin/users/{userId}/boost-adjustments", beneficiary.getId())
                        .header("Authorization", bearer(token))
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"delta":5,"reason":"Bồi hoàn lỗi hiển thị"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ledgerEntryId").value(adjustment.getId()))
                .andExpect(jsonPath("$.balanceAfter").value(7))
                .andExpect(jsonPath("$.replayed").value(true));

        mvc.perform(post("/api/admin/users/{userId}/boost-adjustments", beneficiary.getId())
                        .header("Authorization", bearer(token))
                        .header("Idempotency-Key", operationKey())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"delta":-3,"reason":"Thu hồi lượt cấp nhầm"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balanceBefore").value(7))
                .andExpect(jsonPath("$.balanceAfter").value(4));

        mvc.perform(get("/api/admin/users/{userId}/boost-ledger", beneficiary.getId())
                        .param("page", "0")
                        .param("size", "1")
                        .header("Authorization", bearer(token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.userId").value(beneficiary.getId()))
                .andExpect(jsonPath("$.currentBalance").value(4))
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].actorUserId").value(admin.getId()))
                .andExpect(jsonPath("$.content[0].sourceType").value("ADMIN_ADJUSTMENT"))
                .andExpect(jsonPath("$.content[0].sourceReference").doesNotExist())
                .andExpect(jsonPath("$.content[0].operationKey").doesNotExist())
                .andExpect(jsonPath("$.totalElements").value(2))
                .andExpect(jsonPath("$.totalPages").value(2));

        assertThat(users.findById(beneficiary.getId()).orElseThrow().getBoostBalance()).isEqualTo(4);
        assertThat(ledger.findByUserIdOrderByCreatedAtDescIdDesc(beneficiary.getId())).hasSize(2);
        List<AuditEvent> audits = adjustmentAudits(beneficiary.getId());
        assertThat(audits).hasSize(2);
        assertThat(audits.getFirst().getMetadata()).doesNotContainKeys("operationKey");
        assertThat(((Number) audits.getFirst().getMetadata().get("beneficiaryUserId")).longValue())
                .isEqualTo(beneficiary.getId());
        assertThat(audits).anySatisfy(event -> assertThat(event.getRequestId()).isEqualTo(requestId));
    }

    @Test
    void rejectsUnauthorizedInvalidConflictingAndNegativeAdjustmentsWithoutMutation() throws Exception {
        User admin = saveUser("boost-adjust-policy-admin-" + suffix() + "@pado.test", Role.ADMIN, 0);
        User ordinary = saveUser("boost-adjust-policy-user-" + suffix() + "@pado.test", Role.USER, 2);
        String adminToken = jwtService.generateToken(admin);
        String userToken = jwtService.generateToken(ordinary);
        String key = operationKey();

        mvc.perform(post("/api/admin/users/{userId}/boost-adjustments", ordinary.getId())
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"delta\":1,\"reason\":\"Support credit\"}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/admin/users/{userId}/boost-adjustments", ordinary.getId())
                        .header("Authorization", bearer(userToken))
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"delta\":1,\"reason\":\"Support credit\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/users/{userId}/boost-ledger", ordinary.getId())
                        .header("Authorization", bearer(userToken)))
                .andExpect(status().isForbidden());

        assertInvalid(adminToken, ordinary.getId(), null,
                "{\"delta\":1,\"reason\":\"Support credit\"}");
        assertInvalid(adminToken, ordinary.getId(), operationKey(),
                "{\"delta\":0,\"reason\":\"Support credit\"}");
        assertInvalid(adminToken, ordinary.getId(), operationKey(),
                "{\"delta\":10001,\"reason\":\"Support credit\"}");
        assertInvalid(adminToken, ordinary.getId(), operationKey(),
                "{\"delta\":1,\"reason\":\" x \"}");

        mvc.perform(post("/api/admin/users/{userId}/boost-adjustments", ordinary.getId())
                        .header("Authorization", bearer(adminToken))
                        .header("Idempotency-Key", operationKey())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"delta\":-3,\"reason\":\"Thu hồi không hợp lệ\"}"))
                .andExpect(status().isConflict());
        mvc.perform(post("/api/admin/users/{userId}/boost-adjustments", Long.MAX_VALUE)
                        .header("Authorization", bearer(adminToken))
                        .header("Idempotency-Key", operationKey())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"delta\":1,\"reason\":\"Support credit\"}"))
                .andExpect(status().isNotFound());

        mvc.perform(post("/api/admin/users/{userId}/boost-adjustments", ordinary.getId())
                        .header("Authorization", bearer(adminToken))
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"delta\":1,\"reason\":\"Support credit\"}"))
                .andExpect(status().isOk());
        mvc.perform(post("/api/admin/users/{userId}/boost-adjustments", ordinary.getId())
                        .header("Authorization", bearer(adminToken))
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"delta\":2,\"reason\":\"Support credit\"}"))
                .andExpect(status().isConflict());

        assertThat(users.findById(ordinary.getId()).orElseThrow().getBoostBalance()).isEqualTo(3);
        assertThat(ledger.findByUserIdOrderByCreatedAtDescIdDesc(ordinary.getId()))
                .singleElement()
                .satisfies(entry -> assertThat(entry.getSourceType())
                        .isEqualTo(BoostSourceType.ADMIN_ADJUSTMENT));
        assertThat(adjustmentAudits(ordinary.getId())).hasSize(1);
    }

    private void assertInvalid(String token, Long userId, String key, String body) throws Exception {
        var request = post("/api/admin/users/{userId}/boost-adjustments", userId)
                .header("Authorization", bearer(token))
                .contentType(MediaType.APPLICATION_JSON)
                .content(body);
        if (key != null) request.header("Idempotency-Key", key);
        mvc.perform(request).andExpect(status().isBadRequest());
    }

    private User saveUser(String email, Role role, int balance) {
        User user = new User();
        user.setEmail(email);
        user.setPasswordHash("not-used-in-this-test");
        user.setRole(role);
        user.setBoostBalance(balance);
        return users.saveAndFlush(user);
    }

    private List<AuditEvent> adjustmentAudits(Long beneficiaryId) {
        return auditEvents.findAll().stream()
                .filter(event -> event.getEventType() == AuditEventType.BOOST_ADMIN_ADJUSTED)
                .filter(event -> beneficiaryId.equals(event.getSubjectUserId()))
                .toList();
    }

    private String operationKey() {
        return "boost-admin-" + UUID.randomUUID();
    }

    private String suffix() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    private String bearer(String token) {
        return "Bearer " + token;
    }
}
