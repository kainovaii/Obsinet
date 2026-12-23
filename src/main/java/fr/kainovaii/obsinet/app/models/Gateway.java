package fr.kainovaii.obsinet.app.models;

import com.obsidian.core.database.orm.model.Model;
import com.obsidian.core.database.orm.model.Table;

/**
 * A client router running the obsinet client. Only the hash of its token is kept.
 */
@Table("gateways")
public class Gateway extends Model
{
    public Long getId() { return getLong("id"); }
    public long getPrefixId() { return getLong("prefix_id"); }
}
