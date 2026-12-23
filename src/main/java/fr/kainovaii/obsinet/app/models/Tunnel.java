package fr.kainovaii.obsinet.app.models;

import com.obsidian.core.database.orm.model.Model;
import com.obsidian.core.database.orm.model.Table;

/**
 * A prefix delivered over WireGuard. Only the client's public key is kept.
 */
@Table("tunnels")
public class Tunnel extends Model
{
    public Long getId() { return getLong("id"); }
    public long getPrefixId() { return getLong("prefix_id"); }
    public String getPublicKey() { return getString("public_key"); }

    /**
     * True when the internet can open connections to this client.
     */
    public boolean isInbound() { return getLong("inbound") == 1L; }
}
