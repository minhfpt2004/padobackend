package com.oneforall.padobackend.service;

import com.oneforall.padobackend.dto.CreateMembershipPaymentRequest;
import com.oneforall.padobackend.dto.MembershipPaymentResponse;
import com.oneforall.padobackend.dto.MockPaymentConfirmationResponse;
import com.oneforall.padobackend.dto.PaymentWebhookRequest;
import com.oneforall.padobackend.dto.SePayWebhookRequest;
import com.oneforall.padobackend.dto.UserMembershipResponse;
import com.oneforall.padobackend.entity.AuditEventType;
import com.oneforall.padobackend.entity.AuditTargetType;
import com.oneforall.padobackend.entity.BillingCycle;
import com.oneforall.padobackend.entity.MembershipPayment;
import com.oneforall.padobackend.entity.MembershipPlan;
import com.oneforall.padobackend.entity.MembershipPlanStatus;
import com.oneforall.padobackend.entity.PaymentStatus;
import com.oneforall.padobackend.entity.PaymentMethod;
import com.oneforall.padobackend.entity.User;
import com.oneforall.padobackend.entity.Role;
import com.oneforall.padobackend.entity.FinancialTransaction;
import com.oneforall.padobackend.entity.TransactionActorRole;
import com.oneforall.padobackend.entity.TransactionEventType;
import com.oneforall.padobackend.entity.TransactionReasonCode;
import com.oneforall.padobackend.entity.TransactionReferenceType;
import com.oneforall.padobackend.entity.TransactionStatus;
import com.oneforall.padobackend.exception.BadRequestException;
import com.oneforall.padobackend.exception.ConflictException;
import com.oneforall.padobackend.exception.ResourceNotFoundException;
import com.oneforall.padobackend.exception.ForbiddenException;
import com.oneforall.padobackend.exception.PaymentMismatchException;
import com.oneforall.padobackend.exception.TransactionExpiredException;
import com.oneforall.padobackend.repository.MembershipPaymentRepository;
import com.oneforall.padobackend.repository.MembershipPlanRepository;
import com.oneforall.padobackend.repository.UserRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Propagation;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

@Service
public class MembershipPaymentService {
    private static final Pattern SEPAY_PAYMENT_CODE = Pattern.compile(
            "(?i)(?<![A-Z0-9])PADO[A-Z0-9]{16}(?![A-Z0-9])");
    private final MembershipPlanRepository plans;
    private final MembershipPaymentRepository payments;
    private final UserRepository users;
    private final AuditService auditService;
    private final BoostBalanceService boostBalanceService;
    private final FinancialTransactionService ledger;
    private final boolean mockPaymentEnabled;
    private final String paymentWebhookSecret;
    private final String vietQrBankId;
    private final String vietQrBankName;
    private final String vietQrAccountNumber;
    private final String vietQrAccountName;
    private final String vietQrTemplate;

    public MembershipPaymentService(MembershipPlanRepository plans, MembershipPaymentRepository payments,
                                    UserRepository users, AuditService auditService,
                                    BoostBalanceService boostBalanceService, FinancialTransactionService ledger,
                                    @Value("${app.payment.mock-enabled:true}") boolean mockPaymentEnabled,
                                    @Value("${app.payment.webhook-secret:}") String paymentWebhookSecret,
                                    @Value("${app.payment.vietqr.bank-id:}") String vietQrBankId,
                                    @Value("${app.payment.vietqr.bank-name:}") String vietQrBankName,
                                    @Value("${app.payment.vietqr.account-number:}") String vietQrAccountNumber,
                                    @Value("${app.payment.vietqr.account-name:}") String vietQrAccountName,
                                    @Value("${app.payment.vietqr.template:compact2}") String vietQrTemplate) {
        this.plans = plans;
        this.payments = payments;
        this.users = users;
        this.auditService = auditService;
        this.boostBalanceService = boostBalanceService;
        this.ledger = ledger;
        this.mockPaymentEnabled = mockPaymentEnabled;
        this.paymentWebhookSecret = paymentWebhookSecret.trim();
        this.vietQrBankId = vietQrBankId.trim();
        this.vietQrBankName = vietQrBankName.trim();
        this.vietQrAccountNumber = vietQrAccountNumber.trim();
        this.vietQrAccountName = vietQrAccountName.trim();
        this.vietQrTemplate = vietQrTemplate.trim();
    }

    @Transactional(readOnly = true)
    public UserMembershipResponse currentMembership(String email) {
        return UserMembershipResponse.from(requireUser(email));
    }

    @Transactional
    public MembershipPaymentResponse create(String email, CreateMembershipPaymentRequest request,
                                            String idempotencyKey) {
        User user = requireUser(email);
        users.findByIdForUpdate(user.getId())
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));
        String code = request.planCode().trim().toUpperCase(Locale.ROOT);
        var key = FinancialTransactionService.CreationKey.from(TransactionReferenceType.MEMBERSHIP_PAYMENT,
                user.getId(), idempotencyKey, code, request.paymentMethod());
        if (key.scope() != null) {
            var replay = ledger.replay(key);
            if (replay.isPresent()) return response(payments.findById(replay.get()).orElseThrow());
        }
        MembershipPlan plan = plans.findById(code)
                .orElseThrow(() -> new ResourceNotFoundException("Membership plan not found"));
        if (plan.getStatus() != MembershipPlanStatus.ACTIVE) {
            throw new BadRequestException("Membership plan is not available");
        }
        if (plan.getPrice().signum() <= 0 || plan.getBillingCycle() == BillingCycle.LIFETIME) {
            throw new BadRequestException("This membership plan does not require payment");
        }
        if (!mockPaymentEnabled && request.paymentMethod() != PaymentMethod.QR) {
            throw new BadRequestException("Only VietQR payment is currently available");
        }
        if (request.paymentMethod() == PaymentMethod.QR) requireVietQrConfigured();

        String paymentCode = "PADO" + UUID.randomUUID().toString().replace("-", "")
                .substring(0, 16).toUpperCase(Locale.ROOT);
        return response(createPending(user, plan, request.paymentMethod(), mockPaymentEnabled,
                paymentCode, key, ledger.now()));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public long simulateSeedPayment(User payer, MembershipPlan plan, String paymentCode, String batchKey,
                                    Instant createdAt, Instant paidAt) {
        if (!paymentCode.startsWith(MembershipPayment.SEED_PAYMENT_CODE_PREFIX)
                || !batchKey.startsWith("SEED:MEMBERSHIP:") || !paidAt.isAfter(createdAt)) {
            throw new IllegalArgumentException("Invalid membership seed payment identity or timestamps");
        }
        var key = FinancialTransactionService.CreationKey.from(TransactionReferenceType.MEMBERSHIP_PAYMENT,
                payer.getId(), batchKey, plan.getCode(), PaymentMethod.QR);
        var seedKey = new FinancialTransactionService.CreationKey(batchKey, key.fingerprint());
        var payment = createPending(payer, plan, PaymentMethod.QR, true, paymentCode, seedKey, createdAt);
        confirmAt(lockPayment(payment.getId(), payer.getId()), payer, TransactionActorRole.PAYER,
                "Simulated membership seed payment", false, paidAt);
        return payment.getId();
    }

    private MembershipPayment createPending(User user, MembershipPlan plan, PaymentMethod method, boolean mock,
                                            String paymentCode, FinancialTransactionService.CreationKey key,
                                            Instant now) {
        MembershipPayment payment = new MembershipPayment();
        payment.setPaymentCode(paymentCode);
        payment.setUserId(user.getId());
        payment.setUserEmail(user.getEmail());
        payment.setPlanCode(plan.getCode());
        payment.setPlanName(plan.getName());
        payment.setAmount(plan.getPrice());
        payment.setBoostQuotaSnapshot(plan.getBoostQuota());
        payment.setPaymentMethod(method);
        payment.setStatus(PaymentStatus.PENDING);
        payment.setMockPayment(mock);
        payment.setCreatedAt(now);
        MembershipPayment saved = payments.save(payment);
        ledger.createPayment(saved, plan, user, key, now);
        auditPayment(AuditEventType.MEMBERSHIP_PAYMENT_CREATED, user, saved, now);
        return saved;
    }

    @Transactional(readOnly = true)
    public List<MembershipPaymentResponse> history(String email) {
        User user = requireUser(email);
        return payments.findByUserIdOrderByCreatedAtDesc(user.getId()).stream()
                .map(this::response).toList();
    }

    @Transactional(readOnly = true)
    public MembershipPaymentResponse findOne(String email, Long paymentId) {
        User user = requireUser(email);
        return payments.findById(paymentId)
                .filter(payment -> payment.getUserId().equals(user.getId()))
                .map(this::response)
                .orElseThrow(() -> new ResourceNotFoundException("Payment not found"));
    }

    @Transactional(noRollbackFor = TransactionExpiredException.class)
    public MockPaymentConfirmationResponse confirmMock(String email, Long paymentId) {
        if (!mockPaymentEnabled) throw new ConflictException("Mock payment confirmation is disabled");
        User user = requireUser(email);
        LockedPayment locked = lockPayment(paymentId, user.getId());
        if (!locked.payment().isMockPayment()) {
            throw new ConflictException("This payment does not support mock confirmation");
        }
        return confirm(locked, user, TransactionActorRole.PAYER, null, false);
    }

    @Transactional(noRollbackFor = TransactionExpiredException.class)
    public MockPaymentConfirmationResponse confirmByAdmin(Long paymentId, String adminEmail) {
        User admin = requireAdmin(adminEmail);
        return confirm(lockPayment(paymentId, null), admin, TransactionActorRole.ADMIN,
                "Manual receipt confirmation", false);
    }

    @Transactional(noRollbackFor = TransactionExpiredException.class)
    public MockPaymentConfirmationResponse confirmByAdmin(Long paymentId, String adminEmail, String reason) {
        User admin = requireAdmin(adminEmail);
        String normalized = requiredReason(reason);
        return confirm(lockPayment(paymentId, null), admin, TransactionActorRole.ADMIN, normalized, true);
    }

    @Transactional(noRollbackFor = {TransactionExpiredException.class, PaymentMismatchException.class})
    public MockPaymentConfirmationResponse confirmByProvider(PaymentWebhookRequest request, String suppliedSecret) {
        requireValidWebhookSecret(suppliedSecret);
        return confirmVerifiedProvider(request.transferContent(), request.amount(),
                request.providerTransactionId().trim());
    }

    @Transactional(noRollbackFor = {TransactionExpiredException.class, PaymentMismatchException.class})
    public void confirmBySePay(SePayWebhookRequest request) {
        requireValidSePayPayload(request);
        if (!"in".equalsIgnoreCase(request.transferType())) return;

        String paymentCode = extractSePayPaymentCode(request);
        if (paymentCode == null) return;
        confirmVerifiedProvider(paymentCode, request.transferAmount(), "SEPAY-" + request.id());
    }

    private MockPaymentConfirmationResponse confirmVerifiedProvider(String transferContent,
                                                                    java.math.BigDecimal amount,
                                                                    String providerTransactionId) {
        String paymentCode = transferContent.replaceAll("[^A-Za-z0-9]", "")
                .toUpperCase(Locale.ROOT);
        MembershipPayment snapshot = payments.findByPaymentCodeIgnoreCase(paymentCode)
                .orElseThrow(() -> new ResourceNotFoundException("Payment not found"));
        LockedPayment locked = lockPayment(snapshot.getId(), null);
        if (locked.payment().getAmount().compareTo(amount) != 0) {
            Instant now = ledger.now();
            String reason = "Provider amount mismatch: " + providerTransactionId;
            ledger.rejectProviderPayment(locked.transaction(), reason, now);
            locked.payment().setStatus(PaymentStatus.FAILED);
            auditPayment(AuditEventType.MEMBERSHIP_PAYMENT_REJECTED, null, locked.payment(), now);
            throw new PaymentMismatchException("Transferred amount does not match the payment amount");
        }
        String reason = "Provider webhook: " + providerTransactionId;
        return confirm(locked, null, TransactionActorRole.PROVIDER, reason, true);
    }

    private void requireValidSePayPayload(SePayWebhookRequest request) {
        if (request == null || request.id() == null || request.id() <= 0 || request.transferType() == null
                || request.transferAmount() == null || request.transferAmount().signum() <= 0
                || request.accountNumber() == null || request.accountNumber().isBlank()) {
            throw new BadRequestException("Invalid SePay webhook payload");
        }
        String expectedAccount = vietQrAccountNumber.replaceAll("[^A-Za-z0-9]", "");
        String actualAccount = request.accountNumber().replaceAll("[^A-Za-z0-9]", "");
        if (expectedAccount.isBlank() || !expectedAccount.equalsIgnoreCase(actualAccount)) {
            throw new BadRequestException("SePay transaction belongs to an unexpected bank account");
        }
    }

    private String extractSePayPaymentCode(SePayWebhookRequest request) {
        for (String candidate : List.of(
                Objects.requireNonNullElse(request.code(), ""),
                Objects.requireNonNullElse(request.content(), ""),
                Objects.requireNonNullElse(request.description(), ""))) {
            var matcher = SEPAY_PAYMENT_CODE.matcher(candidate);
            if (matcher.find()) return matcher.group().toUpperCase(Locale.ROOT);
        }
        return null;
    }

    private void requireValidWebhookSecret(String suppliedSecret) {
        if (paymentWebhookSecret.isEmpty() || suppliedSecret == null
                || !MessageDigest.isEqual(paymentWebhookSecret.getBytes(StandardCharsets.UTF_8),
                suppliedSecret.getBytes(StandardCharsets.UTF_8))) {
            throw new ForbiddenException("Invalid payment webhook credentials");
        }
    }

    private MockPaymentConfirmationResponse confirm(LockedPayment locked, User actor,
                                                    TransactionActorRole role, String reason, boolean verifyReplay) {
        return confirmAt(locked, actor, role, reason, verifyReplay, ledger.now());
    }

    private MockPaymentConfirmationResponse confirmAt(LockedPayment locked, User actor, TransactionActorRole role,
                                                      String reason, boolean verifyReplay, Instant now) {
        MembershipPayment payment = locked.payment();
        FinancialTransaction transaction = locked.transaction();
        if (expireLocked(locked, now)) throw new TransactionExpiredException();
        User user = users.findById(payment.getUserId())
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));
        if (transaction.getStatus() == TransactionStatus.SUCCEEDED) {
            if (verifyReplay) ledger.verifyReplayReason(transaction, TransactionEventType.PAYMENT_CONFIRMED, reason);
        } else {
            if (transaction.getStatus() != TransactionStatus.PENDING) {
                throw new ConflictException("Terminal payment cannot be confirmed");
            }
            MembershipPlan plan = plans.findById(payment.getPlanCode())
                    .orElseThrow(() -> new ResourceNotFoundException("Membership plan not found"));
            if (FinancialTransactionService.paymentType(plan) != transaction.getType()) {
                throw new ConflictException("Payment plan type changed after this attempt was created");
            }
            ledger.confirmPayment(transaction, actor, role, reason, now);
            payment.setStatus(PaymentStatus.PAID);
            payment.setPaidAt(now);
            auditPayment(AuditEventType.MEMBERSHIP_PAYMENT_CONFIRMED, actor, payment, now);
            int boostQuota = Objects.requireNonNullElse(payment.getBoostQuotaSnapshot(), plan.getBoostQuota());
            BoostBalanceService.MembershipCreditResult credit = boostBalanceService
                    .creditMembershipAt(user.getId(), actor, boostQuota, payment.getId(), now);
            user = credit.beneficiary();
            activateMembership(user, plan, now);
            auditBenefits(actor, user, plan, payment, now);
        }
        return new MockPaymentConfirmationResponse(response(payment), UserMembershipResponse.from(user));
    }

    @Transactional(noRollbackFor = TransactionExpiredException.class)
    public MembershipPaymentResponse cancel(String email, Long paymentId) {
        User user = requireUser(email);
        return cancel(lockPayment(paymentId, user.getId()), user, TransactionActorRole.PAYER,
                TransactionReasonCode.USER_CANCELLED, null);
    }

    @Transactional(noRollbackFor = TransactionExpiredException.class)
    public MembershipPaymentResponse cancelByAdmin(Long paymentId, String adminEmail, String reason) {
        User admin = requireAdmin(adminEmail);
        String normalized = requiredReason(reason);
        return cancel(lockPayment(paymentId, null), admin, TransactionActorRole.ADMIN,
                TransactionReasonCode.ADMIN_CANCELLED, normalized);
    }

    private MembershipPaymentResponse cancel(LockedPayment locked, User actor, TransactionActorRole role,
                                             TransactionReasonCode code, String reason) {
        FinancialTransaction transaction = locked.transaction();
        Instant now = ledger.now();
        if (expireLocked(locked, now)) throw new TransactionExpiredException();
        if (transaction.getStatus() == TransactionStatus.CANCELLED) {
            if (transaction.getReasonCode() == code && Objects.equals(transaction.getReason(), reason)
                    || role == TransactionActorRole.PAYER
                    && transaction.getReasonCode() == TransactionReasonCode.LEGACY_CANCELLED) {
                return response(locked.payment());
            }
            throw new ConflictException("Payment was already cancelled with a different reason");
        }
        ledger.cancel(transaction, actor, role, code, reason, now, Map.of());
        locked.payment().setStatus(PaymentStatus.CANCELLED);
        auditPayment(AuditEventType.MEMBERSHIP_PAYMENT_CANCELLED, actor, locked.payment());
        return response(locked.payment());
    }

    @Transactional(noRollbackFor = TransactionExpiredException.class)
    public MembershipPaymentResponse rejectByAdmin(Long paymentId, String adminEmail, TransactionReasonCode code,
                                                    String reason) {
        User admin = requireAdmin(adminEmail);
        if (code != TransactionReasonCode.ADMIN_REJECTED && code != TransactionReasonCode.PAYMENT_MISMATCH) {
            throw new BadRequestException("Invalid admin payment rejection code");
        }
        String normalizedReason = requiredReason(reason);
        LockedPayment locked = lockPayment(paymentId, null);
        Instant now = ledger.now();
        if (expireLocked(locked, now)) throw new TransactionExpiredException();
        if (locked.transaction().getStatus() == TransactionStatus.FAILED
                && locked.transaction().getReasonCode() == code
                && normalizedReason.equals(locked.transaction().getReason())) return response(locked.payment());
        ledger.rejectPayment(locked.transaction(), admin, code, normalizedReason, now);
        locked.payment().setStatus(PaymentStatus.FAILED);
        auditPayment(AuditEventType.MEMBERSHIP_PAYMENT_REJECTED, admin, locked.payment());
        return response(locked.payment());
    }

    private static String requiredReason(String reason) {
        if (reason == null || reason.isBlank() || reason.trim().length() > 2000) {
            throw new BadRequestException("An admin payment action requires a reason of up to 2000 characters");
        }
        return reason.trim();
    }

    @Transactional
    public boolean expire(Long paymentId) {
        return expireBefore(paymentId, ledger.now());
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean expire(Long paymentId, Instant cutoff) {
        return expireBefore(paymentId, cutoff);
    }

    private boolean expireBefore(Long paymentId, Instant cutoff) {
        LockedPayment locked = lockPayment(paymentId, null);
        return ledger.due(locked.transaction(), cutoff) && expireLocked(locked, ledger.now());
    }

    private boolean expireLocked(LockedPayment locked, Instant now) {
        if (!ledger.due(locked.transaction(), now)) return false;
        ledger.timeout(locked.transaction(), now);
        locked.payment().setStatus(PaymentStatus.FAILED);
        auditPayment(AuditEventType.MEMBERSHIP_PAYMENT_TIMED_OUT, null, locked.payment());
        return true;
    }

    private LockedPayment lockPayment(Long id, Long ownerId) {
        payments.findUserId(id).filter(userId -> ownerId == null || ownerId.equals(userId))
                .orElseThrow(() -> new ResourceNotFoundException("Payment not found"));
        FinancialTransaction transaction = ledger.lockPayment(id);
        MembershipPayment payment = payments.findLockedById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Payment not found"));
        PaymentStatus expected = switch (transaction.getStatus()) {
            case PENDING -> PaymentStatus.PENDING;
            case SUCCEEDED -> PaymentStatus.PAID;
            case CANCELLED -> PaymentStatus.CANCELLED;
            case FAILED -> PaymentStatus.FAILED;
            case PROCESSING, REFUNDED -> throw new ConflictException("Unsupported payment transaction state");
        };
        if (payment.getStatus() != expected) throw new ConflictException("Payment and ledger states need reconciliation");
        return new LockedPayment(transaction, payment);
    }

    private record LockedPayment(FinancialTransaction transaction, MembershipPayment payment) {
    }

    @Transactional(readOnly = true)
    public List<MembershipPaymentResponse> allPayments() {
        return payments.findAllByOrderByCreatedAtDesc().stream()
                .map(this::response).toList();
    }

    private MembershipPaymentResponse response(MembershipPayment payment) {
        if (payment.getPaymentMethod() != PaymentMethod.QR || payment.getStatus() == PaymentStatus.FAILED
                || payment.isSeedSimulation()) {
            return MembershipPaymentResponse.from(payment, null, null, null, null, null);
        }
        String content = payment.getPaymentCode().replaceAll("[^A-Za-z0-9]", "");
        String amount = payment.getAmount().stripTrailingZeros().toPlainString();
        String qrUrl = "https://img.vietqr.io/image/" + encodePath(vietQrBankId) + "-"
                + encodePath(vietQrAccountNumber) + "-" + encodePath(vietQrTemplate)
                + ".png?amount=" + encode(amount)
                + "&addInfo=" + encode(content)
                + "&accountName=" + encode(vietQrAccountName);
        return MembershipPaymentResponse.from(payment, qrUrl, content, vietQrBankName,
                vietQrAccountNumber, vietQrAccountName);
    }

    private void requireVietQrConfigured() {
        if (!vietQrBankId.matches("\\d{6}") || !vietQrAccountNumber.matches("[A-Za-z0-9]{6,19}")
                || vietQrAccountName.isBlank() || vietQrTemplate.isBlank()) {
            throw new IllegalStateException("VietQR receiving account is not configured correctly");
        }
    }

    private String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private String encodePath(String value) {
        return value.replaceAll("[^A-Za-z0-9_]", "");
    }

    private void activateMembership(User user, MembershipPlan plan, Instant now) {
        if (plan.getBillingCycle() == BillingCycle.PER_USE) return;

        user.setMembershipPlan(plan);
        user.setMembershipStartedAt(now);
        user.setMembershipExpiresAt(switch (plan.getBillingCycle()) {
            case MONTHLY -> now.plus(30, ChronoUnit.DAYS);
            case YEARLY -> now.plus(365, ChronoUnit.DAYS);
            case LIFETIME, PER_USE -> null;
        });
    }

    private void auditPayment(AuditEventType type, User actor, MembershipPayment payment) {
        auditPayment(type, actor, payment, null);
    }

    private void auditPayment(AuditEventType type, User actor, MembershipPayment payment, Instant occurredAt) {
        var metadata = Map.<String, Object>of(
                "beneficiaryUserId", payment.getUserId(),
                "planCode", payment.getPlanCode(),
                "amount", payment.getAmount(),
                "paymentMethod", payment.getPaymentMethod().name(),
                "status", payment.getStatus().name(),
                "seedSimulation", payment.isSeedSimulation()
        );
        if (actor == null) {
            auditService.recordSystemSuccessAt(type, AuditTargetType.MEMBERSHIP_PAYMENT, payment.getId(), metadata, occurredAt);
        } else {
            auditService.recordSuccessAt(type, actor, AuditTargetType.MEMBERSHIP_PAYMENT, payment.getId(), metadata, occurredAt);
        }
    }

    private void auditBenefits(User actor, User beneficiary, MembershipPlan plan,
                               MembershipPayment payment, Instant occurredAt) {
        if (plan.getBillingCycle() != BillingCycle.PER_USE) {
            var metadata = Map.<String, Object>of(
                    "paymentId", payment.getId(),
                    "planCode", plan.getCode(),
                    "expiresAt", String.valueOf(beneficiary.getMembershipExpiresAt())
            );
            if (actor == null) {
                auditService.recordSystemSuccessAt(AuditEventType.MEMBERSHIP_ACTIVATED,
                        AuditTargetType.USER, beneficiary.getId(), metadata, occurredAt);
            } else {
                auditService.recordSuccessAt(AuditEventType.MEMBERSHIP_ACTIVATED, actor,
                        AuditTargetType.USER, beneficiary.getId(), metadata, occurredAt);
            }
        }
    }

    private User requireUser(String email) {
        return users.findByEmailIgnoreCase(email)
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));
    }

    private User requireAdmin(String email) {
        User user = requireUser(email);
        if (user.getRole() != Role.ADMIN) throw new ForbiddenException("Admin is required");
        return user;
    }
}
