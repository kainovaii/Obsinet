package fr.kainovaii.obsinet.app.models;

import com.obsidian.core.database.orm.model.Model;
import com.obsidian.core.database.orm.model.Table;
import fr.kainovaii.obsinet.app.net.Cidr6;

@Table("blocks")
public class Block extends Model
{
    public Long getId() { return getLong("id"); }
    public String getName() { return getString("name"); }
    public String getCidr() { return getString("cidr"); }
    public int getAssignLength() { return getInteger("assign_length"); }

    /**
     * Parsed form of the block, for address arithmetic.
     */
    public Cidr6 network() { return Cidr6.parse(getCidr()); }

    /**
     * Number of prefixes that can be assigned from this block.
     */
    public long slots() { return network().childCount(getAssignLength()); }
}
