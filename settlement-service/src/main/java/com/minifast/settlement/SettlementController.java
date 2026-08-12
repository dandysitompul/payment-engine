package com.minifast.settlement;

import org.springframework.web.bind.annotation.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.Map;
import java.time.Instant;

@RestController
@RequestMapping("/settlements")
public class SettlementController {

    private final Map<String, Map<String, Object>> ledger = new ConcurrentHashMap<>();
    private final AtomicLong idCounter = new AtomicLong(1);

    @PostMapping
    public Map<String, Object> recordSettlement(
            @RequestParam String fromAccount,
            @RequestParam String toAccount,
            @RequestParam Double amount) {

        String settlementId = "SET-" + idCounter.getAndIncrement();

        Map<String, Object> record = Map.of(
                "settlementId", settlementId,
                "fromAccount", fromAccount,
                "toAccount", toAccount,
                "amount", amount,
                "recordedAt", Instant.now().toString(),
                "status", "SETTLED"
        );

        ledger.put(settlementId, record);
        return record;
    }

    @GetMapping("/{settlementId}")
    public Map<String, Object> getSettlement(@PathVariable String settlementId) {
        Map<String, Object> record = ledger.get(settlementId);
        if (record == null) {
            return Map.of("error", "Settlement not found");
        }
        return record;
    }

    @GetMapping
    public Map<String, Object> getAllSettlements() {
        return Map.of("count", ledger.size(), "settlements", ledger.values());
    }
}