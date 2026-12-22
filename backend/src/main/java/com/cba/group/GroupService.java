package com.cba.group;


import com.cba.common.time.BankTime;
import com.cba.audit.AuditLogService;
import com.cba.audit.AuditValues;
import com.cba.common.exception.CbaException;
import com.cba.customer.Customer;
import com.cba.customer.CustomerRepository;
import com.cba.group.dto.CollectionSheetRequest;
import com.cba.group.dto.GroupRequest;
import com.cba.group.dto.CollectionSheetResponse;
import com.cba.group.dto.GlimAccountResponse;
import com.cba.group.dto.GroupMemberResponse;
import com.cba.group.dto.GroupResponse;
import com.cba.loan.Loan;
import com.cba.loan.LoanRepaymentSchedule;
import com.cba.loan.LoanRepository;
import com.cba.loan.LoanStatus;
import com.cba.office.OfficeRepository;
import com.cba.office.StaffRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class GroupService {

    private final GroupRepository groupRepository;
    private final CenterRepository centerRepository;
    private final GroupMemberRepository memberRepository;
    private final CollectionSheetRepository sheetRepository;

    /** A loan that still runs: collected at meetings. */
    static final List<LoanStatus> RUNNING = List.of(LoanStatus.ACTIVE, LoanStatus.IN_ARREARS);

    /** A loan through the group that isn't finished: applied for, approved or running. Its borrower can't leave. */
    static final List<LoanStatus> OPEN = List.of(LoanStatus.SUBMITTED, LoanStatus.UNDER_REVIEW, LoanStatus.APPROVED,
            LoanStatus.DISBURSED, LoanStatus.ACTIVE, LoanStatus.IN_ARREARS);
    private final OfficeRepository officeRepository;
    private final StaffRepository staffRepository;
    private final CustomerRepository customerRepository;
    private final LoanRepository loanRepository;
    private final AuditLogService auditLogService;

    // ── Groups ───────────────────────────────────────────────────────────────

    @Transactional
    public GroupResponse createGroup(GroupRequest req) {
        Group group = new Group();
        group.setName(req.name());
        group.setExternalId(req.externalId());
        group.setActivationDate(req.activationDate());
        group.setStatus(req.activationDate() != null && !req.activationDate().isAfter(BankTime.today())
                ? Group.Status.ACTIVE : Group.Status.PENDING);

        group.setOffice(officeRepository.findById(req.officeId())
                .orElseThrow(() -> CbaException.notFound("Office", req.officeId().toString())));

        if (req.staffId() != null) {
            group.setStaff(staffRepository.findById(req.staffId())
                    .orElseThrow(() -> CbaException.notFound("Staff", req.staffId().toString())));
        }
        if (req.centerId() != null) {
            group.setCenter(centerRepository.findById(req.centerId())
                    .orElseThrow(() -> CbaException.notFound("Center", req.centerId().toString())));
        }

        Group saved = groupRepository.save(group);
        auditLogService.log("GROUP", saved.getId().toString(), "CREATED", null, "name=" + saved.getName());
        return response(saved);
    }

    /** Every group, or an office's, or (G.1) the groups a customer is an active member of — New Loan's picker. */
    @Transactional(readOnly = true)
    public List<GroupResponse> listGroups(UUID officeId, UUID customerId) {
        List<Group> groups = customerId != null
                ? memberRepository.findByCustomerIdAndActiveTrue(customerId).stream().map(GroupMember::getGroup)
                        .filter(g -> officeId == null || officeId.equals(g.getOffice().getId())).toList()
                : officeId != null
                ? groupRepository.findByOfficeId(officeId)
                : groupRepository.findAll();
        return responses(groups);
    }

    @Transactional(readOnly = true)
    public GroupResponse getGroup(UUID id) {
        return response(findGroupOrThrow(id));
    }

    /** A center's groups, each with its member count (restyle 3a-4a). */
    @Transactional(readOnly = true)
    public List<GroupResponse> listCenterGroups(UUID centerId) {
        requireCenter(centerId);
        return responses(groupRepository.findByCenterId(centerId).stream()
                .sorted(Comparator.comparing(Group::getName, String.CASE_INSENSITIVE_ORDER)).toList());
    }

    /**
     * Edits a group's name, external id, staff, center and office. Status and the activation date are not
     * edited here — a group becomes active only through {@code /activate}, so an edit can't change its state.
     * The office moves only while the group has no active members: members belong to an office, and moving
     * them is a transfer, not an edit.
     */
    @Transactional
    public GroupResponse updateGroup(UUID id, GroupRequest req) {
        Group group = findGroupOrThrow(id);
        if (group.getStatus() == Group.Status.CLOSED) {
            throw CbaException.conflict("GROUP_CLOSED", "A closed group can't be edited");
        }
        if (req.activationDate() != null && !req.activationDate().equals(group.getActivationDate())) {
            throw CbaException.badRequest("ACTIVATION_DATE_NOT_EDITABLE",
                    "The activation date can't be edited; activate a pending group with /activate");
        }
        AuditValues before = auditOf(group);

        boolean officeChanges = group.getOffice() == null || !group.getOffice().getId().equals(req.officeId());
        if (officeChanges) {
            long members = memberRepository.countByGroupIdAndActiveTrue(id);
            if (members > 0) {
                throw CbaException.conflict("GROUP_HAS_MEMBERS", "The office can't change while the group has "
                        + members + " active member(s); members belong to an office");
            }
            group.setOffice(officeRepository.findById(req.officeId())
                    .orElseThrow(() -> CbaException.notFound("Office", req.officeId().toString())));
        }
        group.setName(req.name());
        group.setExternalId(req.externalId());
        UUID currentStaff = group.getStaff() == null ? null : group.getStaff().getId();
        if (!Objects.equals(currentStaff, req.staffId())) {
            // /assignstaff is ADMIN-only; this edit must not be a way round it (commit security review).
            if (!callerIsAdmin()) {
                throw CbaException.forbidden("STAFF_CHANGE_REQUIRES_ADMIN",
                        "Only an administrator can change a group's staff; send the current staffId to keep it");
            }
            group.setStaff(req.staffId() == null ? null : staffRepository.findById(req.staffId())
                    .orElseThrow(() -> CbaException.notFound("Staff", req.staffId().toString())));
        }
        group.setCenter(req.centerId() == null ? null : centerRepository.findById(req.centerId())
                .orElseThrow(() -> CbaException.notFound("Center", req.centerId().toString())));

        Group saved = groupRepository.save(group);
        auditLogService.log("GROUP", id.toString(), "UPDATED", before, auditOf(saved));
        return response(saved);
    }

    private static boolean callerIsAdmin() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getAuthorities().stream().anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()));
    }

    private static AuditValues auditOf(Group g) {
        return AuditValues.builder()
                .put("name", g.getName())
                .put("externalId", g.getExternalId())
                .put("status", g.getStatus())
                .put("officeId", g.getOffice() == null ? null : g.getOffice().getId())
                .put("staffId", g.getStaff() == null ? null : g.getStaff().getId())
                .put("centerId", g.getCenter() == null ? null : g.getCenter().getId())
                .put("activationDate", g.getActivationDate())
                .build();
    }

    @Transactional
    public GroupResponse activateGroup(UUID id) {
        Group group = findGroupOrThrow(id);
        if (group.getStatus() != Group.Status.PENDING) {
            throw CbaException.conflict("INVALID_GROUP_STATE", "Only a pending group can be activated; this one is "
                    + group.getStatus());
        }
        group.setStatus(Group.Status.ACTIVE);
        group.setActivationDate(BankTime.today());
        Group saved = groupRepository.save(group);
        auditLogService.log("GROUP", id.toString(), "ACTIVATED");
        return response(saved);
    }

    // ── Members ───────────────────────────────────────────────────────────────

    @Transactional
    public void addMember(UUID groupId, UUID customerId) {
        Group group = findGroupOrThrow(groupId);
        // (group, customer) is unique (V7): a removed member re-joins on their old row — before 3a-4a the row made
        // every attempt MEMBER_EXISTS, so nobody could ever re-join.
        GroupMember member = memberRepository.findByGroupIdAndCustomerId(groupId, customerId).orElse(null);
        if (member != null && member.isActive()) {
            throw CbaException.badRequest("MEMBER_EXISTS", "Customer is already a member of this group");
        }
        Customer customer = customerRepository.findById(customerId)
                .orElseThrow(() -> CbaException.notFound("Customer", customerId.toString()));

        if (member == null) member = new GroupMember();
        member.setGroup(group);
        member.setCustomer(customer);
        member.setJoiningDate(BankTime.today());
        member.setActive(true);
        memberRepository.save(member);
        auditLogService.log("GROUP_MEMBER", groupId.toString(), "ADDED", null, "customerId=" + customerId);
    }

    /** A group's active members by name (restyle 3a-4a): name and customer number only, no other personal data. */
    @Transactional(readOnly = true)
    public List<GroupMemberResponse> listMembers(UUID groupId) {
        return members(List.of(findGroupOrThrow(groupId)));
    }

    /** The active members of every group in a center, group by group (restyle 3a-4a). */
    @Transactional(readOnly = true)
    public List<GroupMemberResponse> listCenterMembers(UUID centerId) {
        requireCenter(centerId);
        return members(groupRepository.findByCenterId(centerId).stream()
                .sorted(Comparator.comparing(Group::getName, String.CASE_INSENSITIVE_ORDER)).toList());
    }

    private List<GroupMemberResponse> members(List<Group> groups) {
        List<GroupMember> rows = new ArrayList<>();
        for (Group g : groups) rows.addAll(memberRepository.findByGroupIdAndActiveTrue(g.getId()));
        Map<UUID, Customer> customers = customers(rows.stream().map(m -> m.getCustomer().getId()).toList());
        Map<UUID, Integer> groupOrder = new HashMap<>();
        for (int i = 0; i < groups.size(); i++) groupOrder.put(groups.get(i).getId(), i);
        return rows.stream()
                .map(m -> {
                    Customer c = customers.get(m.getCustomer().getId());
                    return new GroupMemberResponse(m.getCustomer().getId(), c == null ? null : c.getExternalId(),
                            nameOf(c), m.getGroup().getId(), m.getGroup().getName(), m.getJoiningDate());
                })
                .sorted(Comparator.comparing((GroupMemberResponse r) -> groupOrder.get(r.groupId()))
                        .thenComparing(r -> r.customerName() == null ? "" : r.customerName(), String.CASE_INSENSITIVE_ORDER))
                .toList();
    }

    @Transactional
    public void removeMember(UUID groupId, UUID customerId) {
        // Locked: a loan through the group checks membership under the same lock at application, approval and
        // disbursement, so a removal can't slip between that check and the loan going out.
        GroupMember member = memberRepository.lockMembership(groupId, customerId)
                .filter(GroupMember::isActive)
                .orElseThrow(() -> CbaException.notFound("GroupMember", customerId.toString()));
        // A member whose loan through the group is still open stays: applied for, approved or running, the group
        // shares responsibility for it, and a running loan would drop off every sheet.
        if (loanRepository.existsByGroupIdAndCustomerIdAndStatusIn(groupId, customerId, OPEN)) {
            throw CbaException.conflict("MEMBER_HAS_GROUP_LOAN",
                    "The member has a loan through this group that is not finished");
        }
        member.setActive(false);
        memberRepository.save(member);
    }

    // ── Collection Sheets ─────────────────────────────────────────────────────

    @Transactional
    public CollectionSheetResponse generateCollectionSheet(CollectionSheetRequest req) {
        Group group = findGroupOrThrow(req.groupId());

        if (sheetRepository.findByGroupIdAndMeetingDate(req.groupId(), req.meetingDate()).isPresent()) {
            throw CbaException.badRequest("SHEET_EXISTS",
                    "A collection sheet already exists for this group on " + req.meetingDate());
        }

        CollectionSheet sheet = new CollectionSheet();
        sheet.setGroup(group);
        sheet.setMeetingDate(req.meetingDate());

        // One row per loan taken through this group (G.1) with something owed by the meeting date: the unpaid part
        // of every instalment due on or before it. A member's own loans are collected at the branch, not here.
        LocalDate meeting = req.meetingDate();
        for (Loan loan : loanRepository.findByGroupIdAndStatusIn(req.groupId(), RUNNING)) {
            BigDecimal due = dueBy(loan, meeting);
            if (due.signum() <= 0) continue;
            CollectionSheetItem item = new CollectionSheetItem();
            item.setCollectionSheet(sheet);
            item.setCustomer(loan.getCustomer());
            item.setLoanId(loan.getId());
            item.setDueAmount(due);
            item.setCollected(false);
            sheet.getItems().add(item);
        }

        CollectionSheet saved = sheetRepository.save(sheet);
        auditLogService.log("COLLECTION_SHEET", saved.getId().toString(), "GENERATED", null,
                "groupId=" + req.groupId() + ",meetingDate=" + req.meetingDate());
        return sheetResponse(saved);
    }

    /** A group's collection sheets, the latest meeting first. */
    @Transactional(readOnly = true)
    public List<CollectionSheetResponse> getGroupSheets(UUID groupId) {
        findGroupOrThrow(groupId);
        return sheetRepository.findByGroupIdOrderByMeetingDateDesc(groupId).stream().map(this::sheetResponse).toList();
    }

    /** What a loan's borrower owes by {@code date}: the unpaid part of every instalment due on or before it. */
    static BigDecimal dueBy(Loan loan, LocalDate date) {
        return loan.getRepaymentSchedule().stream()
                .filter(i -> !i.getDueDate().isAfter(date) && !i.isSettled())
                .map(LoanRepaymentSchedule::unpaid)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private CollectionSheetResponse sheetResponse(CollectionSheet sheet) {
        Map<UUID, Customer> customers = customers(sheet.getItems().stream().map(i -> i.getCustomer().getId()).toList());
        Map<UUID, Loan> loans = loanRepository.findAllById(sheet.getItems().stream().map(CollectionSheetItem::getLoanId)
                .filter(java.util.Objects::nonNull).toList()).stream().collect(Collectors.toMap(Loan::getId, Function.identity()));
        List<CollectionSheetResponse.Item> items = sheet.getItems().stream().map(i -> {
            Loan loan = i.getLoanId() == null ? null : loans.get(i.getLoanId());
            return new CollectionSheetResponse.Item(i.getCustomer().getId(), nameOf(customers.get(i.getCustomer().getId())),
                    i.getLoanId(), loan == null ? null : loan.getLoanAccountNumber(), currencyOf(loan),
                    i.getDueAmount(), i.getCollectedAmount() == null ? BigDecimal.ZERO : i.getCollectedAmount(), i.isCollected());
        }).sorted(Comparator.comparing((CollectionSheetResponse.Item it) -> it.customerName() == null ? "" : it.customerName(),
                String.CASE_INSENSITIVE_ORDER)).toList();
        // One total per currency, never added across currencies (C.2).
        Map<String, BigDecimal[]> sums = new LinkedHashMap<>();
        for (CollectionSheetResponse.Item it : items) {
            BigDecimal[] t = sums.computeIfAbsent(it.currencyCode() == null ? "" : it.currencyCode(),
                    k -> new BigDecimal[] { BigDecimal.ZERO, BigDecimal.ZERO });
            t[0] = t[0].add(it.dueAmount());
            t[1] = t[1].add(it.collectedAmount());
        }
        List<CollectionSheetResponse.Total> totals = sums.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .map(e -> new CollectionSheetResponse.Total(e.getKey().isEmpty() ? null : e.getKey(), e.getValue()[0], e.getValue()[1]))
                .toList();
        return new CollectionSheetResponse(sheet.getId(), sheet.getGroup().getId(), sheet.getMeetingDate(),
                sheet.getStatus().name(), items, totals);
    }

    // ── GLIM ─────────────────────────────────────────────────────────────────

    /**
     * GLIM (G.1): the loans members took through the group, each the member's own contract — the loan, its status,
     * the borrower and the amount lent, in the loan's currency. Ids and names only, never the entities.
     */
    @Transactional(readOnly = true)
    public List<GlimAccountResponse> getGlimAccounts(UUID groupId) {
        findGroupOrThrow(groupId);
        List<Loan> loans = loanRepository.findByGroupIdOrderByLoanAccountNumberAsc(groupId);
        Map<UUID, Customer> customers = customers(loans.stream().map(l -> l.getCustomer().getId()).toList());
        return loans.stream().map(l -> new GlimAccountResponse(l.getId(), l.getId(), l.getLoanAccountNumber(),
                        l.getStatus().name(), l.getCustomer().getId(), nameOf(customers.get(l.getCustomer().getId())),
                        l.getApprovedAmount() != null ? l.getApprovedAmount() : l.getPrincipalAmount(), currencyOf(l)))
                .toList();
    }

    // ── Staff Assignment ─────────────────────────────────────────────────────

    @Transactional
    public GroupResponse assignStaff(UUID groupId, UUID staffId) {
        Group group = findGroupOrThrow(groupId);
        group.setStaff(staffRepository.findById(staffId)
                .orElseThrow(() -> CbaException.notFound("Staff", staffId.toString())));
        Group saved = groupRepository.save(group);
        auditLogService.log("GROUP", groupId.toString(), "STAFF_ASSIGNED", null, "staffId=" + staffId);
        return response(saved);
    }

    @Transactional
    public GroupResponse unassignStaff(UUID groupId) {
        Group group = findGroupOrThrow(groupId);
        group.setStaff(null);
        Group saved = groupRepository.save(group);
        auditLogService.log("GROUP", groupId.toString(), "STAFF_UNASSIGNED");
        return response(saved);
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private GroupResponse response(Group g) {
        return GroupResponse.from(g, memberRepository.countByGroupIdAndActiveTrue(g.getId()));
    }

    private List<GroupResponse> responses(List<Group> groups) {
        Map<UUID, Long> counts = new HashMap<>();
        if (!groups.isEmpty()) {
            for (Object[] row : memberRepository.countActiveByGroupIds(groups.stream().map(Group::getId).toList())) {
                counts.put((UUID) row[0], (Long) row[1]);
            }
        }
        return groups.stream().map(g -> GroupResponse.from(g, counts.getOrDefault(g.getId(), 0L))).toList();
    }

    /** Customers read through their own repository, where the PII converter decrypts the names (CLAUDE.md gotcha). */
    private Map<UUID, Customer> customers(Collection<UUID> ids) {
        if (ids.isEmpty()) return Map.of();
        return customerRepository.findAllById(ids.stream().distinct().toList()).stream()
                .collect(Collectors.toMap(Customer::getId, Function.identity()));
    }

    private static String nameOf(Customer c) {
        if (c == null) return null;
        return ((c.getFirstName() == null ? "" : c.getFirstName()) + " " + (c.getLastName() == null ? "" : c.getLastName())).trim();
    }

    private static String currencyOf(Loan loan) {
        return loan == null || loan.getProduct() == null ? null : loan.getProduct().getCurrencyCode();
    }

    private void requireCenter(UUID centerId) {
        if (!centerRepository.existsById(centerId)) throw CbaException.notFound("Center", centerId.toString());
    }

    private Group findGroupOrThrow(UUID id) {
        return groupRepository.findById(id)
                .orElseThrow(() -> CbaException.notFound("Group", id.toString()));
    }
}
