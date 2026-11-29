package dev.jdguo.bank.api;

import dev.jdguo.bank.persistence.BankRuntime;
import java.util.UUID;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.MinecraftServer;

/** Typed server bridge from the Arcade venue, not a player treasury or mint API. */
public final class LightUnitArcadeSettlement {
    private static final String ARCADE = "dev.jdguo.arcade.ArcadeMod";
    private static final StackWalker CALLERS = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);

    private LightUnitArcadeSettlement() {}

    private static Class<?> verifiedProvider() {
        if (!FabricLoader.getInstance().isModLoaded("arcadehall")) return null;
        try { return Class.forName(ARCADE, false, LightUnitArcadeSettlement.class.getClassLoader()); }
        catch (ClassNotFoundException | LinkageError unavailable) { return null; }
    }

    private static boolean isArcadeCaller() {
        Class<?> provider = verifiedProvider();
        return provider != null && CALLERS.walk(frames -> frames.skip(2).findFirst().map(frame -> {
            Class<?> actual = frame.getDeclaringClass();
            return actual == provider || actual.getNestHost() == provider;
        }).orElse(false));
    }

    private static boolean ready(MinecraftServer server) {
        return server != null && BankRuntime.server == server && server.isOnThread() && BankRuntime.state != null;
    }

    public static Long available(MinecraftServer server, UUID unit) {
        if (!ready(server) || !isArcadeCaller()) return null;
        return BankRuntime.books().lightUnitArcadeAvailable(unit);
    }

    public static Long venueAvailable(MinecraftServer server) {
        if (!ready(server) || !isArcadeCaller()) return null;
        return BankRuntime.books().lightUnitArcadeVenueAvailable();
    }

    public static String receipt(MinecraftServer server, UUID unit, UUID marker,
                                 long stakeMinor, long payoutMinor, UUID op) {
        if (!isArcadeCaller()) return "DENIED";
        if (!ready(server)) return "UNAVAILABLE";
        return BankRuntime.books().lightUnitArcadeReceipt(unit, marker, stakeMinor, payoutMinor, op);
    }

    public static String post(MinecraftServer server, UUID unit, UUID marker,
                              long stakeMinor, long payoutMinor, UUID op) {
        if (!isArcadeCaller()) return "DENIED";
        if (!ready(server)) return "UNAVAILABLE";
        var previous = BankRuntime.books().lightUnitArcadeReceipt(unit, marker, stakeMinor, payoutMinor, op);
        if (!"NOT_FOUND".equals(previous)) return previous;
        try {
            var authorizer = verifiedProvider().getMethod("authorizes", MinecraftServer.class,
                    UUID.class, UUID.class, long.class, long.class, UUID.class);
            if (!Boolean.TRUE.equals(authorizer.invoke(null, server, unit, marker, stakeMinor, payoutMinor, op)))
                return "DENIED";
            var result = BankRuntime.transact(books -> books.postLightUnitArcadeRound(unit, marker, stakeMinor, payoutMinor, op));
            if (result.success()) return BankRuntime.books().lightUnitArcadeReceipt(unit, marker, stakeMinor, payoutMinor, op);
            return switch (result.code()) {
                case "insufficient_funds" -> "INSUFFICIENT";
                case "invalid_arcade_round" -> "DENIED";
                default -> "UNAVAILABLE";
            };
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return "UNAVAILABLE";
        }
    }
}
