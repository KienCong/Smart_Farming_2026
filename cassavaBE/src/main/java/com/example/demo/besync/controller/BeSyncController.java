package com.example.demo.besync.controller;

import com.example.demo.besync.service.BeSyncService;
import com.example.demo.besync.dto.BeSyncStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import java.util.Map;

@RestController
@RequestMapping("/api/be-sync")
public class BeSyncController {
    private final BeSyncService service;
    public BeSyncController(BeSyncService service) { this.service = service; }
    @GetMapping("/status") public BeSyncStatus status() { return service.status(); }
    @PutMapping("/enabled") public BeSyncStatus enabled(@RequestBody Map<String,Boolean> body) {
        if (body.get("enabled") == null) throw new IllegalArgumentException("Thiếu enabled");
        return service.setEnabled(body.get("enabled"));
    }
    @PostMapping("/run") public ResponseEntity<?> runNow() { return ResponseEntity.ok(service.runNow()); }
}
