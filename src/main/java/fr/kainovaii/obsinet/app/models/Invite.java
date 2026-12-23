package fr.kainovaii.obsinet.app.models;

import com.obsidian.core.database.orm.model.Model;
import com.obsidian.core.database.orm.model.Table;

/**
 * A pending invitation. Only the hash of its token is kept.
 */
@Table("invites")
public class Invite extends Model
{
    public Long getId() { return getLong("id"); }
    public long getClientId() { return getLong("client_id"); }
    public long getExpiresAt() { return getLong("expires_at"); }
}
