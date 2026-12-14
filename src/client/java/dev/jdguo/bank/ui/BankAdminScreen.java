package dev.jdguo.bank.ui;

import com.google.gson.JsonObject;
import dev.jdguo.bank.ledger.CentralChannel;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.tooltip.Tooltip;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.text.Text;
import java.util.ArrayList;
import java.util.List;

/** Grouped operator workflow. No operation is hidden behind +/- controls. */
public final class BankAdminScreen extends Screen {
    private JsonObject data;
    private String selected = "note";
    private int page;
    private int scroll;
    private String typed = "1";
    private TextFieldWidget field;
    private String pending;
    private String renameDraft;
    private ButtonWidget confirmation;
    private boolean closing;
    private boolean recallFunding;
    private final List<String> lines = new ArrayList<>();
    private int textTop;
    private CentralChannel channel = CentralChannel.FISCAL_INFRA;
    private String reserveCurrency = "diamond";
    private int inputY = 86;
    private String inputLabel;
    private String receipt = "";

    public BankAdminScreen(JsonObject data) {
        super(Text.literal(BankChrome.MANAGEMENT));
        this.data = data == null ? new JsonObject() : data;
        // A command preview can be opened in the graphical menu without requoting.
        JsonObject q = this.data.getAsJsonObject("centralAdjustmentPreview");
        if (q != null && q.has("channel") && q.get("allowed").getAsBoolean()) {
            channel = CentralChannel.valueOf(value(q, "channel"));
            if (channel == CentralChannel.FX_DEFEND_SELL) reserveCurrency = value(q, "currency");
            typed = value(q, q.has("target") ? "target" : "amount");
            page = 1;
        }
    }
    void show(JsonObject next) {
        remember();
        data = next == null ? new JsonObject() : next;
        String result = BankSnapshot.text(data, "uiReceipt");
        if (result != null) receipt = result;
        clearAndInit();
    }
    private String centralName() {
        String name = BankSnapshot.text(data, "centralCurrencyName");
        return name == null || name.isBlank() ? "央行券" : name;
    }
    private String name() { return "note".equals(selected) ? centralName() : "copper".equals(selected) ? "铜锭" : "钻石"; }
    private int left() { return Math.max(10, (width - bodyWidth()) / 2); }
    private int bodyWidth() { return Math.min(page == 0 || page == 11 ? 720 : 420, width - 20); }
    private void button(String label, int x, int y, int w, Runnable action) {
        String shown = BankDashboard.shorten(label, w - 8, textRenderer::getWidth);
        var builder = ButtonWidget.builder(Text.literal(shown), b -> action.run()).dimensions(x, y, w, 20);
        if (!shown.equals(label)) builder.tooltip(Tooltip.of(Text.literal(label)));
        ButtonWidget button = addDrawableChild(builder.build());
        if (label.startsWith("确认")) confirmation = button;
    }
    private void switchPage(int next) {
        int previous = page;
        remember(); page = next; scroll = 0; pending = null; recallFunding = false; receipt = "";
        data.remove("fundingPreview");
        data.remove("centralAdjustmentPreview");
        BankUiClient.send("admin-policy-cancel");
        BankUiClient.send("admin-adjust-cancel");
        BankUiClient.send("admin-funding-cancel");
        if (previous == 11 && next != 11) {
            data.remove("adminActivity");
            BankUiClient.send("admin-activity-close");
        }
        if (next == 11) BankUiClient.send("admin-activity 0");
        if (next == 10) BankUiClient.send("admin-toll-open");
        else if (previous == 10) {
            data.remove("tollBalance"); data.remove("tollPayments"); data.remove("tollSweepExpected");
            BankUiClient.send("admin-toll-close");
        }
        clearAndInit();
    }
    @Override protected void init() {
        field = null; confirmation = null; lines.clear(); inputY = 86; inputLabel = null;
        int x = left(), w = bodyWidth();
        if (width < 250 || height < 230) {
            textTop = 42;
            lines.add("窗口过小，请降低 GUI 缩放或放大游戏窗口后管理央行。");
            button("关闭", x, height - 28, w, this::close);
            return;
        }
        button("更名设置", x, 6, 76, () -> switchPage(5));
        button("玩家存款", x + 80, 6, 76, () -> BankUiClient.send("admin-players 0"));
        button("关闭", x + w - 50, 6, 50, this::close);
        String[] tabs = data.has("adminActivitySupported")
                ? new String[]{"总览", "发行管理", "准备金", "回收", "兑付", "账目明细"}
                : new String[]{"总览", "发行管理", "准备金", "回收", "兑付"};
        int tabW = (w - 4 * (tabs.length - 1)) / tabs.length;
        for (int i = 0; i < tabs.length; i++) {
            final int tab = i == 5 ? 11 : i;
            button((page == tab ? "• " : "") + tabs[i], x + i * (tabW + 4), 32, tabW, () -> switchPage(tab));
        }
        textTop = 64;
        if (page == 0) {
            // All currencies and aggregates share one measured dashboard; no long text scroller.
            textTop = 60;
            boolean toll = data.has("tollAccountSupported"), welcome = data.has("welcomeGift");
            int count = 2 + (toll ? 1 : 0) + (welcome ? 1 : 0);
            int fundingWidth = (w - 4 * (count - 1)) / count;
            button("商店储蓄管理", x, height - 30, fundingWidth, () -> switchPage(8));
            button("地产储蓄管理", x + fundingWidth + 4, height - 30, fundingWidth, () -> switchPage(9));
            if (toll) button("收费专户", x + 2 * (fundingWidth + 4), height - 30, fundingWidth, () -> switchPage(10));
            if (welcome) button("礼包设置", x + (toll ? 3 : 2) * (fundingWidth + 4), height - 30, fundingWidth,
                    () -> client.setScreen(new WelcomeGiftScreen(data, this)));
        } else if (page == 11) {
            var activity = data.getAsJsonObject("adminActivity");
            int index = activity == null ? 0 : activity.get("page").getAsInt();
            int pages = activity == null ? 1 : activity.get("pages").getAsInt();
            int chunk = (w - 8) / 3;
            if (index > 0) button("上一页", x, height - 30, chunk, () -> requestActivity(index - 1));
            button("刷新 " + (index + 1) + "/" + pages, x + chunk + 4, height - 30, chunk, () -> requestActivity(index));
            if (index + 1 < pages) button("下一页", x + 2 * (chunk + 4), height - 30, chunk, () -> requestActivity(index + 1));
        } else if (page == 1) {
            adjustmentPage(x, w);
        } else if (page == 2) {
            if ("note".equals(selected)) selected = "diamond";
            button(("copper".equals(selected) ? "▶ " : "") + "铜锭", x, 60, (w - 4) / 2,
                    () -> { selected = "copper"; clearAndInit(); });
            button(("diamond".equals(selected) ? "▶ " : "") + "钻石", x + (w + 4) / 2, 60, (w - 4) / 2,
                    () -> { selected = "diamond"; clearAndInit(); });
            textTop = 90;
            lines.add(name() + "央行自有储蓄：" + centralField("treasury"));
            lines.add(name() + "玩家存款保管池：" + centralField("vault"));
            lines.add(name() + "现有准备金：" + centralField("reserve"));
            lines.add("三个账户分开记账。注资明确扣除操作者本人储蓄；不会自动取用其他玩家资产。旧存档仅将已发行但未归属的央行券归入自有储蓄，不挪用保管池。");
            lines.add("在“发行管理”中选择“护盘调储备”，按目标汇率在准备金和央行自有储蓄间划转。");
            button("从本人储蓄注资", x, height - 30, (w - 4) / 2, () -> switchPage(6));
            button("自有储蓄取回", x + (w + 4) / 2, height - 30, (w - 4) / 2, () -> switchPage(7));
        } else if (page == 3) {
            channel = CentralChannel.TAX_SURPLUS_BURN;
            adjustmentPage(x, w);
        } else if (page == 4) {
            lines.add(BankBook.redemption(data));
            lines.add("当前运行状况：" + value(data, "status"));
            lines.add(BankRates.bankNoteQuote(data));
            lines.addAll(BankBook.redemptionDetails(data));
            lines.add("当前兑换差价：" + value(data, "feePercent"));
            lines.add("下一步操作：" + BankBook.freezeButton(data));
            lines.add("兑付设置只控制央行券兑付，不修改余额、币名或准备金。");
            if (pending == null) button(BankBook.freezeButton(data), x, height - 30, w, () -> {
                Boolean frozen = BankSnapshot.frozen(data);
                if (frozen != null) { pending = "admin-freeze-set " + frozen + " " + !frozen; clearAndInit(); }
            });
            else {
                lines.add("确认目标：" + (pending.endsWith(" true") ? "暂停兑付" : "恢复兑付"));
                button("确认调整", x, height - 30, w, () -> { String command = pending; pending = null; BankUiClient.send(command); });
            }
        } else if (page == 8 || page == 9) {
            systemFundingPage(x, w);
        } else if (page == 10) {
            tollAccountPage(x, w);
        } else if (page == 6 || page == 7) {
            input("数量（" + name() + ("note".equals(selected) ? "）" : "，整数）"), x, w);
            button("预览划转", x + w - 112, 86, 112, () -> {
                remember();
                java.math.BigDecimal quantity = BankRates.parse(typed);
                if (quantity != null && quantity.signum() > 0 && ("note".equals(selected) || quantity.stripTrailingZeros().scale() <= 0)) {
                    pending = (page == 6 ? "admin-treasury-deposit " : "admin-treasury-withdraw ") + selected + " " + typed;
                    BankUiClient.send("admin-treasury-prepare " + selected + " " + typed + (page == 6 ? " deposit" : " withdraw"));
                    clearAndInit();
                }
            });
            textTop = 118;
            lines.add("央行自有储蓄：" + centralField("treasury") + " " + name());
            lines.add(page == 6 ? "来源：操作者本人储蓄。去向：央行自有储蓄。" : "来源：央行自有储蓄。去向：操作者本人储蓄。");
            lines.add("实物仅支持整数；央行券最多四位小数。余额不足整笔拒绝，不从其他玩家存款垫付。");
            if (pending != null) {
                lines.add("确认划转 " + typed + " " + name() + "？");
                button("确认划转", x, height - 30, w, () -> { String command = pending; pending = null; BankUiClient.send(command); });
            }
        } else {
            input("央行券显示名称（最多 16 字）", x, w);
            field.setTextPredicate(t -> true); field.setMaxLength(16); field.setText(renameDraft == null ? centralName() : renameDraft);
            textTop = 118;
            lines.add("仅更改显示名称，不改变币种标识、现有余额或历史记录。");
            button("保存名称", x, height - 30, w, () -> BankUiClient.send("admin-rename " + field.getText().trim()));
        }
    }
    private void setFundingDirection(boolean recall) {
        if (recallFunding == recall) return;
        remember();
        recallFunding = recall; scroll = 0;
        data.remove("fundingPreview");
        BankUiClient.send("admin-funding-cancel");
        clearAndInit();
    }

    private void systemFundingPage(int x, int w) {
        selected = "note";
        String account = page == 8 ? "shop" : "land";
        String title = page == 8 ? "商店系统账户" : "地产系统账户";
        boolean supportsRecall = "true".equals(BankSnapshot.text(data, "systemFundingRecallSupported"));
        if (!supportsRecall) recallFunding = false;
        int half = (w - 4) / 2;
        if (supportsRecall) {
            button((!recallFunding ? "▶ " : "") + "央行拨入", x, 58, half, () -> setFundingDirection(false));
            button((recallFunding ? "▶ " : "") + "拨回央行", x + half + 4, 58, half, () -> setFundingDirection(true));
            inputY = 100;
        }
        input((recallFunding ? "拨回" : "拨款") + "数量（" + centralName() + "）", x, w);
        button(recallFunding ? "预览拨回" : "预览拨款", x + w - 112, inputY, 112, () -> {
            remember();
            var quantity = BankRates.parse(typed);
            if (quantity == null || quantity.signum() <= 0) { receipt = "请输入有效的正数金额。"; return; }
            receipt = "";
            if (confirmation != null) confirmation.active = false;
            BankUiClient.send("admin-funding-preview " + account + " " + typed + (supportsRecall ? (recallFunding ? " recall" : " fund") : ""));
        });
        JsonObject funds = data.has(account + "SystemFunds") ? data.getAsJsonObject(account + "SystemFunds") : new JsonObject();
        String maximum = recallFunding ? BankSnapshot.text(funds, "recallAvailable") : centralField("treasury");
        List<String> quick = List.of("+1", "+10", "+100", "全部");
        int quickWidth = (w - 12) / 4;
        for (int i = 0; i < quick.size(); i++) {
            String label = quick.get(i);
            button(label, x + i * (quickWidth + 4), inputY + 22, quickWidth, () -> {
                if ("全部".equals(label)) {
                    if (BankDashboard.number(maximum) == null) { receipt = "暂无可用额度。"; return; }
                    field.setText(maximum);
                } else field.setText(BankDashboard.add(field.getText(), label.substring(1)));
            });
        }
        textTop = inputY + 47;
        JsonObject preview = data.has("fundingPreview") ? data.getAsJsonObject("fundingPreview") : null;
        boolean matches = preview != null && account.equals(BankSnapshot.text(preview, "account"))
                && recallFunding == "recall".equals(BankSnapshot.text(preview, "direction"));
        if (matches) {
            String token = BankSnapshot.text(preview, "token");
            if (recallFunding) {
                lines.add("拨回金额：" + value(preview, "amount") + " " + centralName());
                lines.add("拨回后央行自有储蓄：" + value(preview, "treasuryAfter"));
                lines.add("拨回后专户可用余额：" + value(preview, "availableAfter"));
            } else {
                lines.add("拨款 " + value(preview, "amount") + " " + centralName()
                        + " → 经营储蓄 " + value(preview, "targetAfter"));
                lines.add("拨款后央行自有储蓄：" + value(preview, "sourceAfter"));
            }
            lines.add("预览有效 60 秒；余额变化需重新预览。");
            button("取消预览", x, height - 30, half, () -> {
                remember(); data.remove("fundingPreview"); BankUiClient.send("admin-funding-cancel"); clearAndInit();
            });
            button(recallFunding ? "确认拨回" : "确认拨款", x + half + 4, height - 30, half, () -> {
                confirmation.active = false;
                BankUiClient.send("admin-funding-confirm" + (token == null || token.isBlank() ? "" : " " + token));
            });
            var current = BankRates.parse(typed);
            var quoted = BankRates.parse(BankSnapshot.text(preview, "amount"));
            confirmation.active = current != null && quoted != null && current.compareTo(quoted) == 0
                    && (!supportsRecall || (token != null && !token.isBlank()));
        } else {
            button("央行券注资", x, height - 30, half, () -> switchPage(6));
        }
        lines.add(title + "（仅列 " + centralName() + "，不含其他抵押物折价）");
        lines.add((recallFunding ? "可拨回余额：" : "可用余额：")
                + value(funds, recallFunding ? "recallAvailable" : "available") + " " + centralName());
        lines.add("经营储蓄（拨款入账处）：" + value(funds, "ordinary"));
        lines.add("结算资产中的央行券：" + value(funds, "settled"));
        lines.add("待交付入账锁定：" + value(funds, "heldIncoming") + "（不计入可用余额）");
        lines.add("待完成付款：" + value(funds, "pendingOutgoing") + "（已转出）");
        lines.add("央行自有储蓄：" + centralField("treasury") + " " + centralName());
        lines.add(recallFunding ? "从该专户可用余额拨回央行自有储蓄，不动待结算款或玩家存款。"
                : "仅从央行自有储蓄拨入该专户，不使用玩家存款，不自动增发。");
        String logKey = data.has("systemFundingMovements") ? "systemFundingMovements" : "systemFundingLog";
        if (data.has(logKey)) {
            lines.add("最近划拨记录");
            var entries = data.getAsJsonArray(logKey);
            int shown = 0;
            for (int i = entries.size() - 1; i >= 0 && shown < 5; i--) {
                var entry = entries.get(i).getAsJsonObject();
                if (!account.equals(BankSnapshot.text(entry, "account"))) continue;
                boolean recalled = "recall".equals(BankSnapshot.text(entry, "direction"));
                String after = entry.has("availableAfter") ? "可用余额 " + value(entry, "availableAfter")
                        : "经营储蓄 " + value(entry, "accountAfter");
                lines.add((recalled ? "拨回 −" : "拨入 +") + value(entry, "amount") + "，" + after);
                shown++;
            }
            if (shown == 0) lines.add("暂无划拨记录");
        }
    }

    private void tollAccountPage(int x, int w) {
        if (!data.has("tollBalance")) {
            lines.add("正在读取收费专户；若未返回数据，请确认服务端已更新。");
            return;
        }
        lines.add("收费专户余额：" + value(data, "tollBalance") + " " + centralName());
        boolean preview = data.has("tollSweepExpected");
        if (preview) {
            lines.add("确认全额划归：" + value(data, "tollSweepExpected") + " " + centralName());
            int half = (w - 4) / 2;
            button("取消", x, height - 30, half, () -> BankUiClient.send("admin-toll-cancel"));
            button("确认全额划归", x + half + 4, height - 30, half, () -> BankUiClient.send("admin-toll-confirm"));
        } else {
            var balance = BankRates.parse(value(data, "tollBalance"));
            if (balance != null && balance.signum() > 0)
                button("全部划归央行", x, height - 30, w, () -> BankUiClient.send("admin-toll-preview"));
        }
        lines.add("最近 30 笔成功付款（最新在前）");
        var rows = data.getAsJsonArray("tollPayments");
        if (rows == null || rows.isEmpty()) lines.add("暂无付款记录");
        else for (var element : rows) {
            var row = element.getAsJsonObject();
            lines.add(value(row, "name") + "  ·  " + value(row, "tenderAmount") + " " + value(row, "tenderName"));
        }
    }

    private void changeAdjustment(CentralChannel next) {
        remember();
        page = 1;
        if (channel == next && next == CentralChannel.FX_DEFEND_SELL)
            reserveCurrency = "diamond".equals(reserveCurrency) ? "copper" : "diamond";
        channel = next;
        scroll = 0;
        data.remove("centralAdjustmentPreview");
        BankUiClient.send("admin-adjust-cancel");
        clearAndInit();
    }
    private static String value(JsonObject source, String key) {
        String raw = BankSnapshot.text(source, key);
        return raw == null || raw.isBlank() ? "暂无数据" : raw;
    }
    private void sovereignQuotes(JsonObject dashboard) {
        if (!dashboard.has("sovereignQuotes")) return;
        for (var quote : dashboard.getAsJsonArray("sovereignQuotes")) {
            lines.add(value(quote.getAsJsonObject(), "display"));
        }
    }

    private void adjustmentPage(int x, int w) {
        int half = (w - 4) / 2;
        boolean reserve = channel == CentralChannel.FX_DEFEND_SELL;
        String metal = "diamond".equals(reserveCurrency) ? "钻石" : "铜锭";
        int index = 0;
        for (CentralChannel choice : CentralChannel.values()) {
            String label = (choice == channel ? "▶ " : "") + choice.label();
            if (choice == CentralChannel.FX_DEFEND_SELL) label += " · " + metal;
            button(label, x + (index % 2) * (half + 4), 58 + (index / 2) * 24, half, () -> changeAdjustment(choice));
            index++;
        }
        inputY = 122;
        input(reserve ? "目标汇率（钻石/券），再点护盘切换实物" : "调整数量（" + centralName() + "，整数）", x, w);
        button("计算调整预览", x + w - 112, inputY, 112, () -> {
            remember();
            scroll = 0;
            String request = channel.name() + " " + typed + (reserve ? " " + reserveCurrency : "");
            if (!data.has("centralDashboard")) {
                // A 1.0.33 server understands the original quantity/reserve packets.
                request = (reserve ? "reserve " + reserveCurrency
                        : "quantity " + (channel == CentralChannel.FISCAL_INFRA ? "increase" : "decrease")) + " " + typed;
            }
            BankUiClient.send("admin-adjust-preview " + request);
        });
        textTop = 150;
        JsonObject q = data.getAsJsonObject("centralAdjustmentPreview");
        String rejection = BankAdjustmentView.rejection(q);
        if (rejection != null) lines.add(rejection);
        if (q == null || rejection != null) {
            JsonObject d = data.getAsJsonObject("centralDashboard");
            if (d != null) {
                lines.add("央行券负债 " + value(d, "liabilities") + "  ·  流通 M1 " + value(d, "publicM1"));
                lines.add("可用准备金折钻 " + value(d, "diamondEquivalentFree") + "  ·  抵押可发 " + value(d, "collateralRoom"));
                lines.add("政策信用剩余 " + value(d, "creditPolicyRoom") + "  ·  " + value(d, "mode"));
                lines.add("官方汇率 " + value(d, "officialRate") + " 钻石 / " + centralName());
                sovereignQuotes(d);
            } else lines.add(BankRates.bankNoteQuote(data));
            lines.add("央行自有央行券 " + BankOverview.field(data, "note", "treasury"));
            if (reserve) {
                lines.add(metal + "准备金 " + BankOverview.field(data, reserveCurrency, "reserve"));
                lines.add("央行自有" + metal + " " + BankOverview.field(data, reserveCurrency, "treasury"));
            }
            return;
        }
        if (q.has("channel") && !channel.name().equals(value(q, "channel"))) return;
        if (!(reserve ? "reserve" : "quantity").equals(value(q, "mode"))) return;
        lines.add(channel.label() + "  " + ("increase".equals(value(q, "direction")) ? "+" : "−")
                + value(q, "amount") + " " + (reserve ? metal : centralName()));
        lines.add("官方汇率 " + value(q, "rateBefore") + " → " + value(q, "rateAfter") + " 钻石 / " + centralName());
        lines.add("央行券负债 " + value(q, "liabilitiesBefore") + " → " + value(q, "liabilitiesAfter"));
        if (q.has("before") && q.has("after")) {
            var before = q.getAsJsonObject("before");
            var after = q.getAsJsonObject("after");
            lines.add("流通 M1 " + value(before, "publicM1") + " → " + value(after, "publicM1"));
            lines.add("可用准备金折钻 " + value(before, "diamondEquivalentFree") + " → " + value(after, "diamondEquivalentFree"));
            lines.add("抵押可发 " + value(before, "collateralRoom") + " → " + value(after, "collateralRoom"));
            lines.add("政策信用 " + value(before, "creditPolicyRoom") + " → " + value(after, "creditPolicyRoom")
                    + "  ·  " + value(before, "mode"));
            sovereignQuotes(after);
        }
        if (reserve) lines.add(metal + "准备金 " + value(q, "reserveBefore") + " → " + value(q, "reserveAfter"));
        lines.add("央行自有" + (reserve ? metal : centralName()) + " " + value(q, "treasuryBefore") + " → " + value(q, "treasuryAfter"));
        lines.add(value(q, "reason"));
        lines.add("预览有效 60 秒。账本变化或修改输入后需重新计算。");
        String token = BankSnapshot.text(q, "token");
        button("取消", x, height - 30, half, () -> BankUiClient.send("admin-adjust-cancel"));
        button("确认此次调整", x + half + 4, height - 30, half, () -> {
            confirmation.active = false;
            BankUiClient.send("admin-adjust-confirm " + token);
        });
        var a = BankRates.parse(typed);
        var b = BankRates.parse(value(q, reserve ? "target" : "amount"));
        String direction = channel == CentralChannel.FISCAL_INFRA ? "increase" : "decrease";
        confirmation.active = token != null && !token.isBlank() && a != null && b != null && a.compareTo(b) == 0
                && (reserve ? reserveCurrency.equals(value(q, "currency")) : direction.equals(value(q, "direction")));
    }
    @Override public void resize(net.minecraft.client.MinecraftClient client, int width, int height) {
        remember(); super.resize(client, width, height);
    }
    private String centralField(String key) {
        if (data.has("central")) for (var item : data.getAsJsonArray("central")) {
            var row = item.getAsJsonObject();
            if (selected.equals(BankSnapshot.text(row, "id"))) {
                String value = BankSnapshot.text(row, key);
                return value == null ? "暂无数据" : value;
            }
        }
        return "暂无数据";
    }
    private void input(String label, int x, int w) {
        inputLabel = label;
        field = new TextFieldWidget(textRenderer, x, inputY, w - 120, 20, Text.literal(label));
        field.setMaxLength(32); field.setTextPredicate(BankAdminScreen::amountChars); field.setText(typed);
        field.setChangedListener(value -> {
            if (confirmation != null) confirmation.active = false;
            pending = null;
            if ((page == 8 || page == 9) && data.has("fundingPreview")) {
                data.remove("fundingPreview");
                BankUiClient.send("admin-funding-cancel");
            }
            if (page == 1 || page == 3) {
                data.remove("centralAdjustmentPreview");
                BankUiClient.send("admin-adjust-cancel");
            }
        });
        addDrawableChild(field); setFocused(field); field.setFocused(true);
    }
    private void remember() { if (field != null) { if (page == 5) renameDraft = field.getText(); else typed = field.getText().trim(); } }
    @Override public void tick() { if (field != null) field.tick(); }
    @Override public boolean mouseScrolled(double x, double y, double amount) {
        if (page != 0) scroll = Math.max(0, scroll - (int) Math.signum(amount) * 22); return true;
    }
    @Override public void render(DrawContext context, int mx, int my, float delta) {
        renderBackground(context);
        int x = left(), w = bodyWidth();
        if (w >= 360) context.drawCenteredTextWithShadow(textRenderer, "央行管理", width / 2, 12, 0xFFE8D090);
        if (field != null) {
            context.drawText(textRenderer, textRenderer.trimToWidth(inputLabel == null ? "" : inputLabel, w), x, inputY - 16, 0xFFE8D090, false);
        }
        if (page == 0 && width >= 250 && height >= 230) {
            renderOverview(context, mx, my);
            super.render(context, mx, my, delta);
            return;
        }
        if (page == 11 && width >= 250 && height >= 230) {
            renderActivity(context, x, w, mx, my);
            super.render(context, mx, my, delta);
            return;
        }
        int contentHeight = 0;
        for (String line : lines) contentHeight += Math.max(1, textRenderer.wrapLines(Text.literal(line == null ? "" : line), w).size()) * 12 + 4;
        scroll = Math.min(scroll, Math.max(0, contentHeight - (height - 46 - textTop)));
        context.enableScissor(x, textTop, x + w, Math.max(textTop, height - 46));
        int y = textTop - scroll;
        for (String line : lines) {
            var wrapped = textRenderer.wrapLines(Text.literal(line == null ? "" : line), w);
            if (wrapped.isEmpty()) y += 12;
            for (var row : wrapped) { context.drawText(textRenderer, row, x, y, 0xFFE6E6E6, false); y += 12; }
            y += 4;
        }
        context.disableScissor();
        if (!receipt.isBlank()) {
            context.fill(x, height - 45, x + w, height - 32, 0xFF233341);
            context.drawText(textRenderer, BankDashboard.shorten(receipt, w - 8, textRenderer::getWidth), x + 4, height - 43, 0xFFFFD58E, false);
        } else if (contentHeight > height - 46 - textTop) {
            context.drawText(textRenderer, "滚轮查看详情", x, height - 42, 0xFFAAAAAA, false);
        }
        super.render(context, mx, my, delta);
        if (!receipt.isBlank() && mx >= x && mx < x + w && my >= height - 45 && my < height - 32)
            context.drawTooltip(textRenderer, Text.literal(receipt), mx, my);
    }
    private void requestActivity(int index) {
        scroll = 0;
        BankUiClient.send("admin-activity " + index);
    }
    private void renderActivity(DrawContext context, int x, int w, int mx, int my) {
        var activity = data.getAsJsonObject("adminActivity");
        String hint = "存取最近 2000 笔（从新版起）；开票、兑票显示票面金额，含可追溯旧票。";
        context.drawText(textRenderer, textRenderer.trimToWidth(hint, w), x, 58, 0xFFE8D090, false);
        if (activity == null) { context.drawText(textRenderer, "正在读取账目…", x, 79, 0xFFE6E6E6, false); return; }
        var rows = activity.getAsJsonArray("rows");
        int[] columns = {0, w * 24 / 100, w * 43 / 100, w * 58 / 100, w * 77 / 100, w};
        String[] headers = {"时间", "玩家", "操作", "币种", "金额"};
        for (int i = 0; i < headers.length; i++)
            context.drawText(textRenderer, headers[i], x + columns[i] + 3, 74, 0xFFE8D090, false);
        int top = 88, bottom = height - 40;
        scroll = Math.min(scroll, Math.max(0, rows.size() * 18 - (bottom - top)));
        context.enableScissor(x, top, x + w, bottom);
        int y = top - scroll, rowIndex = 0;
        String tooltip = null;
        for (var value : rows) {
            var row = value.getAsJsonObject();
            String action = switch (row.get("action").getAsString()) {
                case "deposit" -> "存入"; case "withdraw" -> "取出";
                case "billIssue" -> "开票"; case "billRedeem" -> "兑票"; default -> "其他";
            };
            var time = java.time.Instant.ofEpochMilli(row.get("time").getAsLong())
                    .atZone(java.time.ZoneId.systemDefault());
            String[] cells = {time.format(java.time.format.DateTimeFormatter.ofPattern("MM-dd HH:mm:ss")),
                    row.get("name").getAsString(), action, row.get("currency").getAsString(), row.get("amount").getAsString()};
            context.fill(x, y, x + w, y + 17, rowIndex++ % 2 == 0 ? 0xD91A2531 : 0xD925303C);
            for (int i = 0; i < cells.length; i++)
                context.drawText(textRenderer, textRenderer.trimToWidth(cells[i], columns[i+1] - columns[i] - 7),
                        x + columns[i] + 3, y + 4, 0xFFE6E6E6, false);
            if (mx >= x && mx < x + w && my >= top && my < bottom && my >= y && my < y + 17)
                tooltip = time.format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss z"))
                        + " | " + cells[1] + " | " + action + " " + cells[4] + " " + cells[3]
                        + (row.has("bill") ? " | 票号 " + row.get("bill").getAsString() : "");
            y += 18;
        }
        if (rows.size() == 0) context.drawText(textRenderer, "暂无记录", x + 3, top + 5, 0xFFE6E6E6, false);
        context.disableScissor();
        if (tooltip != null) context.drawTooltip(textRenderer, BankOverview.wrap(tooltip, Math.min(360, width - 24), textRenderer::getWidth).stream().<Text>map(Text::literal).toList(), mx, my);
    }
    private void renderOverview(DrawContext context, int mouseX, int mouseY) {
        int x = left(), available = height - 100;
        var layout = BankOverview.layout(data, bodyWidth(), available, textRenderer::getWidth);
        if (!layout.readable()) {
            context.drawCenteredTextWithShadow(textRenderer, "数据较长，请降低 GUI 缩放或放大窗口", width / 2, 76, 0xFFFFCC88);
            return;
        }
        float scale = layout.scale();
        float originX = x + (bodyWidth() - layout.width() * scale) / 2f;
        context.getMatrices().push();
        context.getMatrices().translate(originX, 60, 0);
        context.getMatrices().scale(scale, scale, 1);
        String tooltip = null;
        for (var cell : layout.cells()) {
            context.fill(cell.x(), cell.y(), cell.x() + cell.width(), cell.y() + cell.height(), cell.heading() ? 0xEE354454 : 0xDD202A34);
            for (int i = 0; i < cell.lines().size(); i++) {
                String line = cell.lines().get(i);
                int textX = i >= cell.rightFrom() ? cell.x() + cell.width() - 6 - textRenderer.getWidth(line) : cell.x() + 6;
                context.drawText(textRenderer, line, textX, cell.y() + 4 + i * 12, cell.heading() && i < cell.rightFrom() ? 0xFFE8D090 : 0xFFFFFFFF, false);
            }
            float mx = (mouseX - originX) / scale, my = (mouseY - 60) / scale;
            if (mx >= cell.x() && mx < cell.x() + cell.width() && my >= cell.y() && my < cell.y() + cell.height()) tooltip = cell.help();
        }
        context.getMatrices().pop();
        if (tooltip != null) context.drawTooltip(textRenderer, BankOverview.wrap(tooltip, Math.min(300, width - 24), textRenderer::getWidth).stream().<Text>map(Text::literal).toList(), mouseX, mouseY);
    }
    static String amountButton(String action, String typed, String currency) {
        String amount = typed == null ? "" : typed.trim();
        return action + (amount.isEmpty() ? "" : " " + amount) + " " + currency;
    }
    static boolean amountChars(String text) { return text != null && (text.isEmpty() || text.matches("\\d*(\\.\\d{0,4})?")); }
    @Override public void close() {
        if (!closing) {
            closing = true;
            if (page == 8 || page == 9) BankUiClient.send("admin-funding-cancel");
            BankUiClient.send(BankActions.close());
        }
        super.close();
    }
    @Override public boolean shouldPause() { return false; }
}
