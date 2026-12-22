package com.cba.group;


import com.cba.common.time.BankTime;
import com.cba.audit.AuditLogService;
import com.cba.common.exception.CbaException;
import com.cba.customer.Customer;
import com.cba.customer.CustomerRepository;
import com.cba.group.dto.CollectionSheetRequest;
import com.cba.group.dto.GroupRequest;
import com.cba.group.dto.GroupResponse;
import com.cba.loan.LoanRepository;
import com.cba.office.Office;
import com.cba.office.OfficeRepository;
import com.cba.office.StaffRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("GroupService — unit tests")
class GroupServiceTest {

    @Mock GroupRepository groupRepository;
    @Mock CenterRepository centerRepository;
    @Mock GroupMemberRepository memberRepository;
    @Mock CollectionSheetRepository sheetRepository;
    @Mock OfficeRepository officeRepository;
    @Mock StaffRepository staffRepository;
    @Mock CustomerRepository customerRepository;
    @Mock LoanRepository loanRepository;
    @Mock AuditLogService auditLogService;

    @InjectMocks GroupService groupService;

    private UUID groupId;
    private UUID officeId;
    private Office office;
    private Group group;

    @BeforeEach
    void setUp() {
        groupId = UUID.randomUUID();
        officeId = UUID.randomUUID();

        office = new Office();
        office.setId(officeId);
        office.setName("Head Office");

        group = new Group();
        group.setId(groupId);
        group.setName("Savings Circle A");
        group.setOffice(office);
        group.setStatus(Group.Status.PENDING);
    }

    @Nested
    @DisplayName("Group CRUD")
    class GroupCrud {

        @Test
        @DisplayName("createGroup with active date sets ACTIVE status")
        void createGroup_activeDate_setsActive() {
            when(officeRepository.findById(officeId)).thenReturn(Optional.of(office));
            when(groupRepository.save(any())).thenAnswer(inv -> {
                Group g = inv.getArgument(0);
                g.setId(groupId);
                return g;
            });

            GroupRequest req = new GroupRequest("Savings Circle A", null, officeId, null, null, BankTime.today());
            GroupResponse result = groupService.createGroup(req);
            assertThat(result.name()).isEqualTo("Savings Circle A");
            assertThat(result.status()).isEqualTo(Group.Status.ACTIVE);
        }

        @Test
        @DisplayName("createGroup with no activation date sets PENDING status")
        void createGroup_noDate_setsPending() {
            when(officeRepository.findById(officeId)).thenReturn(Optional.of(office));
            when(groupRepository.save(any())).thenAnswer(inv -> {
                Group g = inv.getArgument(0);
                g.setId(groupId);
                return g;
            });

            GroupRequest req = new GroupRequest("Pending Group", null, officeId, null, null, null);
            GroupResponse result = groupService.createGroup(req);
            assertThat(result.status()).isEqualTo(Group.Status.PENDING);
        }

        @Test
        @DisplayName("createGroup throws when office not found")
        void createGroup_officeNotFound_throws() {
            when(officeRepository.findById(officeId)).thenReturn(Optional.empty());

            GroupRequest req = new GroupRequest("Group A", null, officeId, null, null, null);
            assertThatThrownBy(() -> groupService.createGroup(req))
                .isInstanceOf(CbaException.class);
        }

        @Test
        @DisplayName("listGroups returns all groups when no officeId filter")
        void listGroups_noFilter_returnsAll() {
            when(groupRepository.findAll()).thenReturn(List.of(group));
            List<GroupResponse> result = groupService.listGroups(null, null);
            assertThat(result).hasSize(1);
        }

        @Test
        @DisplayName("listGroups filters by officeId when provided")
        void listGroups_withOfficeId() {
            when(groupRepository.findByOfficeId(officeId)).thenReturn(List.of(group));
            List<GroupResponse> result = groupService.listGroups(officeId, null);
            assertThat(result).hasSize(1);
        }

        @Test
        @DisplayName("getGroup returns group when found")
        void getGroup_found() {
            when(groupRepository.findById(groupId)).thenReturn(Optional.of(group));
            GroupResponse result = groupService.getGroup(groupId);
            assertThat(result.name()).isEqualTo("Savings Circle A");
        }

        @Test
        @DisplayName("getGroup throws when not found")
        void getGroup_notFound_throws() {
            when(groupRepository.findById(groupId)).thenReturn(Optional.empty());
            assertThatThrownBy(() -> groupService.getGroup(groupId))
                .isInstanceOf(CbaException.class);
        }

        @Test
        @DisplayName("activateGroup sets ACTIVE status")
        void activateGroup_success() {
            when(groupRepository.findById(groupId)).thenReturn(Optional.of(group));
            when(groupRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

            GroupResponse result = groupService.activateGroup(groupId);
            assertThat(result.status()).isEqualTo(Group.Status.ACTIVE);
        }

        @Test
        @DisplayName("activateGroup refuses a group that isn't pending (restyle 3a-4a: it reset the activation date)")
        void activateGroup_notPending() {
            group.setStatus(Group.Status.ACTIVE);
            when(groupRepository.findById(groupId)).thenReturn(Optional.of(group));
            assertThatThrownBy(() -> groupService.activateGroup(groupId))
                .isInstanceOf(CbaException.class).hasMessageContaining("Only a pending group");
        }

        @Test
        @DisplayName("updateGroup edits the name and keeps the status and activation date")
        void updateGroup_success() {
            when(groupRepository.findById(groupId)).thenReturn(Optional.of(group));
            when(groupRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

            GroupResponse result = groupService.updateGroup(groupId,
                    new GroupRequest("Savings Circle B", "EXT-1", officeId, null, null, null));
            assertThat(result.name()).isEqualTo("Savings Circle B");
            assertThat(result.status()).isEqualTo(Group.Status.PENDING);
            verify(memberRepository, times(1)).countByGroupIdAndActiveTrue(groupId); // only for memberCount: same office, no move check
        }

        @Test
        @DisplayName("updateGroup refuses an office move while the group has active members")
        void updateGroup_officeWithMembers() {
            when(groupRepository.findById(groupId)).thenReturn(Optional.of(group));
            when(memberRepository.countByGroupIdAndActiveTrue(groupId)).thenReturn(2L);
            assertThatThrownBy(() -> groupService.updateGroup(groupId,
                    new GroupRequest("x", null, UUID.randomUUID(), null, null, null)))
                .isInstanceOf(CbaException.class).hasMessageContaining("2 active member");
            verify(groupRepository, never()).save(any());
        }

        @Test
        @DisplayName("updateGroup: changing the staff needs ADMIN (no authentication = not admin)")
        void updateGroup_staffNeedsAdmin() {
            when(groupRepository.findById(groupId)).thenReturn(Optional.of(group));
            assertThatThrownBy(() -> groupService.updateGroup(groupId,
                    new GroupRequest("x", null, officeId, UUID.randomUUID(), null, null)))
                .isInstanceOf(CbaException.class).hasMessageContaining("Only an administrator");
            verify(groupRepository, never()).save(any());
        }

        @Test
        @DisplayName("updateGroup: an ADMIN changes the staff")
        void updateGroup_adminChangesStaff() {
            UUID staffId = UUID.randomUUID();
            com.cba.office.Staff staff = new com.cba.office.Staff();
            staff.setId(staffId);
            when(groupRepository.findById(groupId)).thenReturn(Optional.of(group));
            when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
            when(groupRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
            org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
                    new org.springframework.security.authentication.UsernamePasswordAuthenticationToken("admin", "n/a",
                            java.util.List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_ADMIN"))));
            try {
                assertThat(groupService.updateGroup(groupId,
                        new GroupRequest("x", null, officeId, staffId, null, null)).staffId()).isEqualTo(staffId);
            } finally {
                org.springframework.security.core.context.SecurityContextHolder.clearContext();
            }
        }

        @Test
        @DisplayName("updateGroup refuses a changed activation date and a closed group")
        void updateGroup_refusals() {
            when(groupRepository.findById(groupId)).thenReturn(Optional.of(group));
            assertThatThrownBy(() -> groupService.updateGroup(groupId,
                    new GroupRequest("x", null, officeId, null, null, java.time.LocalDate.of(2026, 1, 1))))
                .isInstanceOf(CbaException.class).hasMessageContaining("activation date");
            group.setStatus(Group.Status.CLOSED);
            assertThatThrownBy(() -> groupService.updateGroup(groupId,
                    new GroupRequest("x", null, officeId, null, null, null)))
                .isInstanceOf(CbaException.class).hasMessageContaining("closed group");
        }
    }

    @Nested
    @DisplayName("Member Management")
    class MemberManagement {

        @Test
        @DisplayName("addMember adds customer to group")
        void addMember_success() {
            UUID customerId = UUID.randomUUID();
            Customer customer = new Customer();
            customer.setId(customerId);

            when(groupRepository.findById(groupId)).thenReturn(Optional.of(group));
            when(memberRepository.findByGroupIdAndCustomerId(groupId, customerId)).thenReturn(Optional.empty());
            when(customerRepository.findById(customerId)).thenReturn(Optional.of(customer));

            assertThatCode(() -> groupService.addMember(groupId, customerId)).doesNotThrowAnyException();
            verify(memberRepository).save(any(GroupMember.class));
        }

        @Test
        @DisplayName("addMember re-activates a removed member's row (restyle 3a-4a: it was MEMBER_EXISTS for ever)")
        void addMember_rejoins() {
            UUID customerId = UUID.randomUUID();
            Customer customer = new Customer();
            customer.setId(customerId);
            GroupMember old = new GroupMember();
            old.setCustomer(customer);
            old.setActive(false);
            old.setJoiningDate(LocalDate.of(2020, 1, 1));
            when(groupRepository.findById(groupId)).thenReturn(Optional.of(group));
            when(memberRepository.findByGroupIdAndCustomerId(groupId, customerId)).thenReturn(Optional.of(old));
            when(customerRepository.findById(customerId)).thenReturn(Optional.of(customer));

            groupService.addMember(groupId, customerId);
            verify(memberRepository).save(argThat(m -> m == old && m.isActive() && m.getJoiningDate().equals(BankTime.today())));
        }

        @Test
        @DisplayName("addMember throws when customer already in group")
        void addMember_duplicate_throws() {
            UUID customerId = UUID.randomUUID();
            when(groupRepository.findById(groupId)).thenReturn(Optional.of(group));
            GroupMember active = new GroupMember();
            active.setActive(true);
            when(memberRepository.findByGroupIdAndCustomerId(groupId, customerId)).thenReturn(Optional.of(active));

            assertThatThrownBy(() -> groupService.addMember(groupId, customerId))
                .isInstanceOf(CbaException.class)
                .hasMessageContaining("already a member");
        }

        @Test
        @DisplayName("removeMember deactivates member")
        void removeMember_success() {
            UUID customerId = UUID.randomUUID();
            Customer customer = new Customer();
            customer.setId(customerId);

            GroupMember member = new GroupMember();
            member.setCustomer(customer);
            member.setActive(true);

            when(memberRepository.lockMembership(groupId, customerId)).thenReturn(Optional.of(member));

            assertThatCode(() -> groupService.removeMember(groupId, customerId)).doesNotThrowAnyException();
            verify(memberRepository).save(argThat(m -> !m.isActive()));
        }

        @Test
        @DisplayName("removeMember refuses a member whose loan through the group isn't finished")
        void removeMember_runningGroupLoan() {
            UUID customerId = UUID.randomUUID();
            Customer customer = new Customer();
            customer.setId(customerId);
            GroupMember member = new GroupMember();
            member.setCustomer(customer);
            member.setActive(true);
            when(memberRepository.lockMembership(groupId, customerId)).thenReturn(Optional.of(member));
            when(loanRepository.existsByGroupIdAndCustomerIdAndStatusIn(groupId, customerId, GroupService.OPEN))
                .thenReturn(true);

            assertThatThrownBy(() -> groupService.removeMember(groupId, customerId))
                .isInstanceOf(CbaException.class).hasMessageContaining("not finished");
            verify(memberRepository, never()).save(any());
        }

        @Test
        @DisplayName("removeMember throws when member not found")
        void removeMember_notFound_throws() {
            UUID customerId = UUID.randomUUID();
            when(memberRepository.lockMembership(groupId, customerId)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> groupService.removeMember(groupId, customerId))
                .isInstanceOf(CbaException.class);
        }
    }

    @Nested
    @DisplayName("Collection Sheets")
    class CollectionSheets {

        @Test
        @DisplayName("generateCollectionSheet creates an empty sheet for a group with no loans through it")
        void generateCollectionSheet_emptyMembers() {
            LocalDate meetingDate = BankTime.today().plusDays(7);
            when(groupRepository.findById(groupId)).thenReturn(Optional.of(group));
            when(sheetRepository.findByGroupIdAndMeetingDate(groupId, meetingDate))
                .thenReturn(Optional.empty());
            when(loanRepository.findByGroupIdAndStatusIn(groupId, GroupService.RUNNING)).thenReturn(List.of());
            when(sheetRepository.save(any())).thenAnswer(inv -> {
                CollectionSheet s = inv.getArgument(0);
                s.setId(UUID.randomUUID());
                return s;
            });

            CollectionSheetRequest req = new CollectionSheetRequest(groupId, meetingDate);
            var result = groupService.generateCollectionSheet(req);
            assertThat(result.meetingDate()).isEqualTo(meetingDate);
            assertThat(result.items()).isEmpty();
            assertThat(result.totals()).isEmpty();
        }

        @Test
        @DisplayName("generateCollectionSheet throws when sheet already exists for date")
        void generateCollectionSheet_duplicate_throws() {
            LocalDate meetingDate = BankTime.today().plusDays(7);
            when(groupRepository.findById(groupId)).thenReturn(Optional.of(group));
            when(sheetRepository.findByGroupIdAndMeetingDate(groupId, meetingDate))
                .thenReturn(Optional.of(new CollectionSheet()));

            CollectionSheetRequest req = new CollectionSheetRequest(groupId, meetingDate);
            assertThatThrownBy(() -> groupService.generateCollectionSheet(req))
                .isInstanceOf(CbaException.class)
                .hasMessageContaining("already exists");
        }

        @Test
        @DisplayName("getGroupSheets returns list of sheets")
        void getGroupSheets_returnsList() {
            CollectionSheet sheet = new CollectionSheet();
            sheet.setGroup(group);
            sheet.setMeetingDate(LocalDate.of(2027, 1, 15));
            when(groupRepository.findById(groupId)).thenReturn(Optional.of(group));
            when(sheetRepository.findByGroupIdOrderByMeetingDateDesc(groupId)).thenReturn(List.of(sheet));
            assertThat(groupService.getGroupSheets(groupId)).hasSize(1);
        }

        @Test
        @DisplayName("dueBy: the unpaid part of instalments due on or before the date, settled ones left out")
        void dueBy() {
            com.cba.loan.Loan loan = new com.cba.loan.Loan();
            loan.getRepaymentSchedule().add(instalment(LocalDate.of(2027, 1, 1), "100", "40", com.cba.loan.LoanRepaymentSchedule.InstallmentStatus.PARTIALLY_PAID));
            loan.getRepaymentSchedule().add(instalment(LocalDate.of(2027, 2, 1), "100", "0", com.cba.loan.LoanRepaymentSchedule.InstallmentStatus.PENDING));
            loan.getRepaymentSchedule().add(instalment(LocalDate.of(2027, 3, 1), "100", "0", com.cba.loan.LoanRepaymentSchedule.InstallmentStatus.PENDING));
            loan.getRepaymentSchedule().add(instalment(LocalDate.of(2026, 12, 1), "100", "100", com.cba.loan.LoanRepaymentSchedule.InstallmentStatus.PAID));
            assertThat(GroupService.dueBy(loan, LocalDate.of(2027, 2, 1))).isEqualByComparingTo("160");
            assertThat(GroupService.dueBy(loan, LocalDate.of(2026, 12, 31))).isEqualByComparingTo("0");
        }

        private com.cba.loan.LoanRepaymentSchedule instalment(LocalDate due, String principal, String paid,
                                                              com.cba.loan.LoanRepaymentSchedule.InstallmentStatus status) {
            com.cba.loan.LoanRepaymentSchedule i = new com.cba.loan.LoanRepaymentSchedule();
            i.setDueDate(due);
            i.setPrincipalDue(new java.math.BigDecimal(principal));
            i.setPrincipalPaid(new java.math.BigDecimal(paid));
            i.setInterestDue(java.math.BigDecimal.ZERO);
            i.setStatus(status);
            return i;
        }
    }

    @Nested
    @DisplayName("GLIM and Staff")
    class GlimAndStaff {

        @Test
        @DisplayName("getGlimAccounts lists the loans taken through the group, the approved amount in the loan's currency")
        void getGlimAccounts_returnsList() {
            com.cba.product.LoanProduct product = new com.cba.product.LoanProduct();
            product.setCurrencyCode("NGN");
            Customer customer = new Customer();
            customer.setId(UUID.randomUUID());
            com.cba.loan.Loan loan = new com.cba.loan.Loan();
            loan.setId(UUID.randomUUID());
            loan.setLoanAccountNumber("001-LN-0000001");
            loan.setStatus(com.cba.loan.LoanStatus.ACTIVE);
            loan.setCustomer(customer);
            loan.setProduct(product);
            loan.setPrincipalAmount(new java.math.BigDecimal("50000"));
            loan.setApprovedAmount(new java.math.BigDecimal("40000"));
            when(groupRepository.findById(groupId)).thenReturn(Optional.of(group));
            when(loanRepository.findByGroupIdOrderByLoanAccountNumberAsc(groupId)).thenReturn(List.of(loan));
            var result = groupService.getGlimAccounts(groupId);
            assertThat(result).hasSize(1);
            assertThat(result.get(0).loanId()).isEqualTo(loan.getId());
            assertThat(result.get(0).individualAmount()).isEqualByComparingTo("40000");
            assertThat(result.get(0).currencyCode()).isEqualTo("NGN");
        }

        @Test
        @DisplayName("unassignStaff sets staff to null")
        void unassignStaff_success() {
            when(groupRepository.findById(groupId)).thenReturn(Optional.of(group));
            when(groupRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

            GroupResponse result = groupService.unassignStaff(groupId);
            assertThat(result.staffId()).isNull();
        }
    }
}
