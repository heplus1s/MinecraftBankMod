package dev.jdguo.bank.instruments;

import dev.jdguo.bank.ledger.ModuleSavings;
import dev.jdguo.bank.ledger.ModulePayment.Outcome;
import dev.jdguo.bank.market.DurablePlayerInventory;
import dev.jdguo.bank.persistence.BankRuntime;
import java.io.IOException;
import java.math.*;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.util.*;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.nbt.*;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.WorldSavePath;

/** Physical central notes held in a module's sealed reserve, not a savings balance or newly issued notes. */
public final class ModuleCash {
    private static final int[] FACES={100,50,20,10,5,1};
    private ModuleCash() {}
    public static boolean deposit(ServerPlayerEntity owner,String addon,String purpose,UUID localKey) {
        if(owner==null || !owner.isAlive() || owner.getClass().getName().equals("carpet.patches.EntityPlayerMPFake")) return false;
        var server=owner.getServer();
        if(!ready(server,addon) || server.getPlayerManager().getPlayer(owner.getUuid())!=owner) return false;
        try {
            var scope=new ModuleSavings(addon,owner.getUuid(),purpose,localKey);
            if(!opened(scope)) return false;
            var file=file(server,scope);
            var data=load(file);
            var pending=data.getCompound("fund");
            if(!pending.containsUuid("id")) {
                var slot=owner.getInventory().selectedSlot;
                var held=owner.getInventory().getStack(slot);
                var note=NotePaper.read(held);
                var central=BankRuntime.books().primaryVirtual();
                if(!held.isOf(Items.PAPER) || central==null || note==null || !note.central() || !central.id().equals(note.currency())
                        || note.face().bitLength()>7) return false;
                int face=note.face().intValueExact();
                if(!supported(face) || data.getCompound("reserve").getInt(Integer.toString(face))>=2304
                        || BankRuntime.books().paperOutstanding(note.currency(),null,note.face()).signum()<=0) return false;
                var one=held.copy(); one.setCount(1);
                pending.putUuid("id",UUID.randomUUID());
                pending.putInt("slot",slot);
                pending.putInt("face",face);
                pending.put("original",one.writeNbt(new NbtCompound()));
                data.put("fund",pending);
                store(file,data);
            }
            var marker="bank_module_fund_"+pending.getUuid("id");
            if(!CashChange.confirmed(owner,marker)) {
                int slot=pending.getInt("slot");
                var original=ItemStack.fromNbt(pending.getCompound("original"));
                if(slot<0 || slot>8 || original.isEmpty() || !ItemStack.canCombine(owner.getInventory().getStack(slot),original)
                        || !owner.addCommandTag(marker)) return false;
                owner.getInventory().removeStack(slot,1);
                owner.getInventory().markDirty();
                DurablePlayerInventory.save(owner);
                if(!CashChange.confirmed(owner,marker)) return false;
            }
            var reserve=data.getCompound("reserve");
            String key=Integer.toString(pending.getInt("face"));
            reserve.putInt(key,reserve.getInt(key)+1);
            data.put("reserve",reserve);
            data.remove("fund");
            store(file,data);
            owner.removeScoreboardTag(marker);
            owner.currentScreenHandler.sendContentUpdates();
            return true;
        } catch(IOException | RuntimeException ex) { return false; }
    }
    public static int balance(ServerPlayerEntity owner,String addon,String purpose,UUID localKey) {
        var server=owner==null?null:owner.getServer();
        if(!ready(server,addon) || server.getPlayerManager().getPlayer(owner.getUuid())!=owner) return -1;
        try {
            var scope=new ModuleSavings(addon,owner.getUuid(),purpose,localKey);
            if(!opened(scope)) return -1;
            var reserve=load(file(server,scope)).getCompound("reserve");
            return Arrays.stream(FACES).map(face->face*reserve.getInt(Integer.toString(face))).sum();
        } catch(IOException | RuntimeException ex) { return -1; }
    }
    /** Durable result survives an offline recipient. Call post again only with the same immutable reference. */
    public static Outcome post(MinecraftServer server,String addon,UUID owner,String purpose,UUID localKey,UUID operation,
                               UUID recipient,String currency,BigDecimal amount) {
        return move(server,addon,owner,purpose,localKey,operation,recipient,currency,amount,true);
    }
    public static Outcome receipt(MinecraftServer server,String addon,UUID owner,String purpose,UUID localKey,UUID operation,
                                  UUID recipient,String currency,BigDecimal amount) {
        return move(server,addon,owner,purpose,localKey,operation,recipient,currency,amount,false);
    }
    private static Outcome move(MinecraftServer server,String addon,UUID owner,String purpose,UUID localKey,UUID operation,
                                UUID recipient,String currency,BigDecimal amount,boolean post) {
        if(!ready(server,addon)) return Outcome.UNAVAILABLE;
        try {
            var scope=new ModuleSavings(addon,owner,purpose,localKey);
            var central=BankRuntime.books().primaryVirtual();
            int target=amount.intValueExact();
            if(operation==null || recipient==null || owner.equals(recipient) || !opened(scope) || central==null
                    || !central.id().equals(currency) || target<1 || target>10_000) return Outcome.DENIED;
            var file=file(server,scope);
            var data=load(file);
            var payments=data.getCompound("payments");
            var key=operation.toString(); var row=payments.getCompound(key);
            String fingerprint=recipient+":"+currency+":"+target;
            if(payments.contains(key)) {
                if(!fingerprint.equals(row.getString("terms"))) return Outcome.CONFLICT;
                if("paid".equals(row.getString("state"))) return Outcome.PAID;
                if("short".equals(row.getString("state"))) return Outcome.INSUFFICIENT;
                if(!"reserved".equals(row.getString("state"))) return Outcome.CONFLICT;
            } else if(!post) return Outcome.NOT_FOUND;
            if(!post) return Outcome.NOT_FOUND; // No terminal receipt yet; identical post resumes the existing reservation.
            var player=server.getPlayerManager().getPlayer(recipient);
            if(player==null || !player.isAlive() || !player.getClass().getName().equals("carpet.patches.EntityPlayerMPFake"))
                return Outcome.UNAVAILABLE;
            if(!payments.contains(key)) {
                if(payments.getSize()>=8192) return Outcome.UNAVAILABLE;
                row.putString("terms",fingerprint);
                var reserve=data.getCompound("reserve");
                var chosen=select(reserve,target);
                if(chosen==null) {
                    int balance=Arrays.stream(FACES).map(face->face*reserve.getInt(Integer.toString(face))).sum();
                    if(balance>=target) return Outcome.UNAVAILABLE; // Enough face value but no exact usable denominations.
                    row.putString("state","short");
                    payments.put(key,row); data.put("payments",payments); store(file,data);
                    return Outcome.INSUFFICIENT;
                }
                if(plan(player,central.id(),central.name(),chosen).isEmpty()) return Outcome.UNAVAILABLE;
                row.putString("state","reserved"); row.putIntArray("notes",chosen);
                for(int j=0;j<FACES.length;j++) {
                    String face=Integer.toString(FACES[j]); reserve.putInt(face,reserve.getInt(face)-chosen[j]);
                }
                data.put("reserve",reserve);
                payments.put(key,row);data.put("payments",payments);store(file,data);
            }
            return deliver(player,file,data,payments,key,row,central.id(),central.name());
        } catch(IOException | RuntimeException ex) { return Outcome.UNAVAILABLE; }
    }
    private static Outcome deliver(ServerPlayerEntity p,Path file,NbtCompound data,NbtCompound payments,String key,NbtCompound row,
                                   String currency,String name) throws IOException {
        var marker="bank_module_cash_"+key;
        if(!CashChange.confirmed(p,marker)) {
            var proposed=plan(p,currency,name,row.getIntArray("notes"));
            if(proposed.isEmpty() || !p.addCommandTag(marker)) return Outcome.UNAVAILABLE;
            var inv=p.getInventory();
            for(int i=0;i<36;i++) inv.setStack(i,proposed.orElseThrow().get(i));
            inv.markDirty();
            DurablePlayerInventory.save(p);
            if(!CashChange.confirmed(p,marker)) return Outcome.UNAVAILABLE;
        }
        row.putString("state","paid"); payments.put(key,row); data.put("payments",payments); store(file,data);
        p.removeScoreboardTag(marker);
        p.currentScreenHandler.sendContentUpdates();
        return Outcome.PAID;
    }
    private static Optional<List<ItemStack>> plan(ServerPlayerEntity p,String currency,String name,int[] counts) {
        if(counts.length!=FACES.length || Arrays.stream(counts).anyMatch(n->n<0 || n>2304)) return Optional.empty();
        var stacks=new ArrayList<ItemStack>(36);
        for(int i=0;i<36;i++) stacks.add(p.getInventory().getStack(i).copy());
        for(int i=0;i<FACES.length;i++) if(counts[i]>0 && !CashChange.add(stacks,NotePaper.create(
                new PresentedNote(currency,null,BigInteger.valueOf(FACES[i])),name),counts[i])) return Optional.empty();
        return Optional.of(stacks);
    }
    private static int[] select(NbtCompound reserve,int amount) {
        int[][] exact=new int[amount+1][]; exact[0]=new int[FACES.length];
        for(int i=0;i<FACES.length;i++) {
            int face=FACES[i]; int count=Math.min(reserve.getInt(Integer.toString(face)),amount/face);
            for(int group=1;count>0;group*=2) {
                int sheets=Math.min(group,count), value=face*sheets; count-=sheets;
                for(int total=amount;total>=value;total--) if(exact[total]==null && exact[total-value]!=null) {
                    exact[total]=exact[total-value].clone(); exact[total][i]+=sheets;
                }
            }
        }
        return exact[amount];
    }
    private static boolean ready(MinecraftServer server,String addon) {
        return server!=null && server.isOnThread() && server==BankRuntime.server && BankRuntime.state!=null
                && addon!=null && FabricLoader.getInstance().isModLoaded(addon);
    }
    private static boolean opened(ModuleSavings scope) { return scope.equals(BankRuntime.books().moduleSavings(scope.id())); }
    private static boolean supported(int n) { return Arrays.stream(FACES).anyMatch(x->x==n); }
    private static Path file(MinecraftServer s,ModuleSavings a) {
        return s.getSavePath(WorldSavePath.ROOT).resolve("bank-module-cash").resolve(a.id()+".dat");
    }
    private static NbtCompound load(Path f) throws IOException {
        if(Files.notExists(f)) return new NbtCompound();
        if(Files.size(f)>2_097_152) throw new IOException("cash reserve too large");
        var out=NbtIo.readCompressed(f.toFile());
        if(out==null) throw new IOException("cash reserve missing");
        return out;
    }
    private static void store(Path file,NbtCompound data) throws IOException {
        Files.createDirectories(file.getParent());
        var staged=Files.createTempFile(file.getParent(),"module-cash-",".tmp");
        try {
            NbtIo.writeCompressed(data,staged.toFile());
            try(var channel=FileChannel.open(staged,StandardOpenOption.WRITE)) { channel.force(true); }
            Files.move(staged,file,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(staged); }
    }
}
