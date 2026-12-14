package dev.jdguo.bank.sovereign;

/** Members refer to this union by id. The lead retains its own pricing regime. */
public record CurrencyUnion(String unionId, String leadCurrencyId, long sharedEMicro) {}
