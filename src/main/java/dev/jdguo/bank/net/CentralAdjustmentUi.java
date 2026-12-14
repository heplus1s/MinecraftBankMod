package dev.jdguo.bank.net;

import com.google.gson.JsonObject;
import dev.jdguo.bank.ledger.BankBooks;
import dev.jdguo.bank.ledger.CentralAdjustment;
import dev.jdguo.bank.ledger.CentralChannel;
import dev.jdguo.bank.ledger.TxResult;
import dev.jdguo.bank.persistence.BankRuntime;
import dev.jdguo.bank.persistence.BankWorldState;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.function.Function;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;

/** One pending server-owned adjustment per operator, shared by chat and both menus. */
public final class CentralAdjustmentUi {
    private CentralAdjustmentUi() {}

    // RCON creates a fresh source for each command. Share one slot per loaded world,
    // never a player's menu session or a slot from an earlier world.
    private static final Map<BankWorldState, BankUiNetwork.Session> CONSOLES = new WeakHashMap<>();

    private static BankUiNetwork.Session session(ServerPlayerEntity player, boolean create) {
        if (player != null) return BankUiNetwork.centralSession(player, create);
        if (BankRuntime.state == null) return null;
        return CONSOLES.computeIfAbsent(BankRuntime.state, state -> new BankUiNetwork.Session("console", true));
    }

    public record Pending(CentralAdjustment preview, String token, long expires) {
        public boolean expired(long now) { return now >= expires; }
    }

    static Pending stage(BankUiNetwork.Session session, CentralAdjustment preview, long now) {
        if (session == null || !session.admin) return null;
        session.adjustment = new Pending(preview, UUID.randomUUID().toString(), now + 60_000L);
        return session.adjustment;
    }

    static TxResult consume(BankUiNetwork.Session session, String token, long now,
                            Function<CentralAdjustment, TxResult> commit) {
        if (session == null || !session.admin) return TxResult.fail("denied", "需要央行管理权限");
        Pending pending = session.adjustment;
        if (pending == null || !pending.token().equals(token))
            return TxResult.fail("invalid_token", "确认与当前预览不匹配，请重新预览");
        session.adjustment = null;
        if (pending.expired(now)) return TxResult.fail("expired_preview", "预览已过期，请重新预览");
        if (!pending.preview().allowed()) return TxResult.fail("invalid_preview", pending.preview().reason());
        return commit.apply(pending.preview());
    }

    public static Pending current(ServerPlayerEntity player) {
        var session = session(player, false);
        return session == null ? null : session.adjustment;
    }

    public static Pending preview(ServerPlayerEntity player, String channel, String input, String metal) {
        var session = session(player, true);
        if (session == null) return null;
        Pending pending = stage(session, quote(BankRuntime.books(), channel, input, metal), System.currentTimeMillis());
        if (player != null && !session.centralOnly) BankUiNetwork.sync(player);
        return pending;
    }

    static CentralAdjustment quote(BankBooks books, String channel, String input, String metal) {
        CentralChannel parsed;
        try {
            parsed = CentralChannel.valueOf(channel.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException unknown) {
            parsed = null;
        }
        return CentralAdjustment.preview(books, parsed, metal, input);
    }

    public static TxResult confirmResult(ServerPlayerEntity player, String token) {
        return consume(session(player, false), token, System.currentTimeMillis(),
                approved -> BankRuntime.transact(approved::confirm));
    }

    public static int confirm(ServerPlayerEntity player, String token) {
        TxResult result = confirmResult(player, token);
        if (player != null) player.sendMessage(Text.literal(result.success() ? "已按预览完成调整" : result.message()), false);
        return result.success() ? 1 : 0;
    }

    public static int cancel(ServerPlayerEntity player, String token) {
        return cancel(session(player, false), token);
    }

    static int cancel(BankUiNetwork.Session session, String token) {
        if (session == null || !session.admin || session.adjustment == null
                || (token != null && !session.adjustment.token().equals(token))) return 0;
        session.adjustment = null;
        return 1;
    }

    static CentralAdjustment packetQuote(BankBooks books, String[] parts) {
        if (parts.length == 4 && ("quantity".equals(parts[1]) || "reserve".equals(parts[1])))
            return CentralAdjustment.preview(books, parts[1], parts[2], parts[3]);
        if (parts.length == 3 || parts.length == 4)
            return quote(books, parts[1], parts[2], parts.length == 4 ? parts[3] : "diamond");
        return null;
    }

    static void handle(ServerPlayerEntity player, BankUiNetwork.Session session, String[] parts) {
        if (!session.admin || !player.hasPermissionLevel(2)) return;
        switch (parts[0]) {
            case "admin-adjust-cancel" -> cancel(player, parts.length == 2 ? parts[1] : null);
            case "admin-adjust-preview" -> {
                session.adjustment = null;
                CentralAdjustment preview = packetQuote(BankRuntime.books(), parts);
                if (preview != null) stage(session, preview, System.currentTimeMillis());
            }
            case "admin-adjust-confirm" -> {
                if (parts.length == 2) confirm(player, parts[1]);
            }
        }
    }

    static void addPreview(JsonObject payload, BankUiNetwork.Session session) {
        Pending pending = session.adjustment;
        if (!session.admin || pending == null) return;
        JsonObject j = pending.preview().json();
        j.addProperty("token", pending.token());
        if (pending.expired(System.currentTimeMillis())) {
            j.addProperty("allowed", false);
            j.addProperty("reason", "预览已过期，请重新预览");
        }
        payload.add("centralAdjustmentPreview", j);
    }
}
