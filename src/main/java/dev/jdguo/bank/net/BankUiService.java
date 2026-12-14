package dev.jdguo.bank.net;

import dev.jdguo.bank.api.MarketSettlement;
import dev.jdguo.bank.currency.IssuanceBackingMode;
import dev.jdguo.bank.instruments.CheckItems;
import dev.jdguo.bank.instruments.NotePaper;
import dev.jdguo.bank.instruments.PaperTake;
import dev.jdguo.bank.instruments.PresentedCheck;
import dev.jdguo.bank.instruments.PresentedNote;
import dev.jdguo.bank.ledger.Amounts;
import dev.jdguo.bank.ledger.BankBooks;
import dev.jdguo.bank.ledger.TxResult;
import dev.jdguo.bank.market.NoteRegime;
import dev.jdguo.bank.market.NoteTrade;
import dev.jdguo.bank.market.PersonalNote;
import dev.jdguo.bank.market.Redemption;
import dev.jdguo.bank.market.RegimePreview;
import dev.jdguo.bank.market.SwapTrade;
import dev.jdguo.bank.outlet.OutletPoint;
import dev.jdguo.bank.persistence.BankRuntime;
import dev.jdguo.bank.text.BankPhrases;
import dev.jdguo.bank.text.BankTalk;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.Registries;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.Identifier;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Server-side actions for the optional UI. Every amount is checked here, not on the client.
 *
 * <p>Personal-note circulation, typed by the issuer:
 * {@code issue-unbacked <amount>} (also {@code note-unbacked <amount>}) credits only the issuer
 * and does not lock reserves. {@code note-retire <amount>} reduces that holding and circulation,
 * or refuses the whole amount with 你的账户余额不足. {@code note-freeze} and {@code note-unfreeze}
 * pause and resume redemption of that note only. The snapshot fields {@code redemptionPaused},
 * {@code issuanceReserve}, {@code circulation}, and {@code holding} describe the same page.
 */
public final class BankUiService {
    private BankUiService() {}

    public static void handle(ServerPlayerEntity player, String raw) {
        BankUiNetwork.Session session = BankUiNetwork.session(player);
        if (session == null || session.centralOnly || raw == null || raw.isBlank() || raw.length() > 200) {
            return;
        }
        if (!session.admin && !near(player, session.outlet)) {
            tell(player, BankPhrases.notInRange());
            BankUiNetwork.forget(player);
            return;
        }
        String[] parts = raw.trim().split(" ", 6);
        if (!BankUiAccess.actionAllowed(parts[0], session.admin, player.hasPermissionLevel(2))) {
            tell(player, BankPhrases.failure(BankPhrases.Kind.GENERIC, "denied", null, null));
            return;
        }
        BankBooks books = BankRuntime.books();
        switch (parts[0]) {
            case "admin-players" -> {
                if (parts.length >= 2) {
                    try {
                        session.playerListPage = Math.max(0, Integer.parseInt(parts[1]));
                        String[] request = raw.trim().split(" ", 3);
                        session.playerListQuery = request.length == 3 ? request[2].trim() : "";
                        session.playerListOpen = true;
                    } catch (NumberFormatException invalid) { /* Ignore malformed page. */ }
                }
            }
            case "admin-players-close" -> session.playerListOpen = false;
            case "admin-activity" -> {
                if (parts.length != 2) return;
                try {
                    session.activityPage = Math.max(0, Integer.parseInt(parts[1]));
                    session.activityOpen = true;
                } catch (NumberFormatException badPage) { return; }
            }
            case "admin-activity-close" -> session.activityOpen = false;
            case "page" -> page(player, session, parts);
            case "close" -> BankUiNetwork.forget(player);
            case "welcome-claim", "admin-welcome-set" -> welcomeGift(player, session, parts);
            case "withdraw" -> withdraw(player, books, parts);
            case "exchange" -> exchange(player, books, parts);
            case "hard-exchange-quote" -> quoteHardExchange(player, books, session, parts);
            case "hard-exchange-confirm" -> confirmHardExchange(player, session, parts);
            case "check" -> check(player, books, parts);
            case "deposit-held" -> depositHeld(player, books);
            case "deposit-transfer" -> depositTransfer(player, books, parts);
            case "note-create" -> create(player, books, parts);
            case "note-switch" -> switchRegime(player, books, parts);
            case "note-rename" -> renamePersonal(player, parts);
            case "note-auto-listing" -> autoListing(player, parts);
            case "note-quantity-preview", "note-quantity-confirm", "note-quantity-cancel" ->
                    PersonalQuantityUi.handle(player, session, parts);
            case "note-policy", "note-policy-band", "note-policy-switch", "note-reserve-switch", "note-recovery-return" -> clearingAction(player, parts);
            case "note-issue" -> issue(player, books, parts, false);
            case "note-unbacked", "issue-unbacked" -> issue(player, books, parts, true);
            case "note-retire" -> retire(player, books, parts);
            case "note-freeze" -> pauseRedemption(player, books, true);
            case "note-unfreeze" -> pauseRedemption(player, books, false);
            case "note-buy" -> trade(player, books, parts, true);
            case "note-sell" -> trade(player, books, parts, false);
            case "note-swap" -> swap(player, books, parts);
            case "note-redeem" -> redeem(player, books, parts);
            case "note-bankrupt" -> {
                session.confirm = true;
                tell(player, BankPhrases.noteBankruptAsk());
            }
            case "note-bankrupt-no" -> {
                session.confirm = false;
                tell(player, BankPhrases.noteBankruptCancelled());
            }
            case "note-bankrupt-yes" -> bankrupt(player, books, session);
            case "reserve-deposit" -> reserve(player, books, parts, true);
            case "reserve-withdraw" -> reserve(player, books, parts, false);
            case "central-reserve-deposit" -> centralReserve(player, books, parts, true);
            case "central-reserve-withdraw" -> centralReserve(player, books, parts, false);
            case "admin-rename" -> {
                String name = raw.trim().substring("admin-rename".length()).trim();
                TxResult result = BankRuntime.transact(book -> book.renameCentralCurrency(name,
                        session.admin && player.hasPermissionLevel(2)));
                player.sendMessage(net.minecraft.text.Text.literal(result.message()), false);
            }
            case "admin-adjust-preview", "admin-adjust-confirm", "admin-adjust-cancel" -> CentralAdjustmentUi.handle(player, session, parts);
            case "admin-policy-preview", "admin-policy-confirm", "admin-policy-cancel" -> CentralPolicyUi.handle(player, session, parts);
            case "admin-funding-preview", "admin-funding-confirm", "admin-funding-cancel" -> SystemFundingUi.handle(player, session, parts);
            case "admin-toll-open", "admin-toll-close", "admin-toll-preview", "admin-toll-confirm", "admin-toll-cancel" ->
                    tollAccount(player, session, parts);
            case "admin-treasury-prepare" -> {
                session.treasuryCommand = null;
                if (session.admin && player.hasPermissionLevel(2) && parts.length == 4
                        && ("deposit".equals(parts[3]) || "withdraw".equals(parts[3]))) {
                    session.treasuryCommand = "admin-treasury-" + parts[3] + " " + parts[1] + " " + parts[2];
                    session.treasuryExpires = System.currentTimeMillis() + 60_000L;
                }
            }
            case "admin-treasury-deposit", "admin-treasury-withdraw" -> {
                if (session.admin && player.hasPermissionLevel(2) && parts.length == 3) {
                    String approval = session.treasuryCommand;
                    session.treasuryCommand = null;
                    if (!raw.trim().equals(approval) || System.currentTimeMillis() > session.treasuryExpires) {
                        player.sendMessage(net.minecraft.text.Text.literal("划转预览已失效，请重新预览"), false);
                        break;
                    }
                    try {
                        if (!parts[2].matches("[0-9]{1,24}(\\.[0-9]{1,4})?")) throw new IllegalArgumentException();
                        BigDecimal quantity = new BigDecimal(parts[2]);
                        TxResult result = BankRuntime.transact(book -> book.transferTreasury(player.getUuid(),
                                parts[1], quantity, "admin-treasury-deposit".equals(parts[0])));
                        player.sendMessage(net.minecraft.text.Text.literal(result.success() ? "央行自有储蓄划转完成" : result.message()), false);
                    } catch (RuntimeException invalid) {
                        player.sendMessage(net.minecraft.text.Text.literal("请输入有效的划转数量"), false);
                    }
                }
            }
            case "admin-freeze-set" -> {
                if (session.admin && player.hasPermissionLevel(2) && parts.length == 3
                        && ("true".equals(parts[1]) || "false".equals(parts[1]))
                        && ("true".equals(parts[2]) || "false".equals(parts[2]))) {
                    TxResult result = BankRuntime.transact(book -> book.setFrozenIfMatches(
                            Boolean.parseBoolean(parts[1]), Boolean.parseBoolean(parts[2])));
                    player.sendMessage(net.minecraft.text.Text.literal(result.message()), false);
                }
            }
            case "admin-freeze" -> freeze(player, books, session);
            case "admin-unbacked" -> adminCredit(player, books, session, parts, false);
            case "admin-retire" -> adminCredit(player, books, session, parts, true);
            case "admin-backed" -> adminBacked(player, books, session, parts);
            case "admin-reserve-from-deposits" -> reserveTransfer(player, books, session, parts, true);
            case "admin-reserve-to-deposits" -> reserveTransfer(player, books, session, parts, false);
            default -> tell(player, BankPhrases.failure(BankPhrases.Kind.GENERIC, "bad_amount", null, null));
        }
        if (BankUiNetwork.session(player) != null) {
            BankUiNetwork.sync(player);
        }
    }

    private static void tollAccount(ServerPlayerEntity player, BankUiNetwork.Session session, String[] parts) {
        if (parts.length != 1 || !session.admin || !player.hasPermissionLevel(2)) return;
        var expected = session.tollSweepExpected;
        session.tollSweepExpected = null;
        if ("admin-toll-open".equals(parts[0])) {
            session.tollAccountOpen = true;
        } else if ("admin-toll-close".equals(parts[0])) {
            session.tollAccountOpen = false;
        } else if (session.tollAccountOpen && "admin-toll-preview".equals(parts[0])) {
            var amount = BankRuntime.books().tollAccountBalance();
            if (amount.signum() > 0) {
                session.tollSweepExpected = amount;
                session.tollSweepExpires = System.currentTimeMillis() + 60_000L;
            }
        } else if (session.tollAccountOpen && "admin-toll-confirm".equals(parts[0])) {
            String message = expected == null || System.currentTimeMillis() > session.tollSweepExpires
                    ? "确认已失效，请重新预览"
                    : BankRuntime.transact(book -> book.sweepTollAccount(player.hasPermissionLevel(2), expected)).message();
            player.sendMessage(net.minecraft.text.Text.literal(message), false);
        }
    }

    private static void autoListing(ServerPlayerEntity player, String[] parts) {
        if (parts.length != 3 || !("on".equals(parts[2]) || "off".equals(parts[2]))) {
            player.sendMessage(net.minecraft.text.Text.literal("自动待售参数无效。"), false);
            return;
        }
        try {
            UUID id = UUID.fromString(parts[1]);
            TxResult result = BankRuntime.transact(book -> {
                PersonalNote own = book.personalNote(player.getUuid());
                if (own == null || !own.id().equals(id)) return TxResult.fail("not_owner", "仅发行者可以调整自动待售。");
                return book.setPersonalAutoListing(player.getUuid(), own.name(), "on".equals(parts[2]));
            });
            player.sendMessage(net.minecraft.text.Text.literal(result.success()
                    ? "自动待售设置已保存。" : "未执行：" + result.code()), false);
        } catch (IllegalArgumentException invalid) {
            player.sendMessage(net.minecraft.text.Text.literal("个人货币标识无效。"), false);
        }
    }

    private static void renamePersonal(ServerPlayerEntity player, String[] parts) {
        if (parts.length != 3) {
            player.sendMessage(net.minecraft.text.Text.literal("请输入一至三个汉字或英文字母的新名称。"), false);
            return;
        }
        try {
            UUID noteId = UUID.fromString(parts[1]);
            TxResult result = BankRuntime.transact(book -> book.renamePersonalNote(
                    player.getUuid(), noteId, parts[2], player.hasPermissionLevel(2)));
            player.sendMessage(net.minecraft.text.Text.literal(result.message()), false);
        } catch (IllegalArgumentException invalid) {
            player.sendMessage(net.minecraft.text.Text.literal("个人货币标识无效。"), false);
        }
    }

    private static void clearingAction(ServerPlayerEntity player, String[] parts) {
        try {
            TxResult result;
            if ("note-policy".equals(parts[0]) && parts.length == 5) {
                NoteRegime regime = NoteRegime.valueOf(parts[1].toUpperCase(java.util.Locale.ROOT));
                BigDecimal target = exactPositive(parts[2]), lower = exactPositive(parts[3]), upper = exactPositive(parts[4]);
                result = BankRuntime.transact(book -> book.setPersonalPolicy(player.getUuid(), regime, target, lower, upper));
            } else if ("note-policy-band".equals(parts[0]) && parts.length == 3) {
                BigDecimal lower = exactPositive(parts[1]), upper = exactPositive(parts[2]);
                result = BankRuntime.transact(book -> book.setPersonalPolicyBand(player.getUuid(), lower, upper));
            } else if ("note-policy-switch".equals(parts[0]) && parts.length == 3) {
                NoteRegime expected = NoteRegime.valueOf(parts[1].toUpperCase(java.util.Locale.ROOT));
                NoteRegime desired = NoteRegime.valueOf(parts[2].toUpperCase(java.util.Locale.ROOT));
                result = BankRuntime.transact(book -> book.switchPersonalPolicyRegime(player.getUuid(), expected, desired));
            } else if ("note-reserve-switch".equals(parts[0]) && parts.length == 2) {
                result = BankRuntime.transact(book -> book.switchPersonalReserve(player.getUuid(), parts[1]));
            } else if ("note-recovery-return".equals(parts[0]) && parts.length == 2) {
                BigDecimal quantity = exactPositive(parts[1]);
                result = BankRuntime.transact(book -> book.returnRecoveredPersonal(player.getUuid(), quantity));
            } else throw new IllegalArgumentException("arguments");
            boolean policyAction = parts[0].startsWith("note-policy");
            player.sendMessage(net.minecraft.text.Text.literal(policyAction ? result.message()
                    : result.success() ? "设置已保存。" : "未执行：" + result.code()), false);
        } catch (IllegalArgumentException invalid) {
            player.sendMessage(net.minecraft.text.Text.literal("个人币设置参数无效；区间须为正数且下限不大于上限，最多四位小数。"), false);
        }
    }

    private static void welcomeGift(ServerPlayerEntity player, BankUiNetwork.Session session, String[] parts) {
        try {
            WelcomeGiftAction request = WelcomeGiftAction.parse(parts);
            TxResult result = BankRuntime.transact(book -> request.claim()
                    ? book.claimWelcomeGift(player.getUuid(), request.revision())
                    : book.configureWelcomeGift(session.admin && player.hasPermissionLevel(2), request.revision(),
                            request.enabled(), request.currency(), request.amount()));
            player.sendMessage(net.minecraft.text.Text.literal(result.message()), false);
        } catch (IllegalArgumentException invalid) {
            player.sendMessage(net.minecraft.text.Text.literal("礼包参数无效，请刷新界面后重试。"), false);
        }
    }

    private static BigDecimal exactPositive(String text) {
        if (text == null || text.length() > 40) throw new IllegalArgumentException("amount");
        BigDecimal value = new BigDecimal(text);
        if (value.signum() <= 0 || value.scale() > 4 || value.precision() > 32 || value.scale() < 0)
            throw new IllegalArgumentException("amount");
        return value;
    }

    private static void page(ServerPlayerEntity player, BankUiNetwork.Session session, String[] parts) {
        if (parts.length < 2) {
            return;
        }
        if ("management".equals(parts[1]) && !player.hasPermissionLevel(2)) {
            tell(player, BankPhrases.failure(BankPhrases.Kind.GENERIC, "denied", null, null));
            return;
        }
        session.page = parts[1];
        session.confirm = false;
    }

    private static void withdraw(ServerPlayerEntity player, BankBooks books, String[] parts) {
        if (parts.length < 3) {
            return;
        }
        boolean all = "max".equals(parts[2]) || "all".equals(parts[2]);
        BigInteger amount = amount(player, parts[2], books, parts[1]);
        if (amount == null) {
            return;
        }
        if ("note".equals(parts[1])) {
            var cash=dev.jdguo.bank.instruments.CashWithdrawal.withdraw(player,"note",amount);
            if(!cash.success()) {
                tell(player,BankPhrases.failure(BankPhrases.Kind.WITHDRAW,cash.code(),"note",null));
                return;
            }
            tell(player,BankPhrases.withdraw(BankRuntime.books(),player.getUuid(),"note",cash.amount()));
            return;
        }
        TxResult result = books.withdraw(player.getUuid(), parts[1], amount, all);
        if (!result.success()) {
            if ("insufficient_funds".equals(result.code())) {
                tell(player, BankPhrases.refused("取出", books, parts[1], dev.jdguo.bank.ledger.Money.of(amount),
                        books.balanceExact(player.getUuid(), parts[1])));
            } else {
                tell(player, BankPhrases.failure(BankPhrases.Kind.WITHDRAW, result.code(), parts[1], null));
            }
            return;
        }
        give(player, parts[1], result.amount());
        if (result.copperPaid().signum() > 0) {
            give(player, "copper", result.copperPaid());
        }
        BankRuntime.save();
        tell(player, BankPhrases.withdraw(books, player.getUuid(), parts[1], result.amount(), result.copperPaid()));
    }

    private static void quoteHardExchange(ServerPlayerEntity player, BankBooks books, BankUiNetwork.Session session, String[] parts) {
        session.exchangeQuote = null;
        session.exchangeToken = "";
        session.exchangeMessage = "请选择实物与央行券，并输入正整数实物数量。";
        if (parts.length != 4 || !parts[3].matches("[0-9]{1,9}")) return;
        var quote = books.quoteHardExchange(parts[1], parts[2], new BigInteger(parts[3]));
        if (quote == null) {
            session.exchangeMessage = "当前无法报价：请检查实物/央行券组合、有效牌价及数量（1—4096 件）。";
            return;
        }
        session.exchangeQuote = quote;
        session.exchangeToken = UUID.randomUUID().toString();
        session.exchangeExpires = System.currentTimeMillis() + 30000;
        session.exchangeMessage = books.hardExchangeDescription(quote) + "；报价 30 秒有效，确认时重新校验。";
    }

    private static void confirmHardExchange(ServerPlayerEntity player, BankUiNetwork.Session session, String[] parts) {
        if (parts.length != 2 || !parts[1].equals(session.exchangeToken) || session.exchangeQuote == null) return;
        var quote = session.exchangeQuote;
        session.exchangeQuote = null; // consume before executing: replay and double-click cannot debit twice
        session.exchangeToken = "";
        if (System.currentTimeMillis() > session.exchangeExpires) {
            session.exchangeMessage = "报价已过期，请重新预览。";
            return;
        }
        TxResult result = BankRuntime.transact(book -> book.confirmHardExchange(player.getUuid(), quote));
        session.exchangeMessage = result.message();
    }

    private static void exchange(ServerPlayerEntity player, BankBooks books, String[] parts) {
        if (parts.length < 4) {
            return;
        }
        BigInteger qty = amount(player, parts[3], null, null);
        if (qty == null) {
            return;
        }
        TxResult result = books.exchange(player.getUuid(), parts[1], parts[2], qty);
        if (!result.success()) {
            if ("insufficient_funds".equals(result.code())) {
                BigDecimal cost = books.settlementCost(parts[1], parts[2], qty);
                tell(player, BankPhrases.refused("兑换", books, parts[1],
                        cost == null ? dev.jdguo.bank.ledger.Money.ZERO : cost,
                        books.balanceExact(player.getUuid(), parts[1])));
            } else {
                tell(player, BankPhrases.failure(BankPhrases.Kind.EXCHANGE, result.code(), parts[2], parts[1]));
            }
            return;
        }
        BankRuntime.save();
        tell(player, BankPhrases.exchange(books, player.getUuid(), parts[1], parts[2], qty, result.copperPaid()));
    }

    private static void check(ServerPlayerEntity player, BankBooks books, String[] parts) {
        if (parts.length < 3) {
            return;
        }
        BigInteger amount = amount(player, parts[2], null, null);
        if (amount == null) {
            return;
        }
        UUID payee = parts.length > 3 && "self".equals(parts[3]) ? player.getUuid() : null;
        TxResult result = books.issueCheck(player.getUuid(), parts[1], amount, player.getName().getString(), payee, true);
        if (!result.success()) {
            tell(player, BankPhrases.failure(BankPhrases.Kind.ISSUE, result.code(), parts[1], null));
            return;
        }
        player.getInventory().offerOrDrop(CheckItems.create(books, books.check(result.instrumentId())));
        BankRuntime.save();
        tell(player, BankPhrases.issue(books, parts[1], result.amount(), null));
    }

    /**
     * {@code deposit-held} redeems only the bill in the main hand.
     * Copper, diamonds, bank notes, and any other bill stay where they are. 存入 is a separate action.
     */
    private static void depositHeld(ServerPlayerEntity player, BankBooks books) {
        ItemStack hand = player.getMainHandStack();
        PresentedCheck check = CheckItems.read(hand);
        if (check == null) {
            tell(player, BankPhrases.failure(BankPhrases.Kind.REDEEM, "hold_bill", null, null));
            return;
        }
        // Persist both payment and check cancellation before consuming the physical ticket.
        // A crash leaving the item behind is safe: the durable check record rejects its replay.
        TxResult result = BankRuntime.transact(candidate -> candidate.redeemCheck(player.getUuid(), check));
        if (result.success() || "already_redeemed".equals(result.code()) || "tampered".equals(result.code())) hand.setCount(0);
        tell(player, result.success()
                ? BankPhrases.redeemResult(BankRuntime.books(), player.getUuid(), check.currency(), result)
                : "save_failed".equals(result.code()) || "bank_not_ready".equals(result.code())
                    ? new dev.jdguo.bank.text.Spoken("[银行] " + result.message() + "，汇票已保留。", "Bill retained: " + result.message(), dev.jdguo.bank.text.Tone.RED)
                    : BankPhrases.failure(BankPhrases.Kind.REDEEM, result.code(), check.currency(), null));
    }

    /** {@code check} is the bill in the main hand, or null when that hand is empty or is not a bill. */
    static MainHandBill redeemMainHandBill(BankBooks books, UUID player, PresentedCheck check) {
        if (check == null) {
            return MainHandBill.refuse(BankPhrases.failure(BankPhrases.Kind.REDEEM, "hold_bill", null, null));
        }
        TxResult result = books.redeemCheck(player, check);
        boolean clear = result.success() || "already_redeemed".equals(result.code()) || "tampered".equals(result.code());
        dev.jdguo.bank.text.Spoken spoken = result.success()
                ? BankPhrases.redeemResult(books, player, check.currency(), result)
                : BankPhrases.failure(BankPhrases.Kind.REDEEM, result.code(), check.currency(), null);
        return new MainHandBill(spoken, clear, result.success());
    }

    static final class MainHandBill {
        private final dev.jdguo.bank.text.Spoken spoken;
        private final boolean clearHand;
        private final boolean saveLedger;

        private MainHandBill(dev.jdguo.bank.text.Spoken spoken, boolean clearHand, boolean saveLedger) {
            this.spoken = spoken;
            this.clearHand = clearHand;
            this.saveLedger = saveLedger;
        }

        static MainHandBill refuse(dev.jdguo.bank.text.Spoken spoken) {
            return new MainHandBill(spoken, false, false);
        }

        dev.jdguo.bank.text.Spoken spoken() {
            return spoken;
        }

        boolean clearHand() {
            return clearHand;
        }

        boolean saveLedger() {
            return saveLedger;
        }
    }

    /** Move a typed quantity of one currency from the backpack into the account. */
    private static void depositTransfer(ServerPlayerEntity player, BankBooks books, String[] parts) {
        if (parts.length < 3) {
            return;
        }
        var def = books.currency(parts[1]);
        if (def == null) {
            return;
        }
        boolean all = "all".equals(parts[2]) || "max".equals(parts[2]);
        BigInteger amount = all ? heldCommodityOrNotes(player, def) : amount(player, parts[2], null, null);
        if (amount == null) {
            return;
        }
        if (amount.signum() <= 0) {
            tell(player, BankPhrases.failure(BankPhrases.Kind.DEPOSIT, "empty_hand", def.id(), null));
            return;
        }
        if (def.kind() == dev.jdguo.bank.currency.CurrencyKind.COMMODITY) {
            int need = amount.min(BigInteger.valueOf(Integer.MAX_VALUE)).intValue();
            int have = countCommodity(player, def.itemId());
            if (have < need) {
                tell(player, BankPhrases.failure(BankPhrases.Kind.DEPOSIT, "empty_hand", def.id(), null));
                return;
            }
            int taken = takeCommodity(player, def.itemId(), need);
            if (taken <= 0) {
                tell(player, BankPhrases.failure(BankPhrases.Kind.DEPOSIT, "empty_hand", def.id(), null));
                return;
            }
            TxResult result = books.deposit(player.getUuid(), def.id(), BigInteger.valueOf(taken));
            if (!result.success()) {
                give(player, def.id(), BigInteger.valueOf(taken));
                tell(player, BankPhrases.failure(BankPhrases.Kind.DEPOSIT, result.code(), def.id(), null));
                return;
            }
            BankRuntime.save();
            tell(player, BankPhrases.deposit(books, player.getUuid(), def.id(), result.amount()));
            return;
        }
        List<Pile> piles = centralPiles(player);
        List<Bite> bites = pickSheets(piles, amount);
        if (bites == null) {
            tell(player, BankPhrases.failure(BankPhrases.Kind.DEPOSIT, "empty_hand", "note", null));
            return;
        }
        BigInteger deposited = BigInteger.ZERO;
        var inventory = player.getInventory();
        for (Bite bite : bites) {
            ItemStack stack = inventory.getStack(bite.slot());
            PresentedNote presented = NotePaper.read(stack);
            if (presented == null) {
                continue;
            }
            TxResult result = books.redeemPaper(player.getUuid(), presented, BigInteger.valueOf(bite.sheets()));
            if (!result.success()) {
                continue;
            }
            stack.decrement(bite.sheets());
            deposited = deposited.add(result.amount());
        }
        if (deposited.signum() == 0) {
            tell(player, BankPhrases.failure(BankPhrases.Kind.DEPOSIT, "empty_hand", "note", null));
            return;
        }
        BankRuntime.save();
        tell(player, BankPhrases.depositPaper(books, player.getUuid(), "央行券", "bank note", deposited, deposited.compareTo(amount) < 0));
    }

    private static BigInteger heldCommodityOrNotes(ServerPlayerEntity player, dev.jdguo.bank.currency.CurrencyDef def) {
        if (def.kind() == dev.jdguo.bank.currency.CurrencyKind.COMMODITY) {
            return BigInteger.valueOf(countCommodity(player, def.itemId()));
        }
        BigInteger sum = BigInteger.ZERO;
        for (Pile pile : centralPiles(player)) {
            sum = sum.add(pile.face().multiply(BigInteger.valueOf(pile.count())));
        }
        return sum;
    }

    private static List<Pile> centralPiles(ServerPlayerEntity player) {
        List<Pile> piles = new ArrayList<>();
        var inventory = player.getInventory();
        for (int slot = 0; slot < inventory.size(); slot++) {
            ItemStack stack = inventory.getStack(slot);
            if (!NotePaper.tagged(stack)) {
                continue;
            }
            PresentedNote presented = NotePaper.read(stack);
            if (presented == null || !presented.central() || presented.face() == null) {
                continue;
            }
            piles.add(new Pile(slot, presented.face(), stack.getCount()));
        }
        return piles;
    }

    /** Whole sheets only. Returns null when the piles cannot make the target exactly. */
    static List<Bite> pickSheets(List<Pile> piles, BigInteger target) {
        if (target == null || target.signum() <= 0) {
            return null;
        }
        BigInteger left = target;
        List<Bite> bites = new ArrayList<>();
        for (Pile pile : piles) {
            if (left.signum() == 0) {
                break;
            }
            if (pile.face() == null || pile.face().signum() <= 0 || pile.count() <= 0) {
                continue;
            }
            int sheets = left.divide(pile.face()).min(BigInteger.valueOf(pile.count())).intValue();
            if (sheets <= 0) {
                continue;
            }
            bites.add(new Bite(pile.slot(), sheets));
            left = left.subtract(pile.face().multiply(BigInteger.valueOf(sheets)));
        }
        return left.signum() == 0 ? bites : null;
    }

    record Pile(int slot, BigInteger face, int count) {}

    record Bite(int slot, int sheets) {}

    private static int countCommodity(ServerPlayerEntity player, String itemId) {
        int count = 0;
        var inventory = player.getInventory();
        for (int slot = 0; slot < inventory.size(); slot++) {
            ItemStack stack = inventory.getStack(slot);
            if (!stack.isEmpty() && itemId.equals(Registries.ITEM.getId(stack.getItem()).toString())) {
                count += stack.getCount();
            }
        }
        return count;
    }

    private static int takeCommodity(ServerPlayerEntity player, String itemId, int need) {
        int left = need;
        var inventory = player.getInventory();
        for (int slot = 0; slot < inventory.size() && left > 0; slot++) {
            ItemStack stack = inventory.getStack(slot);
            if (stack.isEmpty() || !itemId.equals(Registries.ITEM.getId(stack.getItem()).toString())) {
                continue;
            }
            int take = Math.min(left, stack.getCount());
            stack.decrement(take);
            left -= take;
        }
        return need - left;
    }

    private static void switchRegime(ServerPlayerEntity player, BankBooks books, String[] parts) {
        if (parts.length < 2) {
            tell(player, BankPhrases.noteSwitchUsage());
            return;
        }
        NoteRegime regime = switch (parts[1]) {
            case "float" -> NoteRegime.FLOAT;
            case "peg" -> NoteRegime.PEG;
            case "hard" -> NoteRegime.HARD;
            default -> null;
        };
        String anchor = parts.length >= 3 ? parts[2] : null;
        RegimePreview result = books.switchPersonalRegime(player.getUuid(), regime, anchor);
        if (result.applied()) {
            BankRuntime.save();
        }
        tell(player, BankPhrases.regimeSwitch(result));
    }

    private static void create(ServerPlayerEntity player, BankBooks books, String[] parts) {
        if (parts.length < 5) {
            if (parts.length >= 2) {
                tell(player, BankPhrases.noteNameAfterRegime(parts[1]));
            }
            return;
        }
        NoteRegime regime = switch (parts[1]) {
            case "peg" -> NoteRegime.PEG;
            case "hard" -> NoteRegime.HARD;
            case "float" -> NoteRegime.FLOAT;
            default -> null;
        };
        if (regime == null) {
            tell(player, BankPhrases.noteRejected("anchor"));
            return;
        }
        BigInteger par = amount(player, parts[4], null, null);
        if (par == null) {
            return;
        }
        NoteTrade result = books.createPersonalNote(player.getUuid(), parts[3], regime, parts[2], par);
        if (!result.success()) {
            tell(player, BankPhrases.noteRejected(result.code()));
            return;
        }
        BankRuntime.save();
        tell(player, BankPhrases.noteNamed(result.note()));
    }

    private static void issue(ServerPlayerEntity player, BankBooks books, String[] parts, boolean unbacked) {
        if (parts.length < 2) {
            return;
        }
        BigInteger amount = amount(player, parts[1], null, null);
        if (amount == null) {
            return;
        }
        NoteTrade result = unbacked
                ? books.issuePersonalNoteUnbacked(player.getUuid(), amount)
                : books.issuePersonalNote(player.getUuid(), amount);
        if (!result.success()) {
            tell(player, BankPhrases.noteRejected(result.code()));
            return;
        }
        BankRuntime.save();
        tell(player, unbacked
                ? BankPhrases.noteUnbacked(books, result.note(), amount)
                : BankPhrases.noteIssued(books, result.note(), amount));
    }

    private static void retire(ServerPlayerEntity player, BankBooks books, String[] parts) {
        if (parts.length < 2) {
            return;
        }
        BigInteger amount = amount(player, parts[1], null, null);
        if (amount == null) {
            return;
        }
        NoteTrade result = books.retirePersonalNote(player.getUuid(), amount);
        if (!result.success()) {
            tell(player, BankPhrases.noteRejected(result.code()));
            return;
        }
        BankRuntime.save();
        tell(player, BankPhrases.noteRetired(result.note(), amount));
    }

    private static void pauseRedemption(ServerPlayerEntity player, BankBooks books, boolean paused) {
        NoteTrade result = books.setPersonalRedemptionPaused(player.getUuid(), paused);
        if (!result.success()) {
            tell(player, BankPhrases.noteRejected(result.code()));
            return;
        }
        BankRuntime.save();
        tell(player, paused
                ? BankPhrases.noteRedemptionPaused(result.note())
                : BankPhrases.noteRedemptionResumed(result.note()));
    }

    private static void trade(ServerPlayerEntity player, BankBooks books, String[] parts, boolean buy) {
        if (MarketSettlement.externalPersonalMarket()) {
            tell(player, BankPhrases.noteRejected("market_external"));
            return;
        }
        if (parts.length < 3) {
            return;
        }
        BigInteger amount = amount(player, parts[2], null, null);
        if (amount == null) {
            return;
        }
        NoteTrade result = buy
                ? books.buyPersonalNote(player.getUuid(), parts[1], amount)
                : books.sellPersonalNote(player.getUuid(), parts[1], amount);
        if (!result.success()) {
            tell(player, BankPhrases.noteRejected(result.code()));
            return;
        }
        BankRuntime.save();
        tell(player, BankPhrases.noteTrade(buy, result.note().name(), amount, result.centralPaidExact(), result.copperPaid(), books, player.getUuid()));
    }

    private static void swap(ServerPlayerEntity player, BankBooks books, String[] parts) {
        if (MarketSettlement.externalPersonalMarket()) {
            tell(player, BankPhrases.noteRejected("market_external"));
            return;
        }
        if (parts.length < 4) {
            return;
        }
        BigInteger amount = amount(player, parts[3], null, null);
        if (amount == null) {
            return;
        }
        SwapTrade result = books.swapPersonalNotes(player.getUuid(), parts[1], parts[2], amount);
        if (!result.success()) {
            tell(player, BankPhrases.noteRejected(result.code()));
            return;
        }
        BankRuntime.save();
        tell(player, BankPhrases.noteSwap(result, books, player.getUuid()));
    }

    private static void redeem(ServerPlayerEntity player, BankBooks books, String[] parts) {
        if (parts.length < 4) {
            return;
        }
        BigInteger amount = amount(player, parts[3], null, null);
        if (amount == null) {
            return;
        }
        PersonalRedemptionService.redeem(player, parts[1], new BigDecimal(amount));
    }

    private static void bankrupt(ServerPlayerEntity player, BankBooks books, BankUiNetwork.Session session) {
        if (!session.confirm) {
            return;
        }
        session.confirm = false;
        NoteTrade result = books.declareBankruptcy(player.getUuid(), null, player.hasPermissionLevel(2));
        if (!result.success()) {
            tell(player, BankPhrases.noteRejected(result.code()));
            return;
        }
        BankRuntime.save();
        tell(player, BankPhrases.noteBankrupt(books, result.note()));
    }

    private static void reserve(ServerPlayerEntity player, BankBooks books, String[] parts, boolean deposit) {
        if (parts.length < 2) return;
        try {
            BigDecimal quantity = exactPositive(parts[1]);
            TxResult posted = BankRuntime.transact(book -> deposit
                    ? book.depositPersonalReserveExact(player.getUuid(), quantity)
                    : book.withdrawPersonalReserveExact(player.getUuid(), quantity));
            player.sendMessage(net.minecraft.text.Text.literal(posted.success()
                    ? "准备金已" + (deposit ? "存入 " : "转回储蓄 ") + quantity.toPlainString() + "。"
                    : "未执行：" + posted.code()), false);
        } catch (IllegalArgumentException invalid) {
            player.sendMessage(net.minecraft.text.Text.literal("请输入正数，最多四位小数。"), false);
        }
    }

    /** Always the 央行券 央行准备金账户, including when the note's issuance reserve is a commodity. */
    private static void centralReserve(ServerPlayerEntity player, BankBooks books, String[] parts, boolean deposit) {
        if (parts.length < 2) {
            return;
        }
        BigInteger amount = amount(player, parts[1], null, null);
        if (amount == null) {
            return;
        }
        TxResult result = deposit
                ? books.depositCentralReserve(player.getUuid(), amount)
                : books.withdrawCentralReserve(player.getUuid(), amount);
        if (!result.success()) {
            tellReserve(player, books, result);
            return;
        }
        BankRuntime.save();
        tell(player, BankPhrases.centralReserveMoved(deposit, amount));
    }

    private static void tellReserve(ServerPlayerEntity player, BankBooks books, TxResult result) {
        PersonalNote note = books.personalNote(player.getUuid());
        String currency = note == null ? "note" : note.reserveCurrency();
        if ("short_reserve".equals(result.code())) {
            tell(player, BankPhrases.personalReserveShort(books, currency));
            return;
        }
        tell(player, BankPhrases.noteRejected(result.code()));
    }

    private static dev.jdguo.bank.text.Spoken reserveSpoken(BankBooks books, java.util.UUID player, boolean deposit, BigInteger amount, boolean centralAccount) {
        PersonalNote note = books.personalNote(player);
        if (!centralAccount && note != null && !"note".equals(note.reserveCurrency())) {
            return BankPhrases.personalReserveMoved(books, note.reserveCurrency(), deposit, amount);
        }
        return BankPhrases.centralReserveMoved(deposit, amount);
    }

    private static void freeze(ServerPlayerEntity player, BankBooks books, BankUiNetwork.Session session) {
        if (!session.admin || !player.hasPermissionLevel(2)) {
            tell(player, BankPhrases.failure(BankPhrases.Kind.GENERIC, "denied", null, null));
            return;
        }
        books.setFrozen(!books.frozen());
        BankRuntime.save();
        tell(player, BankPhrases.freeze(books.frozen()));
    }

    /** Explicit amount or all remaining policy room, as on the vanilla management page. */
    private static void adminBacked(ServerPlayerEntity player, BankBooks books, BankUiNetwork.Session session, String[] parts) {
        if (!session.admin || !player.hasPermissionLevel(2) || parts.length < 2) {
            tell(player, BankPhrases.failure(BankPhrases.Kind.GENERIC, "denied", null, null));
            return;
        }
        if (books.currency(parts[1]) == null) {
            tell(player, BankPhrases.failure(BankPhrases.Kind.CREDIT_BACKED, "unknown_currency", parts[1], null));
            return;
        }
        BigInteger amount;
        if (parts.length >= 3) {
            amount = amount(player, parts[2], null, null);
            if (amount == null) {
                return;
            }
        } else {
            amount = books.issuableRoom(books.currency(parts[1]));
            if (amount.signum() <= 0) {
                String code = books.effectiveMode(books.currency(parts[1])) == IssuanceBackingMode.FULL_RESERVE
                        ? "over_cap" : "over_policy";
                tell(player, BankPhrases.failure(BankPhrases.Kind.CREDIT_BACKED, code, parts[1], null));
                return;
            }
        }
        TxResult result = BankRuntime.transact(book -> book.creditByPolicy(player.getUuid(), parts[1], amount));
        if (!result.success()) {
            if ("over_collateral".equals(result.code())) {
                tell(player, BankPhrases.backedOverRoom(books, parts[1], amount, books.backedRoom(books.currency(parts[1]))));
            } else {
                tell(player, BankPhrases.failure(BankPhrases.Kind.CREDIT_BACKED, result.code(), parts[1], null));
            }
            return;
        }
        tell(player, BankPhrases.credit(BankRuntime.books(), "backed", parts[1], result.amount(), player.getName().getString()));
    }

    private static void reserveTransfer(ServerPlayerEntity player, BankBooks books, BankUiNetwork.Session session,
                                        String[] parts, boolean fromDeposits) {
        if (!session.admin || !player.hasPermissionLevel(2) || parts.length < 3) {
            tell(player, BankPhrases.failure(BankPhrases.Kind.GENERIC, "denied", null, null));
            return;
        }
        BigDecimal amount;
        try {
            amount = dev.jdguo.bank.ledger.Money.parse(parts[2]);
        } catch (RuntimeException error) {
            tell(player, BankPhrases.amountProblem(error.getMessage()));
            return;
        }
        TxResult result = BankRuntime.transact(book -> book.transferReserve(parts[1], amount, fromDeposits));
        if (!result.success()) {
            tell(player, BankPhrases.reserveTransfer(fromDeposits, parts[1], result.code(), amount, books));
            return;
        }
        tell(player, BankPhrases.reserveTransfer(fromDeposits, parts[1], "ok", amount, BankRuntime.books()));
    }

    private static void adminCredit(ServerPlayerEntity player, BankBooks books, BankUiNetwork.Session session, String[] parts, boolean retire) {
        if (!session.admin || !player.hasPermissionLevel(2) || parts.length < 3) {
            tell(player, BankPhrases.failure(BankPhrases.Kind.GENERIC, "denied", null, null));
            return;
        }
        BigInteger amount = amount(player, parts[2], null, null);
        if (amount == null) {
            return;
        }
        TxResult result = BankRuntime.transact(book -> retire
                ? book.retire(player.getUuid(), parts[1], amount)
                : book.creditUnbacked(player.getUuid(), parts[1], amount));
        if (!result.success()) {
            tell(player, BankPhrases.failure(retire ? BankPhrases.Kind.RETIRE : BankPhrases.Kind.CREDIT_UNBACKED, result.code(), parts[1], null));
            return;
        }
        tell(player, BankPhrases.credit(BankRuntime.books(), retire ? "retire" : "unbacked", parts[1], result.amount(), player.getName().getString()));
    }

    private static BigInteger amount(ServerPlayerEntity player, String raw, BankBooks books, String currency) {
        try {
            if (("max".equals(raw) || "all".equals(raw)) && books != null) {
                return books.balance(player.getUuid(), currency);
            }
            return Amounts.parse(raw);
        } catch (RuntimeException error) {
            tell(player, BankPhrases.amountProblem(error.getMessage()));
            return null;
        }
    }

    private static void give(ServerPlayerEntity player, String currency, BigInteger amount) {
        var def = BankRuntime.books().currency(currency);
        if (def == null || amount.signum() <= 0) {
            return;
        }
        var item = Registries.ITEM.get(new Identifier(def.itemId()));
        int left = amount.intValue();
        while (left > 0) {
            int count = Math.min(item.getMaxCount(), left);
            player.getInventory().offerOrDrop(new ItemStack(item, count));
            left -= count;
        }
    }

    private static boolean near(ServerPlayerEntity player, String outletName) {
        OutletPoint outlet = BankRuntime.books().outlet(outletName);
        if (outlet == null) {
            return false;
        }
        String world = player.getWorld().getRegistryKey().getValue().toString();
        double limit = Math.max(outlet.radius(), 6.0) + 1.5;
        return outlet.distanceSquared(world, player.getX(), player.getY(), player.getZ()) <= limit * limit;
    }

    private static void tell(ServerPlayerEntity player, dev.jdguo.bank.text.Spoken spoken) {
        var message = BankTalk.text(player, spoken);
        BankUiNetwork.recordReceipt(player, message.getString());
        player.sendMessage(message, false);
    }
}
