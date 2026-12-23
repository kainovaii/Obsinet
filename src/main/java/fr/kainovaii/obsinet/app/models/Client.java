package fr.kainovaii.obsinet.app.models;

import com.obsidian.core.database.orm.model.Model;
import com.obsidian.core.database.orm.model.Table;

@Table("clients")
public class Client extends Model
{
    public Long getId() { return getLong("id"); }
    public String getName() { return getString("name"); }

    /**
     * True while its tunnels are switched off. Nothing it owns is lost.
     */
    public boolean isSuspended()
    {
        Long suspended = getLong("suspended");
        return suspended != null && suspended != 0;
    }
}
