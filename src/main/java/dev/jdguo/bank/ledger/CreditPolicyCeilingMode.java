package dev.jdguo.bank.ledger;

/** Which part of gross issuance consumes the central credit ceiling. */
public enum CreditPolicyCeilingMode {
    UNBACKED_OUTSTANDING,
    TOTAL_LIABILITY_GAP
}
