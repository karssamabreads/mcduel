package com.mcduel.collection;

import com.mcduel.card.CardStore;
import com.mcduel.item.CardData;
import com.mcduel.item.McDuelItems;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;

/**
 * Shared server-side collection actions used by both the {@code /mcduel} commands and the
 * collection GUI network handlers.
 *
 * <p>Materializing keeps the existing semantics: availability is checked up front, every
 * materialized card gets a fresh unique serial from {@link CollectionData#issueSerial()},
 * the collection is decremented with {@link CollectionData#removeCard}, and the resulting
 * {@code mcduel:card} stack is put into the player's inventory (or dropped at their feet
 * when the inventory is full). If the item is later lost/destroyed there is no compensation
 * and the serial stays reserved in the world ledger.
 */
public final class CollectionActions {
    private CollectionActions() {
    }

    /**
     * Result of one materialize request.
     *
     * @param ok        true when all requested cards were materialized
     * @param cardId    requested card id
     * @param requested requested count
     * @param serials   serials of the cards actually materialized (empty or partial on failure)
     * @param left      remaining count of this card in the collection after the call
     * @param dropped   how many materialized items did not fit into the inventory (dropped)
     * @param have      count owned before the call
     */
    public record MaterializeResult(boolean ok, int cardId, int requested, List<String> serials,
                                    int left, int dropped, int have, String error) {
        public boolean notInPool() {
            return "not-in-pool".equals(error);
        }
    }

    /** Materialize {@code count} copies of {@code cardId} from the player's collection. */
    public static MaterializeResult materialize(CollectionData data, ServerPlayer player, int cardId, int count) {
        // task-31: imported packs are the card pool. A card not in the current config packs
        // can never be materialized even if an old collection still holds it.
        if (!CardStore.hasCard(cardId)) {
            return new MaterializeResult(false, cardId, count, List.of(), 0, 0,
                    data.count(player.getUUID(), cardId), "not-in-pool");
        }
        int have = data.count(player.getUUID(), cardId);
        if (cardId <= 0 || count <= 0 || have < count) {
            return new MaterializeResult(false, cardId, count, List.of(), have, 0, have, "insufficient");
        }
        if (DeckData.required(player) && have - count < DeckData.get(player).book(player.getUUID())
                .reservations(com.mcduel.card.DeckBook.NONE).getOrDefault(cardId, 0)) {
            return new MaterializeResult(false, cardId, count, List.of(), have, 0, have, "reserved");
        }
        List<String> serials = new ArrayList<>();
        int dropped = 0;
        for (int i = 0; i < count; i++) {
            String serial = data.issueSerial();
            ItemStack stack = new ItemStack(McDuelItems.CARD.get());
            CardData.write(stack, cardId, serial);
            if (!data.removeCard(player.getUUID(), cardId, 1)) {
                // Unreachable on the server thread after the count check above; kept as a guard.
                return new MaterializeResult(false, cardId, count, List.copyOf(serials),
                        data.count(player.getUUID(), cardId), dropped, have, "insufficient");
            }
            serials.add(serial);
            if (!player.getInventory().add(stack)) {
                player.drop(stack, false);
                dropped++;
            }
        }
        return new MaterializeResult(true, cardId, count, List.copyOf(serials),
                data.count(player.getUUID(), cardId), dropped, have, "");
    }

    /** Build the human-readable serial list used by command / GUI status messages. */
    public static String serialText(List<String> serials) {
        if (serials.size() <= 4) {
            return String.join(", ", serials);
        }
        return String.join(", ", serials.subList(0, 4)) + " …（共 " + serials.size() + " 个）";
    }
}
