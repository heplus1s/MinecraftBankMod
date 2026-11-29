package dev.jdguo.bank.instruments;

import dev.jdguo.bank.ledger.TxResult;
import dev.jdguo.bank.market.DurablePlayerInventory;
import dev.jdguo.bank.persistence.BankRuntime;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.util.*;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtIo;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.WorldSavePath;

/** Equal-value physical change. One locked operation per player until both inventory checkpoints exist. */
public final class CashChange {
    private record Exchange(UUID id,int slot,ItemStack original,boolean returning) {
        String escrow() { return "bank_change_escrow_"+id; }
        String delivery() { return "bank_change_delivered_"+id; }
    }
    private CashChange() {}

    public static TxResult exchange(ServerPlayerEntity player) {
        var server=player.getServer();
        if(server==null || !server.isOnThread() || !player.isAlive() || BankRuntime.state==null
                || BankRuntime.server!=server || server.getPlayerManager().getPlayer(player.getUuid())!=player
                || player.getClass().getName().equals("carpet.patches.EntityPlayerMPFake"))
            return TxResult.fail("bank_not_ready","Bank or player unavailable");
        Path path=server.getSavePath(WorldSavePath.ROOT).resolve("bank-cash-change").resolve(player.getUuid()+".dat");
        try {
            var currency=BankRuntime.books().primaryVirtual();
            if(currency==null) return TxResult.fail("unknown_currency","No central note");
            Exchange op=read(path);
            if(op==null) {
                int slot=player.getInventory().selectedSlot;
                var held=player.getInventory().getStack(slot);
                var note=NotePaper.read(held);
                if(!held.isOf(Items.PAPER) || !valid(note,currency.id()) || BankRuntime.books()
                        .paperOutstanding(note.currency(),null,note.face()).signum()<=0)
                    return TxResult.fail("bad_note","Hold an outstanding central banknote of face 100, 50, 20, 10 or 5");
                var one=held.copy();
                one.setCount(1);
                op=new Exchange(UUID.randomUUID(),slot,one,false);
                if(inventoryPlan(player,op,currency.name(),true).isEmpty()) return full(false);
                if(player.getCommandTags().size()>1020) return waiting();
                save(path,op);
            }
            return settle(player,path,op,currency.id(),currency.name());
        } catch(IOException | RuntimeException failure) {
            BankRuntime.LOGGER.warn("Cash change awaiting reconciliation for {}",player.getUuid(),failure);
            return waiting();
        }
    }

    private static TxResult settle(ServerPlayerEntity p,Path file,Exchange op,String currency,String name) throws IOException {
        var note=NotePaper.read(op.original());
        if(!valid(note,currency)) return waiting();
        if(!confirmed(p,op.escrow())) {
            var inv=p.getInventory();
            var held=inv.getStack(op.slot());
            if(op.returning() || !ItemStack.canCombine(held,op.original())) return waiting();
            if(inventoryPlan(p,op,name,true).isEmpty()) return full(true);
            if(!p.addCommandTag(op.escrow())) return waiting();
            inv.removeStack(op.slot(),1);
            inv.markDirty();
            DurablePlayerInventory.save(p);
            if(!confirmed(p,op.escrow())) return waiting();
        }
        if(!op.returning()) {
            UUID operationId=op.id();
            var result=BankRuntime.transact(ledger->ledger.exchangeEscrowedCentralNote(p.getUuid(),note,operationId));
            if(!result.success()) {
                if(!"note_spent".equals(result.code())) return waiting();
                op=new Exchange(op.id(),op.slot(),op.original(),true);
                save(file,op);
            }
        }
        if(!confirmed(p,op.delivery())) {
            var plan=inventoryPlan(p,op,name,false);
            if(plan.isEmpty()) return full(true);
            if(!p.addCommandTag(op.delivery())) return waiting();
            var inventory=p.getInventory();
            for(int slot=0;slot<36;slot++) {
                var stack=plan.orElseThrow().get(slot);
                if(!ItemStack.areEqual(stack,inventory.getStack(slot))) inventory.setStack(slot,stack);
            }
            inventory.markDirty();
            DurablePlayerInventory.save(p);
            if(!confirmed(p,op.delivery())) return waiting();
        }
        // The durable receipt is still present if final cleanup is interrupted.
        Files.deleteIfExists(file);
        p.removeScoreboardTag(op.escrow());
        p.removeScoreboardTag(op.delivery());
        p.currentScreenHandler.sendContentUpdates();
        return op.returning()?TxResult.fail("note_spent","原钞无法兑换，已退回原钞。")
                :TxResult.ok(note.face(),"已换为同面值的小额央行券，账户余额未变。");
    }

    static boolean confirmed(ServerPlayerEntity player,String tag) throws IOException {
        var file=player.getServer().getSavePath(WorldSavePath.PLAYERDATA).resolve(player.getUuidAsString()+".dat");
        if(!Files.exists(file)) DurablePlayerInventory.save(player);
        var saved=NbtIo.readCompressed(file.toFile());
        if(saved==null) throw new IOException("missing inventory checkpoint");
        var tags=saved.getList("Tags",8);
        boolean disk=false;
        for(int i=0;i<tags.size();i++) if(tag.equals(tags.getString(i))) { disk=true; break; }
        boolean memory=player.getCommandTags().contains(tag);
        if(disk!=memory || (disk && !DurablePlayerInventory.integratedReceiptConfirmed(player,tag))
                || (!disk && DurablePlayerInventory.integratedHostReceiptPresent(player,tag)))
            throw new IOException("inventory checkpoint copies diverged");
        return disk;
    }
    private static Optional<List<ItemStack>> inventoryPlan(ServerPlayerEntity p,Exchange op,String name,boolean take) {
        var inventory=p.getInventory();
        var stacks=new ArrayList<ItemStack>(36);
        for(int i=0;i<36;i++) stacks.add(inventory.getStack(i).copy());
        if(take) stacks.get(op.slot()).decrement(1);
        if(op.returning()) {
            if(!add(stacks,op.original(),1)) return Optional.empty();
        } else {
            var note=NotePaper.read(op.original());
            for(var run:NoteSeries.planCentralChange(note.face()))
                if(!add(stacks,NotePaper.create(new PresentedNote(note.currency(),null,run.face()),name),run.sheets().intValueExact()))
                    return Optional.empty();
        }
        return Optional.of(stacks);
    }
    static boolean add(List<ItemStack> stacks,ItemStack proto,int remaining) {
        for(var current:stacks) {
            if(!current.isEmpty() && ItemStack.canCombine(current,proto)) {
                int quantity=Math.min(remaining,Math.max(0,current.getMaxCount()-current.getCount()));
                current.increment(quantity);
                remaining-=quantity;
            }
            if(remaining==0) return true;
        }
        for(int i=0;i<36 && remaining>0;i++) if(stacks.get(i).isEmpty()) {
            var made=proto.copy();
            int n=Math.min(remaining,made.getMaxCount());
            made.setCount(n); stacks.set(i,made); remaining-=n;
        }
        return remaining==0;
    }
    private static boolean valid(PresentedNote note,String currency) {
        return note!=null && note.central() && currency.equals(note.currency()) && !NoteSeries.planCentralChange(note.face()).isEmpty();
    }
    private static Exchange read(Path file) throws IOException {
        if(!Files.exists(file)) return null;
        if(Files.size(file)>32768) throw new IOException("change journal too large");
        var tag=NbtIo.readCompressed(file.toFile());
        if(tag==null || !tag.containsUuid("operation")) throw new IOException("invalid change journal");
        int slot=tag.getInt("slot"); var original=ItemStack.fromNbt(tag.getCompound("original"));
        if(slot<0 || slot>8 || original.getCount()!=1 || !original.isOf(Items.PAPER)) throw new IOException("invalid original note");
        return new Exchange(tag.getUuid("operation"),slot,original,tag.getBoolean("returning"));
    }
    private static void save(Path file,Exchange exchange) throws IOException {
        var tag=new NbtCompound();
        tag.putUuid("operation",exchange.id());
        tag.putInt("slot",exchange.slot());
        tag.put("original",exchange.original().writeNbt(new NbtCompound()));
        tag.putBoolean("returning",exchange.returning());
        Files.createDirectories(file.getParent());
        var pending=Files.createTempFile(file.getParent(),"change-",".tmp");
        try {
            NbtIo.writeCompressed(tag,pending.toFile());
            try(var channel=FileChannel.open(pending,StandardOpenOption.WRITE)) { channel.force(true); }
            Files.move(pending,file,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(pending); }
    }
    private static TxResult waiting() { return TxResult.fail("cash_change_pending","换钞等待核验，请用同一命令继续原操作。"); }
    private static TxResult full(boolean pending) {
        return TxResult.fail("cash_inventory_full",pending?"本次换钞未完成，清出背包位置后用同一命令继续。":"背包空间不足；没有收取原钞。");
    }
}
