package com.cba.group;

import com.cba.common.response.ApiResponse;
import com.cba.group.dto.CollectionSheetRequest;
import com.cba.group.dto.GroupRequest;
import com.cba.group.dto.CollectionSheetResponse;
import com.cba.group.dto.GlimAccountResponse;
import com.cba.group.dto.GroupMemberResponse;
import com.cba.group.dto.GroupResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequiredArgsConstructor
@Tag(name = "Groups & Centers", description = "Microfinance group and center management, collection sheets, GLIM")
public class GroupController {

    private final GroupService groupService;

    // ── Groups ───────────────────────────────────────────────────────────────

    @PostMapping("/api/v1/groups")
    @PreAuthorize("hasAnyRole('ADMIN', 'TELLER')")
    @Operation(summary = "Create a client group")
    public ResponseEntity<ApiResponse<GroupResponse>> createGroup(@Valid @RequestBody GroupRequest req) {
        return ResponseEntity.ok(ApiResponse.ok(groupService.createGroup(req)));
    }

    @PutMapping("/api/v1/groups/{id}")
    @PreAuthorize("hasAnyRole('ADMIN', 'TELLER')")
    @Operation(summary = "Update a group",
            description = "Edits name, externalId, staffId, centerId and officeId. The activation date can't be "
                    + "edited (400 ACTIVATION_DATE_NOT_EDITABLE unless left out or unchanged); the office changes "
                    + "only while the group has no active members (409 GROUP_HAS_MEMBERS); a closed group can't "
                    + "be edited (409 GROUP_CLOSED). Changing or clearing staffId needs ADMIN, as /assignstaff does "
                    + "(403 STAFF_CHANGE_REQUIRES_ADMIN); a TELLER sends the current staffId.")
    public ResponseEntity<ApiResponse<GroupResponse>> updateGroup(
            @PathVariable UUID id, @Valid @RequestBody GroupRequest req) {
        return ResponseEntity.ok(ApiResponse.ok(groupService.updateGroup(id, req)));
    }

    @GetMapping("/api/v1/groups")
    @PreAuthorize("hasAnyRole('ADMIN', 'TELLER')")
    @Operation(summary = "List groups (optionally filter by officeId, or by customerId: the groups the customer is an active member of)")
    public ResponseEntity<ApiResponse<List<GroupResponse>>> listGroups(
            @RequestParam(required = false) UUID officeId,
            @RequestParam(required = false) UUID customerId) {
        return ResponseEntity.ok(ApiResponse.ok(groupService.listGroups(officeId, customerId)));
    }

    @GetMapping("/api/v1/groups/{id}")
    @PreAuthorize("hasAnyRole('ADMIN', 'TELLER')")
    @Operation(summary = "Get group details")
    public ResponseEntity<ApiResponse<GroupResponse>> getGroup(@PathVariable UUID id) {
        return ResponseEntity.ok(ApiResponse.ok(groupService.getGroup(id)));
    }

    @PostMapping("/api/v1/groups/{id}/activate")
    @PreAuthorize("hasAnyRole('ADMIN', 'TELLER')")
    @Operation(summary = "Activate a pending group")
    public ResponseEntity<ApiResponse<GroupResponse>> activateGroup(@PathVariable UUID id) {
        return ResponseEntity.ok(ApiResponse.ok(groupService.activateGroup(id)));
    }

    // ── Members ───────────────────────────────────────────────────────────────

    @GetMapping("/api/v1/groups/{groupId}/members")
    @PreAuthorize("hasAnyRole('ADMIN', 'TELLER')")
    @Operation(summary = "List a group's active members",
            description = "Customer id, customer number, name and joining date, by name. No other personal data.")
    public ResponseEntity<ApiResponse<List<GroupMemberResponse>>> listMembers(@PathVariable UUID groupId) {
        return ResponseEntity.ok(ApiResponse.ok(groupService.listMembers(groupId)));
    }

    @PostMapping("/api/v1/groups/{groupId}/members/{customerId}")
    @PreAuthorize("hasAnyRole('ADMIN', 'TELLER')")
    @Operation(summary = "Add a customer to a group")
    public ResponseEntity<ApiResponse<Void>> addMember(
            @PathVariable UUID groupId, @PathVariable UUID customerId) {
        groupService.addMember(groupId, customerId);
        return ResponseEntity.ok(ApiResponse.ok(null));
    }

    @DeleteMapping("/api/v1/groups/{groupId}/members/{customerId}")
    @PreAuthorize("hasAnyRole('ADMIN', 'TELLER')")
    @Operation(summary = "Remove a customer from a group")
    public ResponseEntity<ApiResponse<Void>> removeMember(
            @PathVariable UUID groupId, @PathVariable UUID customerId) {
        groupService.removeMember(groupId, customerId);
        return ResponseEntity.ok(ApiResponse.ok(null));
    }

    // ── Staff Assignment ─────────────────────────────────────────────────────

    @PostMapping("/api/v1/groups/{groupId}/assignstaff")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Assign a loan officer to a group (or change the current assignment)")
    public ResponseEntity<ApiResponse<GroupResponse>> assignStaff(
            @PathVariable UUID groupId, @RequestParam UUID staffId) {
        return ResponseEntity.ok(ApiResponse.ok(groupService.assignStaff(groupId, staffId)));
    }

    @DeleteMapping("/api/v1/groups/{groupId}/assignstaff")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Remove staff assignment from a group")
    public ResponseEntity<ApiResponse<GroupResponse>> unassignStaff(@PathVariable UUID groupId) {
        return ResponseEntity.ok(ApiResponse.ok(groupService.unassignStaff(groupId)));
    }

    // ── Collection Sheets ─────────────────────────────────────────────────────

    @PostMapping("/api/v1/collectionsheets")
    @PreAuthorize("hasAnyRole('ADMIN', 'TELLER')")
    @Operation(summary = "Generate a collection sheet for a group meeting",
            description = "One item per member loan with something owed by the meeting date: the unpaid part of every "
                    + "instalment due on or before it, in the loan's currency; totals one line per currency. "
                    + "400 SHEET_EXISTS when the group already has a sheet for that date.")
    public ResponseEntity<ApiResponse<CollectionSheetResponse>> generateSheet(
            @Valid @RequestBody CollectionSheetRequest req) {
        return ResponseEntity.ok(ApiResponse.ok(groupService.generateCollectionSheet(req)));
    }

    @GetMapping("/api/v1/groups/{groupId}/collectionsheets")
    @PreAuthorize("hasAnyRole('ADMIN', 'TELLER')")
    @Operation(summary = "List collection sheets for a group")
    public ResponseEntity<ApiResponse<List<CollectionSheetResponse>>> getGroupSheets(@PathVariable UUID groupId) {
        return ResponseEntity.ok(ApiResponse.ok(groupService.getGroupSheets(groupId)));
    }

    // ── GLIM ──────────────────────────────────────────────────────────────────

    @GetMapping("/api/v1/groups/{groupId}/glimaccounts")
    @PreAuthorize("hasAnyRole('ADMIN', 'TELLER')")
    @Operation(summary = "List GLIM accounts for a group (individual loan tracking per member)")
    public ResponseEntity<ApiResponse<List<GlimAccountResponse>>> getGlimAccounts(@PathVariable UUID groupId) {
        return ResponseEntity.ok(ApiResponse.ok(groupService.getGlimAccounts(groupId)));
    }
}
