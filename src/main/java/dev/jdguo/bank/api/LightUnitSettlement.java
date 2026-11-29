package dev.jdguo.bank.api;

import dev.jdguo.bank.ledger.ModulePayment.Outcome;
import dev.jdguo.bank.persistence.BankRuntime;
import java.util.UUID;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.MinecraftServer;

/** Server-only sale bridge: exact persisted, buyer-confirmed ticket; no client-selected money fields. */
public final class LightUnitSettlement {
    private LightUnitSettlement(){}
    private static boolean ready(MinecraftServer s){
        return s!=null && s.isOnThread() && BankRuntime.server==s && BankRuntime.state!=null
                && FabricLoader.getInstance().isModLoaded("societybots");
    }
    public static Outcome receipt(MinecraftServer s,UUID unit,UUID seller,UUID old,UUID buyer,UUID next,UUID op){
        return ready(s)?BankRuntime.books().lightUnitSaleReceipt(unit,seller,old,buyer,next,op):Outcome.UNAVAILABLE;
    }
    public static Outcome post(MinecraftServer s,UUID unit,UUID seller,UUID old,UUID buyer,UUID next,UUID op){
        var previous=receipt(s,unit,seller,old,buyer,next,op);
        if(previous!=Outcome.NOT_FOUND) return previous;
        try {
            var gate=Class.forName("dev.societybots.militia.LightUnitEconomy").getMethod("saleAuthority",
                    MinecraftServer.class,UUID.class,UUID.class,UUID.class,UUID.class,UUID.class,UUID.class);
            Object mode=gate.invoke(null,s,unit,seller,old,buyer,next,op);
            if(!(mode instanceof Integer action) || (action<1 || action>4)) return Outcome.UNAVAILABLE;
            long tick=s.getOverworld().getTime();
            var saved=BankRuntime.transact(b->b.postLightUnitSale(unit,seller,old,buyer,next,op,tick,action));
            return saved.success()?receipt(s,unit,seller,old,buyer,next,op):Outcome.UNAVAILABLE;
        } catch(ReflectiveOperationException | RuntimeException | LinkageError e){return Outcome.UNAVAILABLE;}
    }
    public static Outcome revokeDismissed(MinecraftServer s,UUID unit,UUID owner,UUID contract){
        if(!ready(s) || unit==null || owner==null || contract==null) return Outcome.UNAVAILABLE;
        try{
            var gate=Class.forName("dev.societybots.militia.LightUnitEconomy").getMethod("dismissalAuthority",
                    MinecraftServer.class,UUID.class,UUID.class,UUID.class);
            if(!Boolean.TRUE.equals(gate.invoke(null,s,unit,owner,contract))) return Outcome.DENIED;
            var result=BankRuntime.transact(b->b.revokeLightUnitDismissal(unit,owner,contract));
            return result.success()?Outcome.PAID:Outcome.UNAVAILABLE;
        }catch(ReflectiveOperationException | RuntimeException | LinkageError e){return Outcome.UNAVAILABLE;}
    }
}
