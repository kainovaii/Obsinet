package fr.kainovaii.obsinet.app.models;

import com.obsidian.core.database.orm.model.Model;
import com.obsidian.core.database.orm.model.Table;

/**
 * An assigned prefix. Free prefixes have no row. No client means it is used by the infrastructure.
 */
@Table("prefixes")
public class Prefix extends Model
{
    public Long getId() { return getLong("id"); }
    public long getBlockId() { return getLong("block_id"); }
    public long getSlot() { return getLong("slot"); }
    public String getCidr() { return getString("cidr"); }
    public String getLabel() { return getString("label"); }
    public long getClientId() { return getLong("client_id"); }

    /**
     * Router this client device is listed under: 0 for a router, -1 when it was assigned before this existed.
     */
    public long getParentId() { return getLong("parent_id"); }

    /**
     * True for a client device that takes one address inside the prefix of its router.
     */
    public boolean isAddress() { return getCidr().endsWith("/128"); }
    public boolean isInfra() { return getClientId() == 0L; }
}
