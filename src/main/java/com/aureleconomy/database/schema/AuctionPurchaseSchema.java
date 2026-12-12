package com.aureleconomy.database.schema;

import com.aureleconomy.database.types.SQLTypes;

/**
 * H2: one row per auction purchase that has been paid for.
 *
 * <p>The unit purchase used to take the money, hand over the item and only
 * then write the reduced stack back to the listing. A crash in between left
 * the row saying the stock was still there, so the same items could be sold
 * again after the restart, and nothing in the database recorded that a
 * purchase had happened at all.
 *
 * <p>This table is the marker that closes that window. The purchase writes the
 * row in the same transaction as the payment and the reduced stock, so the
 * three either all happened or none did. The row then says what the buyer is
 * owed, and the recovery at startup hands it over if the server died before
 * the handover finished.
 *
 * <p>{@code status} is {@code CHARGED} while the item has not been handed over
 * and {@code DELIVERED} once it has. Only a CHARGED row means an unfinished
 * purchase.
 */
public class AuctionPurchaseSchema extends Schema {

    /** The money moved, the item has not been handed over yet. */
    public static final String STATUS_CHARGED = "CHARGED";

    /** The item was handed over. */
    public static final String STATUS_DELIVERED = "DELIVERED";

    /** The table the rows live in. */
    public static final String TABLE_NAME = "auction_purchases";

    public AuctionPurchaseSchema(SQLTypes t) {
        super(t);
    }

    @Override
    public String create() {
        return "CREATE TABLE IF NOT EXISTS " + getTable() + " (" +
                "id " + t.varchar(64) + " PRIMARY KEY, " +
                "auction_id " + t.integer() + " NOT NULL, " +
                "buyer_uuid " + t.uuid() + " NOT NULL, " +
                "item_data " + t.text() + ", " +
                "amount " + t.integer() + " NOT NULL, " +
                "cost " + t.decimal() + " NOT NULL, " +
                "currency " + t.varchar(32) + " NOT NULL, " +
                "status " + t.varchar(16) + " NOT NULL, " +
                "created_at " + t.time() + " NOT NULL" +
                ")" + t.tableSuffix() + ";";
    }

    @Override
    public Table getTable() {
        return Table.AUCTION_PURCHASES;
    }
}
