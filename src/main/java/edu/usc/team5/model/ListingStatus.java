package edu.usc.team5.model;

/**
 * Lifecycle of one auction, mirroring the Listings.status column in db/mysql/schema.sql.
 *
 * <pre>
 * ACTIVE ---- someone bid, end time passed ----&gt; SOLD
 *        ---- nobody bid, end time passed  ----&gt; EXPIRED   (tickets go back to the seller)
 *        ---- seller or an admin removed it ---&gt; CANCELLED
 * </pre>
 *
 * Only ACTIVE listings accept bids. The other three are final: AuctionCloserService never
 * touches a listing that already left ACTIVE, which is what makes closing safe to re-run.
 */
public enum ListingStatus {
    ACTIVE,
    SOLD,
    EXPIRED,
    CANCELLED;

    /** True only for ACTIVE. Bidding checks this before anything else. */
    public boolean acceptsBids() {
        return this == ACTIVE;
    }
}
