package com.cba.teller;

import com.cba.common.exception.CbaException;
import com.cba.office.StaffRepository;
import com.cba.user.PlatformUser;
import com.cba.user.PlatformUserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.AuditorAware;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.UUID;

/**
 * Who may use a till session (T.2, plan {@code docs/plans/2026-12-21-t2-till-ownership.md}). A session belongs to
 * its cashier, and a cashier is a staff record; the signed-in user is matched to staff through
 * {@code platform_users.staff_id} (Fineract's {@code m_appuser.staff_id}).
 * <ul>
 *   <li>Cash in or out — counter, loan, term-deposit funding — only by the cashier's own user (D1a).</li>
 *   <li>Opening and closing — the cashier, or an ADMIN (head teller issuing a float, closing an abandoned till;
 *       D2a).</li>
 * </ul>
 * The caller comes only from the security context, never from the request: the Keycloak {@code sub} against
 * {@code platform_users.keycloak_id}, else the signed-in name against {@code username} (D3a). A cashier whose
 * {@code staff_id} isn't a staff record (free text, before T.2) can't be used by anyone (D4a).
 */
@Component
@RequiredArgsConstructor
public class TillOperator {

    private final PlatformUserRepository userRepository;
    private final StaffRepository staffRepository;
    private final AuditorAware<String> auditorAware;

    /** The signed-in name recorded on cash rows and sessions — the same identity the audit log uses. */
    public String actor() {
        return auditorAware.getCurrentAuditor().orElse("system");
    }

    /** Refuses unless the caller is the session's cashier (D1a). */
    public void requireCashier(TellerSession session) {
        UUID cashierStaff = cashierStaff(session.getCashier());
        UUID callerStaff = callerStaff();
        if (!cashierStaff.equals(callerStaff)) {
            throw CbaException.forbidden("SESSION_NOT_OWNED",
                    "This till session belongs to another cashier; only that cashier can put cash through it");
        }
    }

    /**
     * Refuses unless the caller is the session's cashier or an ADMIN (D2a).
     *
     * @return true when the caller is the cashier, false when an ADMIN acts on someone else's till
     */
    public boolean requireCashierOrAdmin(TellerSession session) {
        if (isAdmin()) {
            UUID cashierStaff = staffOf(session.getCashier());
            UUID callerStaff = currentUser().map(TillOperator::staffIdOf).orElse(null);
            return cashierStaff != null && cashierStaff.equals(callerStaff);
        }
        requireCashier(session);
        return true;
    }

    private UUID cashierStaff(Cashier cashier) {
        UUID staff = staffOf(cashier);
        if (staff == null) {
            throw CbaException.forbidden("CASHIER_NOT_LINKED",
                    "This till's cashier isn't a staff record; reassign the cashier to a staff member first");
        }
        return staff;
    }

    private UUID callerStaff() {
        UUID staff = currentUser().map(TillOperator::staffIdOf).orElse(null);
        if (staff == null) {
            throw CbaException.forbidden("USER_NOT_LINKED",
                    "Your user isn't linked to a staff record, so it can't be a till's cashier; ask an administrator");
        }
        return staff;
    }

    /** The cashier's staff id, or null when it isn't an existing staff record (free text before T.2). */
    private UUID staffOf(Cashier cashier) {
        UUID id = parse(cashier.getStaffId());
        return id != null && staffRepository.existsById(id) ? id : null;
    }

    private Optional<PlatformUser> currentUser() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated()) {
            return Optional.empty();
        }
        if (auth.getPrincipal() instanceof Jwt jwt && jwt.getSubject() != null) {
            Optional<PlatformUser> bySubject = userRepository.findByKeycloakId(jwt.getSubject());
            if (bySubject.isPresent()) {
                return bySubject;
            }
        }
        return auditorAware.getCurrentAuditor().flatMap(userRepository::findByUsername);
    }

    private static boolean isAdmin() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getAuthorities().stream().anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()));
    }

    private static UUID staffIdOf(PlatformUser user) {
        return user.getStaff() == null ? null : user.getStaff().getId();
    }

    static UUID parse(String staffId) {
        if (staffId == null) {
            return null;
        }
        try {
            return UUID.fromString(staffId.trim());
        } catch (IllegalArgumentException notAUuid) {
            return null;
        }
    }
}
