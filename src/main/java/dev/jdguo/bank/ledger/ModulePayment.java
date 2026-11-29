package dev.jdguo.bank.ledger;

import java.math.BigDecimal;
import java.util.Objects;
import java.util.UUID;

/** An owner-approved authorization limited to one payee, currency, expiry and budget. */
public final class ModulePayment {
    private ModulePayment() {}
    public enum Outcome { PAID, INSUFFICIENT, NOT_FOUND, CONFLICT, DENIED, UNAVAILABLE }

    public record Mandate(ModuleSavings account, UUID id, UUID payee, String currency,
                          BigDecimal perPayment, BigDecimal total, long expiresAt) {
        public Mandate {
            Objects.requireNonNull(account);
            Objects.requireNonNull(id);
            Objects.requireNonNull(payee);
            if(account.id().equals(payee) || !validCurrency(currency) || !validAmount(perPayment)
                    || !validAmount(total) || perPayment.compareTo(total)>0 || expiresAt<1)
                throw new IllegalArgumentException("invalid payment mandate");
        }
        public String fingerprint() {
            return "module-mandate-v1|"+payee+"|"+currency+"|"+Money.stored(perPayment)+"|"+Money.stored(total)+"|"+expiresAt;
        }
    }

    public record Request(ModuleSavings account, UUID mandate, UUID operation, UUID payee, String currency, BigDecimal amount) {
        public Request {
            Objects.requireNonNull(account);
            Objects.requireNonNull(mandate);
            Objects.requireNonNull(operation);
            Objects.requireNonNull(payee);
            if(account.id().equals(payee) || !validCurrency(currency) || !validAmount(amount))
                throw new IllegalArgumentException("invalid payment request");
        }
        public String fingerprint() {
            return "module-payment-v1|"+mandate+"|"+payee+"|"+currency+"|"+Money.stored(amount)+"|";
        }
    }
    private static boolean validAmount(BigDecimal amount) {
        return amount!=null && amount.signum()>0 && amount.scale()>=0 && amount.scale()<=Money.SCALE && amount.precision()<=24;
    }
    private static boolean validCurrency(String currency) {
        return currency!=null && currency.matches("[a-z][a-z0-9_]{0,39}");
    }
}
