package fr.kainovaii.obsinet.app.models;

import com.obsidian.core.database.orm.model.Model;
import com.obsidian.core.database.orm.model.Table;

/**
 * A port the client wants open on its own router.
 */
@Table("openings")
public class Opening extends Model
{
    public Long getId() { return getLong("id"); }
    public long getPrefixId() { return getLong("prefix_id"); }
    public String getAddress() { return getString("address"); }
    public String getProto() { return getString("proto"); }
    public long getPort() { return getLong("port"); }

    /**
     * Form exchanged with the client router, e.g. "2001:db8::1/tcp/443".
     */
    public String line() { return getAddress() + "/" + getProto() + "/" + getPort(); }
}
