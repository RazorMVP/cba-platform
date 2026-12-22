package com.cba.group;


import com.cba.common.time.BankTime;
import com.cba.audit.AuditLogService;
import com.cba.audit.AuditValues;
import com.cba.common.exception.CbaException;
import com.cba.group.dto.CenterRequest;
import com.cba.group.dto.CenterResponse;
import com.cba.office.OfficeRepository;
import com.cba.office.StaffRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class CenterService {

    private final CenterRepository centerRepository;
    private final GroupRepository groupRepository;
    private final OfficeRepository officeRepository;
    private final StaffRepository staffRepository;
    private final AuditLogService auditLogService;

    @Transactional
    public CenterResponse createCenter(CenterRequest req) {
        Center center = new Center();
        applyRequest(center, req);
        if (req.activationDate() != null && !req.activationDate().isAfter(BankTime.today())) {
            center.setStatus(Center.Status.ACTIVE);
        } else {
            center.setStatus(Center.Status.PENDING);
        }
        Center saved = centerRepository.save(center);
        auditLogService.log("CENTER", saved.getId().toString(), "CREATE", null, auditOf(saved));
        return response(saved);
    }

    @Transactional(readOnly = true)
    public List<CenterResponse> listCenters(UUID officeId) {
        List<Center> centers = officeId != null
                ? centerRepository.findByOfficeId(officeId)
                : centerRepository.findAll();
        java.util.Map<UUID, Long> counts = new java.util.HashMap<>();
        for (Object[] row : groupRepository.countByCenter()) counts.put((UUID) row[0], (Long) row[1]);
        return centers.stream().map(c -> CenterResponse.from(c, counts.getOrDefault(c.getId(), 0L))).toList();
    }

    @Transactional(readOnly = true)
    public CenterResponse getCenter(UUID id) {
        return response(findOrThrow(id));
    }

    @Transactional
    public CenterResponse updateCenter(UUID id, CenterRequest req) {
        Center center = findOrThrow(id);
        applyRequest(center, req);
        Center saved = centerRepository.save(center);
        auditLogService.log("CENTER", id.toString(), "UPDATE", null, auditOf(saved));
        return response(saved);
    }

    @Transactional
    public CenterResponse activateCenter(UUID id) {
        Center center = findOrThrow(id);
        if (center.getStatus() != Center.Status.PENDING) {
            throw CbaException.conflict("INVALID_CENTER_STATE", "Only a pending center can be activated; this one is "
                    + center.getStatus());
        }
        center.setStatus(Center.Status.ACTIVE);
        center.setActivationDate(BankTime.today());
        Center saved = centerRepository.save(center);
        auditLogService.log("CENTER", id.toString(), "ACTIVATE");
        return response(saved);
    }

    @Transactional
    public void deleteCenter(UUID id) {
        Center center = findOrThrow(id);
        centerRepository.delete(center);
        auditLogService.log("CENTER", id.toString(), "DELETE");
    }

    private void applyRequest(Center center, CenterRequest req) {
        center.setName(req.name());
        center.setExternalId(req.externalId());
        center.setActivationDate(req.activationDate());
        center.setMeetingDayOfWeek(req.meetingDayOfWeek());
        center.setOffice(officeRepository.findById(req.officeId())
                .orElseThrow(() -> CbaException.notFound("Office", req.officeId().toString())));
        if (req.staffId() != null) {
            center.setStaff(staffRepository.findById(req.staffId())
                    .orElseThrow(() -> CbaException.notFound("Staff", req.staffId().toString())));
        } else {
            center.setStaff(null);
        }
    }

    private CenterResponse response(Center c) {
        return CenterResponse.from(c, c.getId() == null ? 0 : groupRepository.countByCenterId(c.getId()));
    }

    private Center findOrThrow(UUID id) {
        return centerRepository.findById(id)
                .orElseThrow(() -> CbaException.notFound("Center", id.toString()));
    }

    // ── Audit values: facts only, never the entity (audit_log is append-only) ──

    private static AuditValues auditOf(Center e) {
        return AuditValues.builder()
                .put("name", e.getName())
                .put("externalId", e.getExternalId())
                .put("status", e.getStatus())
                .put("officeId", e.getOffice() == null ? null : e.getOffice().getId())
                .put("staffId", e.getStaff() == null ? null : e.getStaff().getId())
                .put("activationDate", e.getActivationDate())
                .put("meetingDayOfWeek", e.getMeetingDayOfWeek())
                .build();
    }
}
