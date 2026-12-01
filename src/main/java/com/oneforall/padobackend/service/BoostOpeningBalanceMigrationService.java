package com.oneforall.padobackend.service;

import com.oneforall.padobackend.entity.AppSchemaMigration;
import com.oneforall.padobackend.entity.AuditEventType;
import com.oneforall.padobackend.entity.AuditTargetType;
import com.oneforall.padobackend.entity.BoostLedgerEntry;
import com.oneforall.padobackend.entity.User;
import com.oneforall.padobackend.repository.AppSchemaMigrationRepository;
import com.oneforall.padobackend.repository.BoostLedgerRepository;
import com.oneforall.padobackend.repository.UserRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

@Service
public class BoostOpeningBalanceMigrationService {
    public static final String MIGRATION_VERSION = "P0_06_BOOST_LEDGER_V1";

    private final UserRepository users;
    private final BoostLedgerRepository ledger;
    private final AppSchemaMigrationRepository migrations;
    private final AuditService auditService;
    private final Clock clock;

    public BoostOpeningBalanceMigrationService(UserRepository users,
                                               BoostLedgerRepository ledger,
                                               AppSchemaMigrationRepository migrations,
                                               AuditService auditService,
                                               Clock clock) {
        this.users = users;
        this.ledger = ledger;
        this.migrations = migrations;
        this.auditService = auditService;
        this.clock = clock;
    }

    @Transactional
    public MigrationResult migrateIfNeeded() {
        if (migrations.existsById(MIGRATION_VERSION)) return MigrationResult.skipped();

        Instant migratedAt = clock.instant();
        int migratedUsers = 0;
        long totalOpeningBalance = 0;
        int skippedUsersWithLedger = 0;

        for (User candidate : users.findByBoostBalanceGreaterThan(0)) {
            User lockedUser = users.findByIdForUpdate(candidate.getId()).orElse(null);
            if (lockedUser == null || lockedUser.getBoostBalance() <= 0) continue;
            if (ledger.existsByUserId(lockedUser.getId())) {
                skippedUsersWithLedger++;
                continue;
            }
            ledger.save(BoostLedgerEntry.openingBalance(
                    lockedUser, lockedUser.getBoostBalance(), migratedAt));
            migratedUsers++;
            totalOpeningBalance += lockedUser.getBoostBalance();
        }
        ledger.flush();

        String summary = "users=" + migratedUsers
                + ", totalOpeningBalance=" + totalOpeningBalance
                + ", skippedUsersWithLedger=" + skippedUsersWithLedger;
        migrations.save(new AppSchemaMigration(MIGRATION_VERSION, migratedAt, summary));

        if (migratedUsers > 0) {
            Map<String, Object> metadata = new LinkedHashMap<>();
            metadata.put("migrationVersion", MIGRATION_VERSION);
            metadata.put("migratedUserCount", migratedUsers);
            metadata.put("totalOpeningBalance", totalOpeningBalance);
            metadata.put("skippedUsersWithLedger", skippedUsersWithLedger);
            auditService.recordSystemSuccess(AuditEventType.BOOST_OPENING_BALANCE_MIGRATED,
                    AuditTargetType.SYSTEM, "boost-ledger-opening-balance", metadata);
        }

        return new MigrationResult(
                true, migratedUsers, totalOpeningBalance, skippedUsersWithLedger);
    }

    public record MigrationResult(
            boolean applied,
            int migratedUserCount,
            long totalOpeningBalance,
            int skippedUserCount
    ) {
        static MigrationResult skipped() {
            return new MigrationResult(false, 0, 0, 0);
        }
    }
}
