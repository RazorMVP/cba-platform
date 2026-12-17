package com.cba.audit;

import com.cba.common.response.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@Tag(name = "Decision Reasons", description = "Reasons staff gave for decisions, kept out of the append-only audit log so they can be redacted")
@RestController
@RequestMapping("/api/v1/decision-reasons")
@RequiredArgsConstructor
public class DecisionReasonController {

    private final DecisionReasonService service;

    public record RedactRequest(RedactionBasis basis, String reference) {}

    @Operation(summary = "Get a decision reason",
            description = "By the reasonId an audit entry records. A redacted reason has reason = null and redacted = true.")
    @GetMapping("/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<DecisionReasonResponse> get(@PathVariable UUID id) {
        return ApiResponse.ok(DecisionReasonResponse.from(service.get(id)));
    }

    @Operation(summary = "Reasons given for decisions on one record", description = "Newest first.")
    @GetMapping
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<List<DecisionReasonResponse>> forEntity(@RequestParam String entityType,
                                                              @RequestParam String entityId) {
        return ApiResponse.ok(service.forEntity(entityType, entityId).stream().map(DecisionReasonResponse::from).toList());
    }

    @Operation(summary = "Redact a decision reason",
            description = "Removes the text (and its copy on the decision's own record, if unchanged). basis: "
                    + "DATA_SUBJECT_REQUEST | DPO_INSTRUCTION | RECORDED_IN_ERROR; reference: a ticket number. "
                    + "Already redacted → 409 ALREADY_REDACTED.")
    @PostMapping("/{id}/redact")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<DecisionReasonResponse> redact(@PathVariable UUID id, @RequestBody RedactRequest req) {
        return ApiResponse.ok(DecisionReasonResponse.from(service.redact(id, req.basis(), req.reference())));
    }
}
