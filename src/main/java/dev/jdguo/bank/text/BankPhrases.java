package dev.jdguo.bank.text;

import dev.jdguo.bank.currency.CurrencyDef;
import dev.jdguo.bank.ledger.BankBooks;
import dev.jdguo.bank.ledger.CentralAdjustment;
import dev.jdguo.bank.currency.IssuanceBackingMode;
import dev.jdguo.bank.market.PersonalMarket;
import dev.jdguo.bank.market.PersonalNote;
import dev.jdguo.bank.market.RegimePreview;
import dev.jdguo.bank.market.Redemption;
import dev.jdguo.bank.market.SwapTrade;
import dev.jdguo.bank.ledger.CompactFormat;
import dev.jdguo.bank.ledger.Money;
import dev.jdguo.bank.ledger.Supply;
import dev.jdguo.bank.ledger.TxResult;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Player-facing chat. Chinese follows the original datapack tellraw lines.
 * English is the same information, not a word-for-word gloss.
 * Command names and placeholders stay ASCII in both languages.
 */
public final class BankPhrases {
    public enum Kind {
        DEPOSIT, WITHDRAW, EXCHANGE, REDEEM, ISSUE, CREDIT_UNBACKED, CREDIT_BACKED, RETIRE, GENERIC
    }

    private BankPhrases() {}

    public static Spoken feedback(Kind kind, TxResult result, BankBooks books, UUID player,
                                  String currency, String other) {
        if (result.success()) {
            return switch (kind) {
                case DEPOSIT -> deposit(books, player, currency, result.amount());
                case WITHDRAW -> withdraw(books, player, currency, result.amount());
                case EXCHANGE -> exchange(books, player, other, currency, result.amount());
                case REDEEM -> redeem(books, player, currency, result.amount());
                case ISSUE -> issue(books, currency, result.amount(), null);
                case CREDIT_UNBACKED -> credit(books, "unbacked", currency, result.amount(), null);
                case CREDIT_BACKED -> credit(books, "backed", currency, result.amount(), null);
                case RETIRE -> credit(books, "retire", currency, result.amount(), null);
                case GENERIC -> line(Tone.GREEN, "已完成。", "Done.");
            };
        }
        return failure(kind, result.code(), currency, other);
    }

    public static Spoken deposit(BankBooks books, UUID player, String currency, BigInteger amount) {
        String n = CompactFormat.format(amount);
        Tone tone = "diamond".equals(currency) ? Tone.AQUA : Tone.GOLD;
        String zhName = depositNameZh(books, currency);
        String enName = shortEn(books, currency);
        return line(tone,
                "存入 " + zhName + " ×" + n + " 成功" + balancesZh(books, player),
                "Deposited " + enName + " ×" + n + balancesEn(books, player));
    }

    public static Spoken withdraw(BankBooks books, UUID player, String currency, BigInteger amount) {
        return withdraw(books, player, currency, amount, BigInteger.ZERO);
    }

    public static Spoken depositPaper(BankBooks books, UUID player, String zhName, String enName, BigInteger amount, boolean trimmed) {
        String n = CompactFormat.format(amount);
        String extra = trimmed ? "，多出的是复制件，已收回" : "";
        String extraEn = trimmed ? ". Extra copies were taken back" : "";
        return line(Tone.GOLD,
                "存入 " + zhName + " ×" + n + " 成功" + extra + balancesZh(books, player),
                "Deposited " + enName + " ×" + n + extraEn + balancesEn(books, player));
    }

    public static Spoken withdrawPersonal(BankBooks books, UUID player, String name, BigInteger amount, BigInteger left) {
        String n = CompactFormat.format(amount);
        return line(Tone.GOLD,
                "取出 个人币「" + name + "」×" + n + " 成功 ｜账户剩余 " + CompactFormat.format(left) + balancesZh(books, player),
                "Withdrew personal note \"" + name + "\" ×" + n + " | " + CompactFormat.format(left) + " still on the account" + balancesEn(books, player));
    }

    public static Spoken withdraw(BankBooks books, UUID player, String currency, BigInteger amount, BigInteger copper) {
        String n = CompactFormat.format(amount);
        Tone tone = "diamond".equals(currency) ? Tone.AQUA : Tone.GOLD;
        return line(tone,
                "取出 " + withdrawNameZh(books, currency) + "×" + n + changeZh(copper) + balancesZh(books, player),
                "Withdrew " + shortEn(books, currency) + " ×" + n + changeEn(copper) + balancesEn(books, player));
    }

    /** {@code pay} is what the player spends, {@code receive} is what they get, {@code qty} is the received amount. */
    public static Spoken exchange(BankBooks books, UUID player, String pay, String receive, BigInteger qty) {
        return exchange(books, player, pay, receive, qty, BigInteger.ZERO);
    }

    public static Spoken exchange(BankBooks books, UUID player, String pay, String receive, BigInteger qty, BigInteger copper) {
        String n = CompactFormat.format(qty);
        boolean buyDiamond = "diamond".equals(receive);
        boolean sellDiamond = "diamond".equals(pay);
        if (buyDiamond && !sellDiamond) {
            return line(Tone.GREEN,
                    "买入 钻×" + n + " 成功" + changeZh(copper) + balancesZh(books, player),
                    "Bought diamond ×" + n + changeEn(copper) + balancesEn(books, player));
        }
        if (sellDiamond && !buyDiamond) {
            return line(Tone.DARK_RED,
                    "卖出 钻×" + n + " 成功" + changeZh(copper) + balancesZh(books, player),
                    "Sold diamond ×" + n + changeEn(copper) + balancesEn(books, player));
        }
        return line(Tone.GREEN,
                "兑换 " + nameZh(books, receive) + "×" + n + " 成功" + changeZh(copper) + balancesZh(books, player),
                "Exchanged for " + shortEn(books, receive) + " ×" + n + changeEn(copper) + balancesEn(books, player));
    }

    /** A complete refusal that names the currency, the amount required, and the balance on the books. */
    public static Spoken refused(String actionZh, BankBooks books, String currency, BigDecimal need, BigDecimal have) {
        String name = nameZh(books, currency);
        String needText = Money.display(need);
        String haveText = Money.display(have);
        return line(Tone.RED,
                "账户里的" + name + "不够" + actionZh + "。需要 " + needText + " " + name
                        + "，现在只有 " + haveText + " " + name + "，这次已全部拒绝，不会只支付一部分。",
                "The " + shortEn(books, currency) + " balance is short. " + needText + " is required and "
                        + haveText + " is on the account, so the whole request was refused.");
    }

    public static Spoken failure(Kind kind, String code, String currency, String other) {
        if ("insufficient_funds".equals(code) && kind == Kind.EXCHANGE) {
            if ("copper".equals(other)) {
                return line(Tone.RED, "铜锭余额不足，这次兑换已全部拒绝，不会只换一部分。", "Not enough copper, so none was exchanged.");
            }
            if ("diamond".equals(other)) {
                return line(Tone.RED, "钻石余额不足，这次兑换已全部拒绝，不会只换一部分。", "Not enough diamonds, so none was exchanged.");
            }
        }
        return switch (code == null ? "" : code) {
            case "insufficient_funds" -> line(Tone.RED,
                    "账户余额不足，这次已全部拒绝，不会只支付一部分。",
                    "The balance is short, so the whole request was refused.");
            case "insufficient_reserves" -> line(Tone.RED, "银行准备金不足。", "The vault doesn't have enough reserves.");
            case "unknown_currency" -> line(Tone.RED, "没有这种货币。", "No such currency.");
            case "bad_amount" -> line(Tone.RED, "金额无效。", "That amount isn't valid.");
            case "not_commodity" -> line(Tone.RED, "这里只收铜锭、钻石，或纸质央行券。", "This slot only takes copper ingots, diamonds, or bank-note paper.");
            case "not_note" -> line(Tone.RED, "手上要拿着纸质央行券。", "Hold bank-note paper in your main hand.");
            case "bankrupt" -> line(Tone.RED, "这张个人币已经破产，纸还在，但不能入账。", "This personal note is bankrupt. The paper stays, but it cannot be deposited.");
            case "note_spent" -> line(Tone.RED, "这些央行券已经入过账，或是复制件，不能再存。", "These bank notes were already deposited, or they are copies.");
            case "note_tampered" -> line(Tone.RED, "这张纸和账对不上。", "This paper doesn't match the books.");
            case "too_many_items" -> line(Tone.RED, "一次取太多了。大额请开汇票。", "That's too many items at once. Issue a bill for a large amount.");
            case "cash_inventory_full" -> line(Tone.RED, "背包装不下整笔纸币，未扣款。请腾出空间、减少金额或开汇票。", "Not enough inventory space for the entire cash withdrawal; nothing was debited.");
            case "cash_delivery_pending" -> line(Tone.RED, "有待核对的取现，尚未重复扣款。请按原金额重试领取或联系管理员。", "A cash withdrawal is pending. Retry the original amount or ask an administrator to reconcile it.");
            case "frozen" -> line(Tone.RED, "已暂停央行券兑付。", "Bank-note redemption is suspended.");
            case "no_market" -> line(Tone.RED, "这种货币无法报价。", "That currency cannot be quoted.");
            case "no_quote" -> line(Tone.RED, "暂无牌价，这次兑换已全部拒绝。", "There is no quote, so nothing was exchanged.");
            case "whole_physical_required" -> line(Tone.RED, "实物不能拆分，请在实物货币兑换中按整件数量预览；铜与钻石互兑可经央行券进行。", "Physical items require whole quantities. Use the physical exchange preview.");
            case "no_unallocated" -> line(Tone.RED, "央行自有储蓄中的可售央行券不足，这次已全部拒绝，不会自动增发。", "Central-owned note inventory is insufficient; no notes were issued.");
            case "manual_issue" -> line(Tone.RED, "央行券只能由管理员发行或注销，不能用兑换增加。", "Bank notes change only when an operator issues or retires them.");
            case "insufficient_deposits" -> line(Tone.RED, "中央银行存款不足，这次已全部拒绝，不会凭空增加准备金。", "Central-bank deposits are short, so nothing was posted.");
            case "not_issuable" -> line(Tone.RED, "这种货币不能这样发行。", "This currency can't be issued that way.");
            case "over_collateral" -> line(Tone.RED, "抵押发行额度不足，整笔未发行。", "Insufficient collateral. No notes issued.");
            case "over_policy" -> line(Tone.RED, "政策信用额度不足，整笔未发行。", "Credit ceiling exceeded. No notes issued.");
            case "over_cap" -> line(Tone.RED, "尚可按准备金发行的额度不足，这次已全部拒绝。", "Reserve-backed room is short, so the whole issue was refused.");
            case "hold_bill" -> line(Tone.RED, "请把一张汇票拿在手上。", "Hold one bill in your main hand.");
            case "invalid_check" -> line(Tone.RED, "认不出这张票据。", "Unrecognized bill.");
            case "tampered" -> line(Tone.RED, "票据和存根对不上。", "The bill doesn't match the stub.");
            case "already_redeemed" -> line(Tone.RED, "这张汇票已经兑付过。", "This bill has already been paid.");
            case "wrong_payee" -> line(Tone.RED, "这张票据不是开给你的。", "This bill isn't made out to you.");
            case "denied" -> line(Tone.RED, "只有管理员能做这件事。", "Only an operator can do that.");
            case "empty_hand" -> line(Tone.RED, "背包里没有这么多。", "Your pack doesn't have that many.");
            default -> line(Tone.RED, "办不到。", "That didn't work.");
        };
    }

    public static Spoken redeem(BankBooks books, UUID player, String currency, BigInteger amount) {
        return redeem(books, player, currency, amount, BigInteger.ZERO);
    }

    public static Spoken redeem(BankBooks books, UUID player, String currency, BigInteger amount, BigInteger copper) {
        return line(Tone.AQUA,
                "兑付 " + nameZh(books, currency) + " ×" + CompactFormat.format(amount) + " 成功" + changeZh(copper) + balancesZh(books, player),
                "Paid " + shortEn(books, currency) + " ×" + CompactFormat.format(amount) + changeEn(copper) + balancesEn(books, player));
    }

    /** Preserve the exact funded-change / retained-entitlement result in both bill entry points. */
    public static Spoken redeemResult(BankBooks books, UUID player, String currency, dev.jdguo.bank.ledger.TxResult result) {
        Spoken base = redeem(books, player, currency, result.amount(), result.copperPaid());
        int separator = result.message().indexOf("; 实物零头");
        if (separator < 0) return base;
        String detail = result.message().substring(separator + 2);
        return new Spoken(base.zh() + "；" + detail, base.en() + "; " + detail, base.tone());
    }

    public static Spoken issue(BankBooks books, String currency, BigInteger amount, String playerName) {
        String tail = playerName == null || playerName.isBlank() ? "" : " → " + playerName;
        String n = CompactFormat.format(amount);
        return line(Tone.GREEN,
                "开出 " + nameZh(books, currency) + " 汇票 ×" + n + tail,
                "Issued a " + shortEn(books, currency) + " bill ×" + n + tail);
    }

    public static Spoken reserveTransfer(boolean fromDeposits, String currency, String code, BigDecimal amount, BankBooks books) {
        String label = fromDeposits ? "从存款转入准备金" : "从准备金转回存款";
        String name = nameZh(books, currency);
        String n = Money.display(amount);
        if ("ok".equals(code)) {
            return line(Tone.GREEN, label + "：" + name + " ×" + n + "。", label + ": " + n);
        }
        if ("insufficient_deposits".equals(code)) {
            return line(Tone.RED, "中央银行存款里的" + name + "不够转出 ×" + n + "，这次已全部拒绝，不会凭空增加准备金。",
                    "Deposits cannot cover " + n + ".");
        }
        if ("insufficient_reserves".equals(code)) {
            return line(Tone.RED, "发行准备金里的" + name + "不够转回存款 ×" + n + "，这次已全部拒绝。",
                    "Issuance reserves cannot cover " + n + ".");
        }
        return line(Tone.RED, label + "办不到。", "That reserve transfer did not post.");
    }

    private static String centralRate(BigDecimal rate) {
        return rate == null ? "—" : Money.stored(rate);
    }

    /** Chat and chest both show the server's exact consequences, including a lost quote. */
    public static List<Spoken> centralPreview(CentralAdjustment q) {
        if (!q.allowed()) return List.of(new Spoken(q.reason(), q.reason(), Tone.RED));
        var before = q.before();
        var after = q.after();
        String action = ("increase".equals(q.direction()) ? "+" : "−") + q.amount() + " " + q.currency();
        String liabilities = Money.stored(before.liabilities()) + " → " + Money.stored(after.liabilities());
        String m1 = Money.stored(before.publicM1()) + " → " + Money.stored(after.publicM1());
        String free = before.diamondEquivalentFree() + " → " + after.diamondEquivalentFree();
        String collateral = before.collateralRoom() + " → " + after.collateralRoom();
        String credit = before.creditPolicyRoom() + " → " + after.creditPolicyRoom();
        String rate = centralRate(q.rateBefore()) + " → " + centralRate(q.rateAfter());
        String treasury = Money.stored(q.treasuryBefore()) + " → " + Money.stored(q.treasuryAfter());
        List<Spoken> lines = new ArrayList<>();
        lines.add(new Spoken(q.channel().label() + "  " + action, q.channel().name() + "  " + action, Tone.GOLD));
        lines.add(new Spoken("央行券负债 " + liabilities, "Note liabilities " + liabilities, Tone.AQUA));
        lines.add(new Spoken("流通 M1 " + m1, "Public M1 " + m1, Tone.GRAY));
        lines.add(new Spoken("可用准备金（折钻） " + free, "Free reserves (diamonds) " + free, Tone.GRAY));
        lines.add(new Spoken("抵押可发 " + collateral, "Collateral room " + collateral, Tone.AQUA));
        lines.add(new Spoken("政策信用 " + credit + "  " + before.mode(), "Credit room " + credit + "  " + before.mode(), Tone.AQUA));
        lines.add(new Spoken("官方汇率（钻石/券） " + rate, "Diamonds per note " + rate, Tone.AQUA));
        for (var quote : after.sovereignQuotes()) {
            lines.add(new Spoken(quote.display(), quote.display(), Tone.GRAY));
        }
        lines.add(new Spoken("央行自有储蓄 " + treasury + " " + q.currency(), "Treasury " + treasury + " " + q.currency(), Tone.GRAY));
        if (q.target() != null) {
            String transfer = Money.stored(q.reserveBefore()) + " → " + Money.stored(q.reserveAfter()) + " " + q.currency();
            lines.add(new Spoken("实物准备金 " + transfer, "Reserves " + transfer, Tone.GRAY));
        }
        String en = switch (q.channel()) {
            case FISCAL_INFRA -> "New unbacked notes enter the treasury.";
            case TAX_SURPLUS_BURN -> "Only treasury notes are retired.";
            case OMO_BUYBACK -> "Treasury retirement only. No counterparty trade.";
            case FX_DEFEND_SELL -> "Whole-item reserve transfer. Note supply stays unchanged.";
        };
        lines.add(new Spoken(q.reason(), en, Tone.GRAY));
        return lines;
    }

    public static Spoken backedOverRoom(BankBooks books, String currency, BigInteger requested, BigInteger room) {
        String name = nameZh(books, currency);
        String ask = CompactFormat.format(requested);
        String left = CompactFormat.format(room == null ? BigInteger.ZERO : room);
        return line(Tone.RED,
                "按准备金发行" + name + " ×" + ask + " 超过了尚可发行的 ×" + left + "，这次已全部拒绝，不会只发行一部分。",
                "Reserve-backed " + shortEn(books, currency) + " ×" + ask + " is above the remaining room ×" + left
                        + ", so the whole issue was refused.");
    }

    public static Spoken credit(BankBooks books, String mode, String currency, BigInteger amount, String playerName) {
        String tail = playerName == null || playerName.isBlank() ? "" : " → " + playerName;
        String n = CompactFormat.format(amount);
        String zhName = nameZh(books, currency);
        String enName = shortEn(books, currency);
        return switch (mode) {
            case "unbacked" -> line(Tone.GREEN, "无准备金发行 " + zhName + " ×" + n + tail, "Issued " + enName + " ×" + n + " without reserves" + tail);
            case "backed" -> books.effectiveMode(books.currency(currency)) != IssuanceBackingMode.FULL_RESERVE
                    ? line(Tone.GREEN, "按政策发行 " + zhName + " ×" + n, "Issued " + enName + " ×" + n + " under current policy")
                    : line(Tone.GREEN, "按准备金发行 " + zhName + " ×" + n + tail, "Issued reserve-backed " + enName + " ×" + n + tail);
            case "retire" -> line(Tone.GREEN, "注销 " + zhName + " ×" + n + tail, "Retired " + enName + " ×" + n + tail);
            default -> line(Tone.GREEN, "已处理 " + zhName + " ×" + n + tail, "Updated " + enName + " ×" + n + tail);
        };
    }

    public static Spoken reserveSet(BankBooks books, String currency) {
        Supply supply = books.supply(currency);
        String rate = copperPerDiamond(books);
        return line(Tone.AQUA,
                nameZh(books, currency) + "发行准备金开局设为 " + CompactFormat.format(supply.anchor())
                        + " ｜发行准备金 " + CompactFormat.format(supply.reserve())
                        + " ｜储蓄保管 " + CompactFormat.format(supply.depositVault())
                        + " ｜锁定 " + CompactFormat.format(supply.locked())
                        + " ｜汇率 " + rate + " 铜/钻",
                nameEn(books, currency) + " opening issuance reserve is now " + CompactFormat.format(supply.anchor())
                        + " | Issuance reserves " + CompactFormat.format(supply.reserve())
                        + " | Deposit vault " + CompactFormat.format(supply.depositVault())
                        + " | Locked " + CompactFormat.format(supply.locked())
                        + " | Rate " + rate + " copper per diamond");
    }

    public static Spoken reserveRejected(String code) {
        return switch (code == null ? "" : code) {
            case "below_locked" -> line(Tone.RED, "准备金不能小于已经锁定的部分。", "Reserve can't be less than the locked amount.");
            case "negative" -> line(Tone.RED, "准备金不能是负数。", "Reserve can't be negative.");
            default -> line(Tone.RED, "没有这种货币。", "No such currency.");
        };
    }

    public static Spoken personalSet(String playerName, BankBooks books, String currency, BigInteger amount) {
        return line(Tone.AQUA,
                "已记下 " + playerName + " 的个人准备金：" + nameZh(books, currency) + " " + CompactFormat.format(amount) + "。这不是存款。",
                "Recorded " + playerName + "'s personal reserve: " + nameEn(books, currency) + " " + CompactFormat.format(amount) + ". This is not a deposit.");
    }

    public static Spoken personalGet(String playerName, BankBooks books, UUID player) {
        return line(Tone.AQUA,
                playerName + " 的个人准备金：" + personalZh(books, player) + "。这不是存款，也不是央行库存。",
                playerName + "'s personal reserves: " + personalEn(books, player) + ". Not a deposit, and not central stock.");
    }

    public static Spoken settlementAccounts(BankBooks books) {
        List<String> zh = new ArrayList<>();
        List<String> en = new ArrayList<>();
        for (String account : List.of("shop", "land")) {
            String zhLabel = "shop".equals(account) ? "商店经营账户" : "土地出让账户";
            String enLabel = "shop".equals(account) ? "Shop account" : "Land account";
            for (CurrencyDef currency : books.currencies()) {
                BigDecimal available = books.systemAvailableBalance(account, currency.id());
                zh.add(zhLabel + " " + nameZh(books, currency.id()) + "可用 " + available.toPlainString());
                en.add(enLabel + " " + nameEn(books, currency.id()) + " available " + available.toPlainString());
            }
        }
        return line(Tone.AQUA, String.join("；", zh) + "。两户独立记账，实物权益不是可花的央行券。",
                String.join("; ", en) + ". Independent accounts; commodity rights are not spendable central notes.");
    }

    public static List<Spoken> supply(BankBooks books) {
        List<Spoken> lines = new ArrayList<>();
        String fee = books.feeFraction().movePointRight(2).stripTrailingZeros().toPlainString();
        lines.add(line(Tone.AQUA,
                "状态 " + books.statusLabel() + "  费率 " + fee + "%  汇率 " + copperPerDiamond(books) + " 铜/钻",
                "Status " + books.statusLabelEn() + "  fee " + fee + "%  rate " + copperPerDiamond(books) + " copper per diamond"));
        for (CurrencyDef def : books.currencies()) {
            Supply supply = books.supply(def.id());
            BigDecimal rate = def.id().equals(books.numeraire()) ? null : books.unitsPer(def.id(), books.numeraire());
            String rateZh = rate == null ? "" : "  1" + nameZh(books, books.numeraire()) + "=" + CompactFormat.formatRate(rate) + nameZh(books, def.id());
            String rateEn = rate == null ? "" : "  1 " + books.numeraire() + " = " + CompactFormat.formatRate(rate) + " " + shortEn(books, def.id());
            String bookZh = def.kind() == dev.jdguo.bank.currency.CurrencyKind.COMMODITY
                    ? "  发行准备金 " + CompactFormat.format(supply.reserve())
                            + "  储蓄保管 " + CompactFormat.format(supply.depositVault())
                            + "  储蓄总池 " + CompactFormat.format(books.savingsPool(def.id()))
                    : "  M0 " + CompactFormat.formatAggregate(books.centralM0Exact())
                            + "  M1 " + CompactFormat.formatAggregate(books.centralM1Exact())
                            + "  M2 " + CompactFormat.formatAggregate(books.centralM2())
                            + "  储蓄总池 " + CompactFormat.format(books.savingsPool(def.id()))
                            + "  尚可发行 " + CompactFormat.format(books.issuableRoom(def));
            String bookEn = def.kind() == dev.jdguo.bank.currency.CurrencyKind.COMMODITY
                    ? "  issuance " + CompactFormat.format(supply.reserve())
                            + "  vault " + CompactFormat.format(supply.depositVault())
                            + "  savings pool " + CompactFormat.format(books.savingsPool(def.id()))
                    : "  M0 " + CompactFormat.formatAggregate(books.centralM0Exact())
                            + "  M1 " + CompactFormat.formatAggregate(books.centralM1Exact())
                            + "  M2 " + CompactFormat.formatAggregate(books.centralM2())
                            + "  savings pool " + CompactFormat.format(books.savingsPool(def.id()))
                            + "  issuable " + CompactFormat.format(books.issuableRoom(def));
            lines.add(line(Tone.GRAY,
                    nameZh(books, def.id())
                            + bookZh
                            + "  锁定 " + CompactFormat.format(supply.locked())
                            + "  覆盖 " + CompactFormat.formatRatio(books.tightness(def.id()))
                            + rateZh,
                    nameEn(books, def.id())
                            + bookEn
                            + "  locked " + CompactFormat.format(supply.locked())
                            + "  cover " + CompactFormat.formatRatio(books.tightness(def.id()))
                            + rateEn));
        }
        return lines;
    }

    public static Spoken noOutletsYet() {
        return line(Tone.GRAY, "还没有网点。管理员看着方块执行 /bank outlet set <name>", "No outlets yet. An operator should look at a block and run /bank outlet set <name>");
    }

    public static Spoken notInRange() {
        return line(Tone.GRAY, "你不在网点范围内。/bank outlets 可以看坐标", "You aren't within an outlet. /bank outlets lists the coordinates");
    }

    public static Spoken noOutlets() {
        return line(Tone.GRAY, "还没有网点", "No outlets yet");
    }

    public static Spoken outletLine(String name, String world, int x, int y, int z, double radius) {
        return line(Tone.AQUA,
                name + "  " + world + "  " + x + " " + y + " " + z + "  半径 " + radius,
                name + "  " + world + "  " + x + " " + y + " " + z + "  radius " + radius);
    }

    public static Spoken badOutletName() {
        return line(Tone.RED, "网点名字支持 1 到 32 个中文、字母、数字、空格、下划线或连字符。", "Outlet names allow 1-32 Unicode letters, digits, spaces, underscores or hyphens.");
    }

    public static Spoken noSuchOutlet() {
        return line(Tone.RED, "没有这个网点", "No outlet with that name");
    }

    public static Spoken outletExists() {
        return line(Tone.RED, "已经有这个名字。移动请用 /bank outlet move", "That name is already used. Move it with /bank outlet move");
    }

    public static Spoken outletSet(String name, int x, int y, int z) {
        return line(Tone.GREEN,
                "网点 " + name + " → " + x + " " + y + " " + z + "。那里立着写有名字的柜台，右键方块或柜台即可办理",
                "Outlet " + name + " -> " + x + " " + y + " " + z + ". A named counter stands there. Right-click the block or the counter to open it.");
    }

    public static Spoken outletRemoved(String name) {
        return line(Tone.GREEN, "已移除网点 " + name, "Removed outlet " + name);
    }

    public static Spoken dimensionUnloaded() {
        return line(Tone.RED, "网点所在维度没加载", "That outlet's dimension isn't loaded");
    }

    public static Spoken teleported(String name) {
        return line(Tone.GREEN, "已传送到 " + name, "Teleported to " + name);
    }

    public static Spoken radiusSet(String name, double blocks) {
        return line(Tone.GREEN, name + " 的交互半径改为 " + blocks, name + " radius is now " + blocks);
    }

    public static Spoken liftSet(String name, double blocks) {
        return line(Tone.GREEN, name + " 的全息高度改为 " + blocks + " 格", name + " hologram height is now " + blocks + " blocks");
    }

    public static Spoken hologramSet(String name, boolean on) {
        return line(Tone.GREEN, name + (on ? " 显示全息" : " 关闭全息"), name + (on ? " hologram on" : " hologram off"));
    }

    public static Spoken nameOnePlayer() {
        return line(Tone.RED, "请指定一名玩家", "Name one player");
    }

    public static Spoken playerOffline() {
        return line(Tone.RED, "玩家不在线，汇票发不出去", "That player is offline, so the bill can't be given");
    }

    public static Spoken amountProblem(String detail) {
        if (detail != null && detail.startsWith("Unknown suffix:")) {
            String suffix = detail.substring("Unknown suffix:".length()).trim();
            return line(Tone.RED, "不认识这个后缀：" + suffix, "Unknown suffix: " + suffix);
        }
        if ("Empty amount".equals(detail)) {
            return line(Tone.RED, "金额是空的。", "The amount is empty.");
        }
        return line(Tone.RED, "金额必须是正数。", "Amount must be positive.");
    }

    public static Spoken alphaNotNumber() {
        return line(Tone.RED, "alpha 不是数字", "alpha isn't a number");
    }

    public static Spoken alphaRange() {
        return line(Tone.RED, "alpha 请设在 0 到 100000‰", "alpha must be from 0 to 100000 permille");
    }

    public static Spoken alphaSet(String currency, String value) {
        return line(Tone.GREEN, currency + " 的 α 设为 " + value + "‰", currency + " alpha is now " + value + " permille");
    }

    public static Spoken clampCleared(boolean min) {
        return line(Tone.GREEN, (min ? "汇率下限" : "汇率上限") + "已取消", (min ? "Lower" : "Upper") + " rate limit cleared");
    }

    public static Spoken clampNotNumber() {
        return line(Tone.RED, "不是数字。取消限制请写 off", "Not a number. Write off to clear the limit.");
    }

    public static Spoken clampPositive() {
        return line(Tone.RED, "汇率界限必须为正，或写 off", "The rate limit must be positive, or off");
    }

    public static Spoken clampSet(boolean min, String value) {
        return line(Tone.GREEN, (min ? "汇率下限 " : "汇率上限 ") + value, (min ? "Lower rate limit " : "Upper rate limit ") + value);
    }

    public static Spoken missingConfig() {
        return line(Tone.RED, "没有 config/bank.json", "config/bank.json is missing");
    }

    public static Spoken reloaded() {
        return line(Tone.GREEN, "已重读手续费、alpha、汇率界限和新增货币。旧账户没有被清掉", "Reloaded fees, alpha, rate limits, and any new currencies. Existing accounts were kept.");
    }

    public static Spoken configUnreadable(String detail) {
        return line(Tone.RED, "配置读不了: " + detail, "Couldn't read the config: " + detail);
    }

    public static Spoken displayUpdated() {
        return line(Tone.GREEN, "个人显示已更新", "Personal display updated");
    }

    public static Spoken globalToggle(String which, boolean on) {
        return line(Tone.GREEN, which + (on ? " 已打开" : " 已关闭"), which + (on ? " on" : " off"));
    }

    public static Spoken freeze(boolean on) {
        return line(on ? Tone.RED : Tone.GREEN, on ? "已暂停央行券兑付" : "央行券兑付已恢复", on ? "Bank-note redemption is suspended" : "Bank-note redemption has resumed");
    }

    public static Spoken feeSet(double percent) {
        return line(Tone.GREEN, "手续费已设为 " + percent + "%", "Fee is now " + percent + "%");
    }

    public static Spoken interestSet(double percent) {
        return line(Tone.GREEN, "央行券年利率已设为 " + percent + "%", "Central bank-note rate is now " + percent + "% a year");
    }

    public static Spoken personalInterestSet(double percent) {
        return line(Tone.GREEN, "个人币年利率已设为 " + percent + "%", "Personal-note rate is now " + percent + "% a year");
    }

    public static Spoken personalInterestPaid(BankBooks books, java.util.UUID player, String name, java.math.BigInteger amount) {
        String n = CompactFormat.format(amount);
        return line(Tone.GREEN,
                "存款利息 个人币「" + name + "」×" + n + balancesZh(books, player),
                "Savings interest personal note " + name + " ×" + n + balancesEn(books, player));
    }

    public static Spoken interestPaid(BankBooks books, java.util.UUID player, java.math.BigInteger amount) {
        String n = CompactFormat.format(amount);
        return line(Tone.GREEN,
                "存款利息 央行券 ×" + n + balancesZh(books, player),
                "Savings interest bank note ×" + n + balancesEn(books, player));
    }

    public static Spoken imported(int count) {
        return line(Tone.GREEN, "已导入 " + count + " 条记分板余额（每人每种货币只导入一次）", "Imported " + count + " scoreboard balances (once per player per currency)");
    }

    /** English command with a trailing space, ready for the player to type the name. */
    public static String noteCreateCommand(String regime) {
        String kind = switch (regime == null ? "" : regime) {
            case "peg" -> "peg";
            case "hard" -> "hard";
            default -> "float";
        };
        return "/bank note create " + kind + " ";
    }

    /** Told when the server is asked to open name entry after a regime has been chosen. */
    public static Spoken noteNameAfterRegime(String regime) {
        String chosen = switch (regime == null ? "" : regime) {
            case "peg" -> "联系汇率制";
            case "hard" -> "固定汇率制";
            case "float" -> "浮动汇率制";
            default -> "汇率制度";
        };
        return line(Tone.AQUA,
                "已选定" + chosen + "。请接着输入个人币的名称，最多三个汉字或英文字母。",
                "Type the personal-note name after the regime. At most three Chinese characters or English letters.");
    }

    public static Spoken noteCreateFill(String regime) {
        String command = noteCreateCommand(regime);
        return line(Tone.AQUA,
                "点击这条消息，聊天框会填入 " + command + "。补上名字后回车。名字最多三个汉字或英文字母。",
                "Click this message to fill the chat with " + command + ". Type the name and press Enter. At most three Chinese characters or English letters.");
    }

    public static Spoken noteNamed(PersonalNote note) {
        String par = CompactFormat.format(note.par()) + " " + anchorZh(note.reserveCurrency());
        String parEn = CompactFormat.format(note.par()) + " " + anchorEn(note.reserveCurrency());
        String zh = switch (note.regime()) {
            case PEG -> "个人币「" + note.name() + "」已记名，钉住每张 " + par + "。买卖不改这个官价。";
            case HARD -> "个人币「" + note.name() + "」已记名，每张定额兑 " + par + "。发行要锁足这笔准备金。";
            case FLOAT -> "个人币「" + note.name() + "」已记名，开价每张 " + par + "。个人准备金够了才能发行。";
        };
        String en = switch (note.regime()) {
            case PEG -> "Personal note \"" + note.name() + "\" is pegged at " + parEn + " each. Trades do not move that rate.";
            case HARD -> "Personal note \"" + note.name() + "\" converts at " + parEn + " each. Issuance locks that reserve in full.";
            case FLOAT -> "Personal note \"" + note.name() + "\" is registered at " + parEn + " each. You can issue once your personal reserve covers it.";
        };
        return line(Tone.AQUA, zh, en);
    }

    public static Spoken noteUnbacked(BankBooks books, PersonalNote note, BigInteger amount) {
        return line(Tone.RED,
                "虚发「" + note.name() + "」×" + CompactFormat.format(amount)
                        + "。没有锁定准备金。流通 M1 " + CompactFormat.formatAggregate(note.circulation()) + "。",
                "Issued \"" + note.name() + "\" ×" + CompactFormat.format(amount)
                        + " with no reserve. M1 " + CompactFormat.formatAggregate(note.circulation()) + ".");
    }

    public static Spoken noteIssued(BankBooks books, PersonalNote note, BigInteger amount) {
        String backing = anchorZh(note.reserveCurrency());
        String backingEn = anchorEn(note.reserveCurrency());
        return line(Tone.GREEN,
                "已发行「" + note.name() + "」×" + CompactFormat.format(amount)
                        + "。流通 M1 " + CompactFormat.formatAggregate(note.circulation())
                        + "，锁定" + backing + " " + CompactFormat.format(note.locked()) + "。",
                "Issued \"" + note.name() + "\" ×" + CompactFormat.format(amount)
                        + ". M1 " + CompactFormat.formatAggregate(note.circulation())
                        + ", " + backingEn + " locked " + CompactFormat.format(note.locked()) + ".");
    }

    public static Spoken centralReserve(BankBooks books, java.util.UUID issuer) {
        PersonalNote note = books.personalNote(issuer);
        String name = note == null ? "" : "「" + note.name() + "」";
        BigInteger held = books.centralReserve(issuer);
        BigInteger need = books.requiredCentralReserve(note);
        return line(Tone.AQUA,
                "央行准备金账户" + name + "：央行券 ×" + CompactFormat.format(held)
                        + "，应存 ×" + CompactFormat.format(need) + "。这不是存款，也不计息。",
                "Central-bank reserve" + (note == null ? "" : " for \"" + note.name() + "\"")
                        + ": bank note ×" + CompactFormat.format(held)
                        + ", required ×" + CompactFormat.format(need) + ". Not a deposit, and it earns no interest.");
    }

    public static Spoken personalReserveMoved(BankBooks books, String currency, boolean deposit, BigInteger amount) {
        String name = nameZh(books, currency);
        String n = CompactFormat.format(amount);
        return deposit
                ? line(Tone.GREEN, "已从储蓄存入个人准备金 " + name + " ×" + n + "。按准备金发行用这笔。",
                        "Moved " + name + " ×" + n + " from savings into the personal issuance reserve.")
                : line(Tone.GREEN, "已从个人准备金取出 " + name + " ×" + n + "，回到储蓄。",
                        "Moved " + name + " ×" + n + " from the personal issuance reserve back to savings.");
    }

    public static Spoken personalReserveShort(BankBooks books, String currency) {
        String name = nameZh(books, currency);
        return line(Tone.RED, "个人准备金里的" + name + "不够取出，已经锁定的部分不能动。这次已全部拒绝。",
                "The free personal reserve of " + name + " is short. Locked collateral stays put.");
    }

    public static Spoken centralReserveMoved(boolean deposit, BigInteger amount) {
        String n = CompactFormat.format(amount);
        return deposit
                ? line(Tone.GREEN, "已存入央行准备金账户 央行券 ×" + n + "。", "Posted bank note ×" + n + " to the central-bank reserve account.")
                : line(Tone.GREEN, "已从央行准备金账户取出 央行券 ×" + n + "。", "Withdrew bank note ×" + n + " from the central-bank reserve account.");
    }

    public static Spoken centralRatioSet(String regime, double percent) {
        String zh = switch (regime) {
            case "peg" -> "联系汇率";
            case "hard" -> "硬兑换";
            default -> "浮动";
        };
        return line(Tone.GREEN, zh + "的央行准备金比例已设为 " + percent + "%。",
                regime + " central-bank reserve ratio is now " + percent + "%.");
    }

    public static Spoken noteBankruptAsk() {
        return line(Tone.RED,
                "尚未破产。请再点右上角「确认宣告破产」。点左上角「返回」则什么都不会改变。",
                "Not bankrupt yet. Click Confirm bankruptcy at the top right. Back at the top left changes nothing.");
    }

    public static Spoken noteBankruptCancelled() {
        return line(Tone.GREEN, "已取消宣告破产，账目没有变化。", "Bankruptcy was cancelled. Nothing changed.");
    }

    public static Spoken noteBankrupt(BankBooks books, PersonalNote note) {
        return noteBankrupt(note, books.issuerDebt(note.issuer(), note.reserveCurrency()));
    }

    public static Spoken noteBankrupt(PersonalNote note, BigInteger debt) {
        String unit = anchorZh(note.reserveCurrency());
        String unitEn = anchorEn(note.reserveCurrency());
        BigInteger owed = debt == null ? BigInteger.ZERO : debt;
        return line(Tone.RED,
                "「" + note.name() + "」宣告破产。央行收走抵押" + unit + " ×" + CompactFormat.format(note.released())
                        + "，余下欠款" + unit + " ×" + CompactFormat.format(owed)
                        + "。持有和纸券还在账上，但不能再交易、通兑或发行。",
                "\"" + note.name() + "\" is bankrupt. The central bank took collateral " + unitEn + " ×"
                        + CompactFormat.format(note.released()) + ". Remaining debt " + unitEn + " ×"
                        + CompactFormat.format(owed)
                        + ". Holdings and paper stay on the books as void records.");
    }

    public static Spoken noteRate(BankBooks books, PersonalNote note) {
        if (note.bankrupt()) {
            return line(Tone.RED,
                    "「" + note.name() + "」已经破产，不再报价。账上的持有已作废。",
                    "\"" + note.name() + "\" is bankrupt and has no quote. Holdings on the books are void.");
        }
        BigDecimal diamonds = books.personalDiamondPrice(note);
        BigInteger issuable = note.par().signum() <= 0
                ? BigInteger.ZERO
                : books.personalReserve(note.issuer(), note.reserveCurrency()).subtract(note.locked()).max(BigInteger.ZERO)
                        .divide(note.par());
        String price = CompactFormat.formatPersonalQuote(diamonds);
        String kind = switch (note.regime()) {
            case PEG -> "钉住价 ";
            case HARD -> "面额 ";
            case FLOAT -> "现价 ";
        };
        String kindEn = switch (note.regime()) {
            case PEG -> "pegged at ";
            case HARD -> "face value ";
            case FLOAT -> "";
        };
        return line(Tone.AQUA,
                "「" + note.name() + "」" + kind + price + " 钻（约 " + price + " 央行券）。M1 "
                        + CompactFormat.formatAggregate(books.personalM1(note)) + "，纸币 "
                        + CompactFormat.formatAggregate(books.personalM0(note)) + "，尚可发行 "
                        + CompactFormat.format(issuable) + "。",
                "\"" + note.name() + "\" is " + kindEn + price + " diamond each (about " + price
                        + " central bank notes). M1 " + CompactFormat.formatAggregate(books.personalM1(note))
                        + ", paper " + CompactFormat.formatAggregate(books.personalM0(note))
                        + ", still issuable " + CompactFormat.format(issuable) + ".");
    }

    public static Spoken noteTrade(boolean buy, String name, BigInteger amount, BigInteger central, BigInteger copper, BankBooks books, UUID player) {
        return noteTrade(buy, name, amount, Money.of(central), copper, books, player);
    }

    public static Spoken noteTrade(boolean buy, String name, BigInteger amount, BigDecimal central, BigInteger copper, BankBooks books, UUID player) {
        String zhVerb = buy ? "买入" : "卖出";
        String enVerb = buy ? "Bought" : "Sold";
        String pay = "支付央行券 ×" + Money.display(central);
        String payEn = "paid central notes ×" + Money.display(central);
        if (!buy) {
            pay = "收到央行券 ×" + Money.display(central);
            payEn = "received central notes ×" + Money.display(central);
        }
        return line(buy ? Tone.GREEN : Tone.DARK_RED,
                zhVerb + "「" + name + "」×" + CompactFormat.format(amount) + "，" + pay + changeZh(copper) + balancesZh(books, player),
                enVerb + " \"" + name + "\" ×" + CompactFormat.format(amount) + ", " + payEn + changeEn(copper) + balancesEn(books, player));
    }

    public static Spoken noteSwap(SwapTrade trade, BankBooks books, UUID player) {
        String extra = "";
        String extraEn = "";
        if (trade.centralExact().signum() > 0) {
            extra += "，支付央行券 ×" + Money.display(trade.centralExact());
            extraEn += ", paid bank notes ×" + Money.display(trade.centralExact());
        }
        if (trade.copper().signum() > 0) {
            extra += "，支付铜锭 ×" + CompactFormat.format(trade.copper());
            extraEn += ", paid copper ×" + CompactFormat.format(trade.copper());
        }
        return line(Tone.GREEN,
                "互换「" + trade.paid().name() + "」×" + CompactFormat.format(trade.paidNotes())
                        + " 换成「" + trade.received().name() + "」×" + CompactFormat.format(trade.receivedNotes())
                        + extra + balancesZh(books, player),
                "Swapped \"" + trade.paid().name() + "\" ×" + CompactFormat.format(trade.paidNotes())
                        + " for \"" + trade.received().name() + "\" ×" + CompactFormat.format(trade.receivedNotes())
                        + extraEn + balancesEn(books, player));
    }

    public static Spoken noteRedeem(Redemption redemption, BankBooks books, UUID player) {
        String got = redeemGotZh(redemption);
        String gotEn = redeemGotEn(redemption);
        String head = redemption.discounted()
                ? "准备金不够，按库存通兑"
                : "capped".equals(redemption.code())
                ? "按原价通兑，准备金只够这些"
                : switch (redemption.note().regime()) {
                    case PEG -> "按钉住价通兑";
                    case HARD -> "按面额通兑";
                    case FLOAT -> "通兑";
                };
        String headEn = redemption.discounted()
                ? "Reserve was short, so redemption paid what was posted"
                : "capped".equals(redemption.code())
                ? "Redeemed at the official rate, only as far as reserves covered"
                : switch (redemption.note().regime()) {
                    case PEG -> "Redeemed at the peg";
                    case HARD -> "Redeemed at face value";
                    case FLOAT -> "Redeemed";
                };
        return line(redemption.discounted() ? Tone.GOLD : Tone.AQUA,
                head + "「" + redemption.note().name() + "」×" + CompactFormat.format(redemption.retired())
                        + "，得到" + got + balancesZh(books, player),
                headEn + " \"" + redemption.note().name() + "\" ×" + CompactFormat.format(redemption.retired())
                        + ", received " + gotEn + balancesEn(books, player));
    }

    private static String redeemGotZh(Redemption redemption) {
        List<String> parts = new ArrayList<>();
        if (redemption.diamonds().signum() > 0) {
            parts.add("钻石 ×" + CompactFormat.format(redemption.diamonds()));
        }
        if (redemption.copper().signum() > 0) {
            parts.add("铜锭 ×" + CompactFormat.format(redemption.copper()));
        }
        if (redemption.central().signum() > 0) {
            parts.add("央行券 ×" + CompactFormat.format(redemption.central()));
        }
        return parts.isEmpty() ? "0" : String.join("，", parts);
    }

    private static String redeemGotEn(Redemption redemption) {
        List<String> parts = new ArrayList<>();
        if (redemption.diamonds().signum() > 0) {
            parts.add("diamond ×" + CompactFormat.format(redemption.diamonds()));
        }
        if (redemption.copper().signum() > 0) {
            parts.add("copper ×" + CompactFormat.format(redemption.copper()));
        }
        if (redemption.central().signum() > 0) {
            parts.add("bank note ×" + CompactFormat.format(redemption.central()));
        }
        return parts.isEmpty() ? "0" : String.join(", ", parts);
    }

    public static Spoken noteSwitchUsage() {
        return line(Tone.RED,
                "用法是 note-switch float、peg 或 hard，后面可加 diamond、copper 或 note。",
                "Use note-switch float, peg, or hard, then diamond, copper, or note.");
    }

    public static Spoken regimeSwitch(RegimePreview preview) {
        String en = preview.applied()
                ? "The personal note now uses " + preview.regime() + " against " + preview.anchor()
                + ". Locked collateral stays, and no new notes were issued."
                : "The regime switch was refused.";
        return line(preview.applied() ? Tone.GREEN : Tone.RED, preview.reason(), en);
    }

    public static Spoken noteRedemptionPaused(PersonalNote note) {
        String name = note == null ? "这张个人币" : "「" + note.name() + "」";
        return line(Tone.RED, name + "已暂停兑付。", "Redemption of this personal note is paused.");
    }

    public static Spoken noteRedemptionResumed(PersonalNote note) {
        String name = note == null ? "这张个人币" : "「" + note.name() + "」";
        return line(Tone.GREEN, name + "已恢复兑付。", "Redemption of this personal note is open again.");
    }

    public static Spoken noteRetired(PersonalNote note, BigInteger amount) {
        return line(Tone.GREEN,
                "已注销「" + note.name() + "」×" + CompactFormat.format(amount)
                        + "。流通 M1 " + CompactFormat.formatAggregate(note.circulation()) + "。只减少了你自己的持有。",
                "Retired \"" + note.name() + "\" ×" + CompactFormat.format(amount)
                        + ". M1 " + CompactFormat.formatAggregate(note.circulation()) + ". Only your own holding was reduced.");
    }

    public static Spoken redeemRefusal(Redemption redemption) {
        if (redemption != null && "paused".equals(redemption.code())) {
            return noteRedemptionPaused(redemption.note());
        }
        return noteRejected(redemption == null ? "" : redemption.code());
    }

    public static Spoken personalMarketDone(String message) {
        return line(Tone.GREEN, message, message);
    }

    public static Spoken noteRejected(String code) {
        return switch (code == null ? "" : code) {
            case "name" -> line(Tone.RED, "名字最多三个汉字或英文字母。", "The name can be at most three Chinese characters or English letters.");
            case "taken" -> line(Tone.RED, "这个名字已经有人用了。", "That name is already taken.");
            case "reserved_name" -> line(Tone.RED, "不能使用系统货币的名称。", "System currency names are reserved.");
            case "exists" -> line(Tone.RED, "你已经有一张个人币了。", "You already have a personal note.");
            case "reserve" -> line(Tone.RED, "个人准备金不够，还不能发行。", "Your personal reserve is not enough to issue that.");
            case "central_reserve" -> line(Tone.RED, "央行准备金账户不足，新发行暂停。通兑仍按已锁定的准备金办理。", "The central-bank reserve account is short, so new issuance is paused. Redemption still pays from locked reserves.");
            case "funds" -> line(Tone.RED, "你的账户余额不足。", "Your balance isn't enough.");
            case "empty" -> line(Tone.RED, "对方没有这么多券可成交。", "The other side doesn't have that many notes.");
            case "transfer_player" -> line(Tone.RED, "没有找到这个在线玩家。", "That player is not online.");
            case "market_external" -> line(Tone.RED, "请用 /market note 挂单或买入，通兑仍可在银行办理。", "Use /market note to list or buy. Redemption remains available at the bank.");
            case "offer_empty" -> line(Tone.RED, "没有足够数量的单笔挂单。", "No single listing has enough notes.");
            case "offer_minimum" -> line(Tone.RED, "订单低于最小结算金额 0.0001 央行券，请提高数量。", "Total is below 0.0001 bank notes. Increase the quantity.");
            case "unlisted_funds" -> line(Tone.RED, "未挂单的持有量不足，请先减少挂单。", "Your unlisted holdings are insufficient. Reduce your listing first.");
            case "self" -> line(Tone.RED, "不能和自己买卖自己的券。", "You can't trade your own note with yourself.");
            case "pair" -> line(Tone.RED, "不能用同一张个人币互换。", "Pick two different personal notes.");
            case "quote" -> line(Tone.RED, "这个数量换不成整张，换一个数量。", "That amount doesn't buy a whole note. Try another amount.");
            case "payout" -> line(Tone.RED, "这种券不能兑成那种货币。", "That note cannot be redeemed into that currency.");
            case "initial_physical_reserve" -> line(Tone.RED, "新建个人币须先选择钻石或铜作为实物抵押；创建后可切换到无循环的其他准备金。", "New personal currencies must initially use diamond or copper collateral; a valid acyclic anchor can be selected later.");
            case "delivery_pending" -> line(Tone.RED, "这张货币还有待完成的交易，请先等待结算或恢复完成。", "This currency has a pending delivery; finish or recover it first.");
            case "anchor" -> line(Tone.RED, "这种汇率不能用这种货币。", "That regime cannot use that currency.");
            case "paused" -> line(Tone.RED, "这张个人币已暂停兑付。", "Redemption of this personal note is paused.");
            case "suspended" -> line(Tone.RED, "准备金不够按原价兑付，通兑暂停。", "Reserves cannot honor the official rate, so redemption is suspended.");
            case "bankrupt" -> line(Tone.RED, "这张个人币已经破产，不能再交易或兑付。", "This personal note is bankrupt and cannot be traded or redeemed.");
            case "closed" -> line(Tone.RED, "这张个人币已经破产过了。", "This personal note is already bankrupt.");
            case "none" -> line(Tone.RED, "没有这张个人币。", "No personal note by that name.");
            case "market" -> line(Tone.RED, "央行券现在报不出价。", "The central note has no quote right now.");
            case "par" -> line(Tone.RED, "金额无效。", "That amount isn't valid.");
            case "coverage" -> line(Tone.RED, "覆盖倍数要大于 0，并且不超过 100。", "Coverage must be above 0 and at most 100.");
            default -> line(Tone.RED, "办不到。", "That didn't work.");
        };
    }

    public static Spoken debtSeized(String takenZh, String takenEn, String leftZh, String leftEn) {
        return line(Tone.GOLD,
                "破产清偿：扣下" + takenZh + "。尚欠" + leftZh + "。",
                "Bankruptcy levy: took " + takenEn + ". Still owed " + leftEn + ".");
    }

    public static Spoken noteCoverage(BigDecimal coverage) {
        return line(Tone.AQUA,
                "个人币发行覆盖设为 " + coverage.stripTrailingZeros().toPlainString() + " 倍准备金。",
                "Personal note issue coverage is now " + coverage.stripTrailingZeros().toPlainString() + " times reserves.");
    }

    public static Spoken joinHint() {
        return line(Tone.AQUA, "找到网点，右键柜台。站在附近也可以 /bank", "Find an outlet and right-click the counter. You can also use /bank while standing nearby.");
    }

    public static String copperPerDiamond(BankBooks books) {
        if (books.currency("copper") == null || books.currency("diamond") == null) {
            return "—";
        }
        BigDecimal rate = books.unitsPer("copper", "diamond");
        if (rate == null) {
            return "—";
        }
        return Money.stored(rate);
    }

    private static Spoken line(Tone tone, String zhBody, String enBody) {
        return new Spoken("[银行] " + zhBody, "[Bank] " + enBody, tone);
    }

    private static String balancesZh(BankBooks books, UUID player) {
        return " ｜余额：" + stockZh(books, player);
    }

    private static String balancesEn(BankBooks books, UUID player) {
        return " | Balance: " + stockEn(books, player);
    }

    private static String stockZh(BankBooks books, UUID player) {
        return figuresZh(books, id -> books.balance(player, id));
    }

    private static String stockEn(BankBooks books, UUID player) {
        return figuresEn(books, id -> books.balance(player, id));
    }

    private static String personalZh(BankBooks books, UUID player) {
        return figuresZh(books, id -> books.personalReserve(player, id));
    }

    private static String personalEn(BankBooks books, UUID player) {
        return figuresEn(books, id -> books.personalReserve(player, id));
    }

    private static String holdingsZh(BankBooks books, java.util.function.Function<String, BigInteger> amount) {
        List<String> parts = new ArrayList<>();
        for (CurrencyDef def : books.currencies()) {
            parts.add(def.name() + " ×" + CompactFormat.format(amount.apply(def.id())));
        }
        return String.join("，", parts);
    }

    private static String holdingsEn(BankBooks books, java.util.function.Function<String, BigInteger> amount) {
        List<String> parts = new ArrayList<>();
        for (CurrencyDef def : books.currencies()) {
            parts.add(nameEn(books, def.id()) + " ×" + CompactFormat.format(amount.apply(def.id())));
        }
        return String.join(", ", parts);
    }

    private static String figuresZh(BankBooks books, java.util.function.Function<String, BigInteger> amount) {
        List<String> parts = new ArrayList<>();
        if (books.currency("copper") != null) {
            parts.add("铜 " + CompactFormat.format(amount.apply("copper")));
        }
        if (books.currency("diamond") != null) {
            parts.add("钻 " + CompactFormat.format(amount.apply("diamond")));
        }
        if (books.currency("note") != null) {
            parts.add("央行券 " + CompactFormat.format(amount.apply("note")));
        }
        return String.join("，", parts);
    }

    private static String figuresEn(BankBooks books, java.util.function.Function<String, BigInteger> amount) {
        List<String> parts = new ArrayList<>();
        if (books.currency("copper") != null) {
            parts.add("Cu " + CompactFormat.format(amount.apply("copper")));
        }
        if (books.currency("diamond") != null) {
            parts.add("Dia " + CompactFormat.format(amount.apply("diamond")));
        }
        if (books.currency("note") != null) {
            parts.add("bank note " + CompactFormat.format(amount.apply("note")));
        }
        return String.join(", ", parts);
    }

    private static String changeZh(BigInteger copper) {
        if (copper == null || copper.signum() <= 0) {
            return "";
        }
        return "，找零铜锭 ×" + CompactFormat.format(copper);
    }

    private static String changeEn(BigInteger copper) {
        if (copper == null || copper.signum() <= 0) {
            return "";
        }
        return ", change copper ×" + CompactFormat.format(copper);
    }

    private static String depositNameZh(BankBooks books, String id) {
        return switch (id) {
            case "copper" -> "铜锭";
            case "diamond" -> "钻石";
            default -> nameZh(books, id);
        };
    }

    private static String withdrawNameZh(BankBooks books, String id) {
        return switch (id) {
            case "copper" -> "铜";
            case "diamond" -> "钻";
            default -> nameZh(books, id);
        };
    }

    private static String nameZh(BankBooks books, String id) {
        CurrencyDef def = books.currency(id);
        if (def == null || def.name() == null || def.name().isBlank()) {
            return id;
        }
        return def.name();
    }

    private static String nameEn(BankBooks books, String id) {
        CurrencyDef def = books.currency(id);
        if (def == null || def.nameEn() == null || def.nameEn().isBlank()) {
            return id;
        }
        return def.nameEn();
    }

    private static String anchorZh(String anchor) {
        return switch (anchor) {
            case "copper" -> "铜";
            case "note" -> "央行券";
            default -> "钻";
        };
    }

    private static String anchorEn(String anchor) {
        return switch (anchor) {
            case "copper" -> "copper";
            case "note" -> "bank note";
            default -> "diamond";
        };
    }

    private static String shortEn(BankBooks books, String id) {
        return switch (id) {
            case "copper" -> "copper";
            case "diamond" -> "diamond";
            case "note" -> "bank note";
            default -> nameEn(books, id);
        };
    }
}
