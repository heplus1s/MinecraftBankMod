package dev.jdguo.bank.commands;

import com.mojang.authlib.GameProfile;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.LongArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import dev.jdguo.bank.api.SovereignFxSettlement;
import dev.jdguo.bank.currency.IssuanceBackingMode;
import dev.jdguo.bank.ledger.Money;
import dev.jdguo.bank.ledger.TxResult;
import dev.jdguo.bank.persistence.BankRuntime;
import dev.jdguo.bank.sovereign.ExchangeRateRegime;
import dev.jdguo.bank.sovereign.MacroMath;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Arrays;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import net.minecraft.command.CommandSource;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.text.Text;

import static com.mojang.brigadier.arguments.IntegerArgumentType.getInteger;
import static com.mojang.brigadier.arguments.LongArgumentType.getLong;
import static com.mojang.brigadier.arguments.StringArgumentType.getString;
import static com.mojang.brigadier.arguments.StringArgumentType.word;
import static net.minecraft.server.command.CommandManager.argument;
import static net.minecraft.server.command.CommandManager.literal;

/** Writes are children of the permission-gated /bank admin node. */
final class FinancialCommands {
    private FinancialCommands() {}

    // CentralAdjustment uses this UUID for server operations.
    private static final UUID CONSOLE_OPERATOR = new UUID(0, 0);
    private static final Pattern AMOUNT = Pattern.compile("[0-9]{1,31}(\\.[0-9]{1," + Money.SCALE + "})?");

    static LiteralArgumentBuilder<ServerCommandSource> backing() {
        var modes = Arrays.stream(IssuanceBackingMode.values()).map(Enum::name).toList();
        return literal("backing").then(argument("currencyId", word())
                .then(argument("mode", word())
                        .suggests((ctx, builder) -> CommandSource.suggestMatching(modes, builder))
                        .executes(ctx -> backing(ctx, null, null))
                        .then(argument("reserveRatioBps", IntegerArgumentType.integer(1))
                                .executes(ctx -> backing(ctx, getInteger(ctx, "reserveRatioBps"), null))
                                .then(argument("creditLimit", LongArgumentType.longArg(0))
                                        .executes(ctx -> backing(ctx, getInteger(ctx, "reserveRatioBps"),
                                                getLong(ctx, "creditLimit")))))));
    }

    private static int backing(CommandContext<ServerCommandSource> ctx, Integer bps, Long limit) {
        var source = ctx.getSource();
        String id = getString(ctx, "currencyId");
        IssuanceBackingMode mode;
        try {
            mode = IssuanceBackingMode.parse(getString(ctx, "mode"));
        } catch (IllegalArgumentException invalid) {
            return failure(source, "invalid_backing_mode", getString(ctx, "mode"));
        }
        var tx = BankRuntime.transact(books -> books.setIssuanceBacking(id, mode,
                bps == null ? null : BigDecimal.valueOf(bps, 4), limit == null ? null : BigInteger.valueOf(limit)));
        if (!tx.success()) return failure(source, tx.code(), tx.message());
        var books = BankRuntime.books();
        var def = books.currency(id);
        return success(source, "currencyId=" + id + " mode=" + books.effectiveMode(def)
                + " minReserveRatio=" + def.minReserveRatio().toPlainString()
                + " creditLimit=" + books.creditPolicyCeiling() + " ceilingMode=" + books.creditPolicyCeilingMode());
    }

    static LiteralArgumentBuilder<ServerCommandSource> sovereignAdmin() {
        var regimes = Arrays.stream(ExchangeRateRegime.values()).map(Enum::name).toList();
        return literal("sovereign").then(literal("register").then(argument("currencyId", word())
                .then(argument("displayName", StringArgumentType.string())
                        .then(argument("regime", word())
                                .suggests((ctx, builder) -> CommandSource.suggestMatching(regimes, builder))
                                .executes(ctx -> register(ctx, MacroMath.MICRO))
                                .then(argument("initialEMicro", LongArgumentType.longArg(1))
                                        .executes(ctx -> register(ctx, getLong(ctx, "initialEMicro"))))))));
    }

    private static int register(CommandContext<ServerCommandSource> ctx, long initialEMicro) {
        var source = ctx.getSource();
        String id = getString(ctx, "currencyId");
        String name = getString(ctx, "displayName").strip();
        if (name.isEmpty() || name.length() > 64 || name.chars().anyMatch(Character::isISOControl))
            return failure(source, "bad_name", "Expected a display name of 1 to 64 characters");
        ExchangeRateRegime regime;
        try {
            regime = ExchangeRateRegime.valueOf(getString(ctx, "regime").toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException invalid) {
            return failure(source, "invalid_regime", getString(ctx, "regime"));
        }
        var player = source.getPlayer();
        UUID issuer = player == null ? CONSOLE_OPERATOR : player.getUuid();
        // Same ledger operation as registerSovereign in the API, with the label in that checkpoint.
        TxResult tx = BankRuntime.transact(books -> {
            var result = books.registerSovereign(issuer, issuer, id, regime, initialEMicro);
            if (result.success()) books.sovereignCurrency(id).setDisplayName(name);
            return result;
        });
        if ("bank_not_ready".equals(tx.code()) || "save_failed".equals(tx.code()))
            return failure(source, "ledger_unavailable", tx.message());
        if (!tx.success()) return failure(source, tx.code(), tx.message());
        return info(source, id);
    }

    static LiteralArgumentBuilder<ServerCommandSource> sovereign() {
        return literal("sovereign")
                .then(literal("list").executes(ctx -> {
                    var rows = SovereignFxSettlement.listAll();
                    String ids = rows.stream().map(SovereignFxSettlement.SovereignInfo::currencyId)
                            .collect(Collectors.joining(","));
                    return success(ctx.getSource(), "count=" + rows.size() + " currencies=" + ids);
                }))
                .then(literal("info").then(argument("currencyId", word())
                        .executes(ctx -> info(ctx.getSource(), getString(ctx, "currencyId")))));
    }

    private static int info(ServerCommandSource source, String id) {
        var info = SovereignFxSettlement.find(id).orElse(null);
        if (info == null) return failure(source, "unknown_sovereign", id);
        String name = BankRuntime.books().sovereignCurrency(id).displayName();
        return success(source, "currencyId=" + id + " eMicro=" + info.eMicro() + " pMicro=" + info.pMicro()
                + " regime=" + info.regime() + " light=" + info.light() + " weakRejected=" + info.weakRejected()
                + (name == null ? "" : " displayName=" + StringArgumentType.escapeIfRequired(name)));
    }

    static LiteralArgumentBuilder<ServerCommandSource> fx() {
        return literal("fx").then(literal("quote").then(argument("fromCur", word())
                .then(argument("toCur", word()).then(argument("amount", word())
                        .executes(FinancialCommands::quote)))));
    }

    // Exact receive amount. Do not round extra decimals or expand exponent notation.
    private static BigDecimal amount(CommandContext<ServerCommandSource> ctx) {
        String raw = getString(ctx, "amount");
        if (!AMOUNT.matcher(raw).matches()) throw new IllegalArgumentException("bad_amount");
        return new BigDecimal(raw);
    }

    private static int quote(CommandContext<ServerCommandSource> ctx) {
        var source = ctx.getSource();
        var player = source.getPlayer();
        try {
            var q = SovereignFxSettlement.quoteCrossCurrency(getString(ctx, "fromCur"), getString(ctx, "toCur"),
                    amount(ctx), player == null ? null : player.getUuid());
            return success(source, "payAmount=" + Money.stored(q.payAmount())
                    + " receiveAmount=" + Money.stored(q.receiveAmount())
                    + " spreadToReserve=" + Money.stored(q.spreadToReserve())
                    + " ePayMicro=" + q.ePayMicro() + " eReceiveMicro=" + q.eReceiveMicro()
                    + " quoteSerial=" + q.quoteSerial());
        } catch (IllegalArgumentException | IllegalStateException rejected) {
            return failure(source, rejected.getMessage(), "");
        }
    }

    static LiteralArgumentBuilder<ServerCommandSource> fxAdmin() {
        var trade = argument("fromCur", word()).then(argument("toCur", word())
                .then(argument("amount", word()).then(argument("taxBps", IntegerArgumentType.integer())
                        .executes(FinancialCommands::settle))));
        return literal("fx").then(literal("settle").then(argument("payerAcct", word())
                .then(argument("payeeAcct", word()).then(argument("taxAcct", word()).then(trade)))));
    }

    private static UUID account(CommandContext<ServerCommandSource> ctx, String key) {
        String raw = getString(ctx, key);
        if (raw.length() == 36) {
            try {
                UUID id = UUID.fromString(raw);
                if (id.toString().equalsIgnoreCase(raw)) return id;
            } catch (IllegalArgumentException invalid) {
                return null;
            }
        }
        if (!raw.matches("[a-zA-Z0-9_]{1,16}")) return null;
        var server = ctx.getSource().getServer();
        var online = server.getPlayerManager().getPlayer(raw);
        if (online != null) return online.getUuid();
        var cache = server.getUserCache();
        return cache == null ? null : cache.findByName(raw).map(GameProfile::getId).orElse(null);
    }

    private static int settle(CommandContext<ServerCommandSource> ctx) {
        var source = ctx.getSource();
        BigDecimal gross;
        try {
            gross = amount(ctx);
        } catch (IllegalArgumentException invalid) {
            return failure(source, "bad_amount", getString(ctx, "amount"));
        }
        UUID payer = account(ctx, "payerAcct");
        if (payer == null) return failure(source, "bad_account", "payerAcct=" + getString(ctx, "payerAcct"));
        UUID payee = account(ctx, "payeeAcct");
        if (payee == null) return failure(source, "bad_account", "payeeAcct=" + getString(ctx, "payeeAcct"));
        UUID tax = account(ctx, "taxAcct");
        if (tax == null) return failure(source, "bad_account", "taxAcct=" + getString(ctx, "taxAcct"));
        var r = SovereignFxSettlement.settleAtomicSplit(payer, payee, tax, getString(ctx, "toCur"),
                getString(ctx, "fromCur"), gross, BigDecimal.valueOf(getInteger(ctx, "taxBps"), 4));
        if (!r.success()) return failure(source, r.code(), r.message());
        return success(source, "buyerPaid=" + Money.stored(r.buyerPaid())
                + " sellerReceived=" + Money.stored(r.sellerReceived()) + " taxReceived=" + Money.stored(r.taxReceived())
                + " spreadToReserve=" + Money.stored(r.spreadToReserve()) + " quoteSerial=" + r.quoteSerial());
    }

    private static int success(ServerCommandSource source, String fields) {
        source.sendFeedback(() -> Text.literal("code=ok " + fields), false);
        return 1;
    }

    private static int failure(ServerCommandSource source, String code, String detail) {
        source.sendFeedback(() -> Text.literal("code=" + code
                + (detail.isEmpty() || detail.equals(code) ? "" : " " + detail)), false);
        return 0;
    }
}
