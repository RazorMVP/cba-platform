package com.cba.social;

import com.cba.common.exception.CbaException;
import com.cba.common.response.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@Tag(name = "Maker-Checker", description = "Four-eyes approval records — a different user approves or rejects a submitted command; the decision is recorded, the command is not executed")
@RestController
@RequestMapping("/api/v1/makercheckers")
@RequiredArgsConstructor
public class MakerCheckerController {

    private final MakerCheckerService service;

    @Operation(summary = "List maker-checker entries",
            description = "Newest first. Optional status filter (PENDING, APPROVED, REJECTED); all statuses when omitted.")
    @GetMapping
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<Page<MakerCheckerResponse>> listMakerCheckerEntries(
            @RequestParam(required = false) MakerChecker.Status status, Pageable pageable) {
        return ApiResponse.ok(service.list(status, pageable).map(MakerCheckerResponse::from));
    }

    @Operation(summary = "Get a maker-checker entry by ID")
    @GetMapping("/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<MakerCheckerResponse> get(@PathVariable UUID id) {
        return ApiResponse.ok(MakerCheckerResponse.from(service.get(id)));
    }

    @Operation(summary = "Submit a command for maker-checker approval",
            description = "The maker is the signed-in user. commandAsJson must be a JSON object (400 INVALID_COMMAND_JSON).")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAnyRole('ADMIN','TELLER')")
    public ApiResponse<MakerCheckerResponse> create(@Valid @RequestBody MakerCheckerService.CreateMakerCheckerRequest req) {
        return ApiResponse.ok(MakerCheckerResponse.from(service.create(req)));
    }

    @Operation(summary = "Approve or reject an entry (?command=approve|reject)",
            description = "The checker is the signed-in user and must not be the maker (403 SAME_USER). "
                    + "Records the decision; the command is not executed.")
    @PostMapping("/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<MakerCheckerResponse> command(@PathVariable UUID id, @RequestParam String command) {
        MakerChecker result = switch (command) {
            case "approve" -> service.approve(id);
            case "reject" -> service.reject(id);
            default -> throw CbaException.badRequest("UNKNOWN_COMMAND", "command must be approve or reject");
        };
        return ApiResponse.ok(MakerCheckerResponse.from(result));
    }

    @Operation(summary = "Withdraw a pending maker-checker entry",
            description = "By the user who made it, or an ADMIN (403 NOT_MAKER otherwise).")
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAnyRole('ADMIN','TELLER')")
    public void delete(@PathVariable UUID id) {
        service.delete(id);
    }
}
