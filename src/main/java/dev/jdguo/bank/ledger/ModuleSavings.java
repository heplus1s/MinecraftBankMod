package dev.jdguo.bank.ledger;

import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.UUID;

/** An addon-scoped bank savings account, not an external cash balance. */
public record ModuleSavings(String addon, UUID owner, String purpose, UUID localKey) {
    public ModuleSavings {
        Objects.requireNonNull(owner);
        Objects.requireNonNull(localKey);
        if(addon==null || !addon.matches("[a-z][a-z0-9_-]{1,31}")
                || purpose==null || !purpose.matches("[a-z][a-z0-9_]{0,31}"))
            throw new IllegalArgumentException("invalid module account scope");
    }
    public UUID id() {
        return UUID.nameUUIDFromBytes(("bankmod:module-savings:v1/"+addon+"/"+owner+"/"+purpose+"/"+localKey)
                .getBytes(StandardCharsets.UTF_8));
    }
}
