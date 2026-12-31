package cz.bazar.controller;

import cz.bazar.dto.ModerationDtos.ReportCreateRequest;
import cz.bazar.dto.ModerationDtos.ReportResponse;
import cz.bazar.service.ModerationService;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
public class ModerationController {
  private final ModerationService moderation;
  public ModerationController(ModerationService moderation) { this.moderation = moderation; }

  @PostMapping("/moderation/reports")
  public ResponseEntity<ReportResponse> report(@Valid @RequestBody ReportCreateRequest r) {
    var rep = moderation.report(r);
    return ResponseEntity.status(201).body(moderation.toResponse(rep));
  }
}
